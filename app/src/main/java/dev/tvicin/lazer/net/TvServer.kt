package dev.tvicin.lazer.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

private const val MAX_PHONES = 6

/**
 * TV tarafı. Birden çok telefon aynı anda bağlı kalabilir; imleci yalnızca biri ([owner]) sürer,
 * başka bir telefon isteyince devralır. Tüm geri çağrılar ana iş parçacığındadır.
 */
class TvServer(private val ctx: Context, @Volatile var ui: Listener) {
    interface Listener {
        /** Yeni telefon eşleştirilebilir mi; kod gösterecek ekran yoksa hayır. */
        val pairs: Boolean
        fun onPairCode(code: String?)
        fun onPhones(names: List<String>)
        fun onOwnerChanged()
        fun onMove(x: Float, y: Float)
        fun onMessage(m: JSONObject)
    }

    private class Session(val socket: SSLSocket, val address: InetAddress, val motion: Motion, val name: String, val id: String) {
        // Her telefonun kendi kuyruğu var: biri donarsa diğerleri beklemez.
        val writer = Executors.newSingleThreadExecutor()
    }

    private val main = Handler(Looper.getMainLooper())
    private val rnd = SecureRandom()
    private val prefs = ctx.getSharedPreferences("paired", Context.MODE_PRIVATE)
    private val sessions = CopyOnWriteArrayList<Session>()
    @Volatile private var owner: Session? = null
    private val pairing = Any()
    private var server: SSLServerSocket? = null
    private var udp: DatagramSocket? = null
    private var reg: NsdManager.RegistrationListener? = null
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        thread(name = "lazer-accept") {
            try {
                val s = tls().serverSocketFactory.createServerSocket(0) as SSLServerSocket
                val u = DatagramSocket()
                server = s; udp = u
                if (!running) { s.close(); u.close(); return@thread }
                main.post { if (running) register(s.localPort) }
                thread(name = "lazer-udp") { receive(u) }
                while (running) {
                    val c = s.accept() as SSLSocket
                    thread(name = "lazer-client") { serve(c, u.localPort) }
                }
            } catch (e: Exception) { if (running) { Log.e("Lazer", "server", e); main.post { stop() } } }
        }
    }

    fun stop() {
        running = false
        reg?.let { runCatching { ctx.getSystemService(NsdManager::class.java).unregisterService(it) } }
        reg = null
        val all = sessions.toList(); sessions.clear(); owner = null
        thread { all.forEach { runCatching { it.socket.close() } }; runCatching { server?.close() }; runCatching { udp?.close() } }
    }

    /** Bağlı bütün telefonlara. */
    fun send(m: JSONObject) = sessions.forEach { post(it, m) }

    /** İmleci süren telefona; kimse sürmüyorsa hepsine. */
    fun sendOwner(m: JSONObject) { owner?.let { post(it, m) } ?: send(m) }

    private fun post(s: Session, m: JSONObject) {
        val text = JSONObject(m.toString())
        runCatching { s.writer.execute { runCatching { write(s.socket, text) } } }
    }

    private fun claim(s: Session?) {
        val old = owner
        if (old === s) return
        owner = s
        if (old != null) {
            post(old, JSONObject().put("t", "focus").put("on", false))
            if (s != null) post(old, JSONObject().put("t", "cursor").put("by", s.name))
        }
        ui.onOwnerChanged()
    }

    private fun handle(s: Session, m: JSONObject) {
        if (s !in sessions) return
        when (m.optString("t")) {
            "cursor" -> if (m.optBoolean("on")) claim(s) else if (owner === s) claim(null)
            "btn" -> if (owner === s) ui.onMessage(m)
            else -> ui.onMessage(m)
        }
    }

    /** Dinleyici değişince bağlı telefonları yeniden bildirir. */
    fun phones() = ui.onPhones(sessions.map { it.name })

    private fun write(s: SSLSocket, m: JSONObject) {
        synchronized(s) { s.outputStream.write((m.toString() + "\n").toByteArray()); s.outputStream.flush() }
    }

    private fun register(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = NAME_PREFIX + (Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME) ?: "TV")
            serviceType = SERVICE
            setPort(port)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i("Lazer", "registered ${i.serviceName}:$port") }
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.e("Lazer", "nsd $e") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        reg = l
        ctx.getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
    }

    private fun receive(u: DatagramSocket) {
        val p = DatagramPacket(ByteArray(64), 64)
        while (running) {
            try { p.length = 64; u.receive(p) } catch (_: Exception) { break }
            val s = owner ?: continue
            if (p.address != s.address) continue
            val (x, y) = s.motion.open(p.data, p.length) ?: continue
            main.post { ui.onMove(x, y) }
        }
    }

    private fun serve(c: SSLSocket, udpPort: Int) {
        var mine: Session? = null
        var askedCode = false
        try {
            c.tcpNoDelay = true
            c.soTimeout = 120_000
            val r = c.inputStream.bufferedReader()
            val hello = JSONObject(r.readLine() ?: return)
            val name = hello.optString("name").take(40)
            var token = hello.optString("token")
            // Kodlar ekranda karışmasın diye eşleştirmeler sırayla yapılır.
            if (token.isEmpty() || !prefs.contains(sha(token))) synchronized(pairing) {
                if (!ui.pairs) return
                askedCode = true
                val code = "%06d".format(rnd.nextInt(1_000_000))
                main.post { ui.onPairCode(code) }
                write(c, JSONObject().put("t", "code"))
                var ok = false
                for (i in 1..4) {
                    if (JSONObject(r.readLine() ?: return).optString("code") == code) { ok = true; break }
                    write(c, JSONObject().put("t", "wrong"))
                }
                if (!ok) return
                token = b64(ByteArray(32).also(rnd::nextBytes))
                prefs.edit().putString(sha(token), name).apply()
                askedCode = false
                main.post { ui.onPairCode(null) }
            }
            val key = ByteArray(32).also(rnd::nextBytes)
            val s = Session(c, c.inetAddress, Motion(key), name, sha(token))
            mine = s
            // Aynı telefon yeniden bağlandıysa eski, ölü bağlantısının yerine geçer.
            val stale = sessions.firstOrNull { it.id == s.id }
            if (stale == null && sessions.size >= MAX_PHONES) return
            val cursor = owner == null || owner === stale
            sessions += s
            if (stale != null) { sessions -= stale; runCatching { stale.socket.close() } }
            if (cursor) owner = s
            c.soTimeout = 15_000 // telefon 5 saniyede bir ping atar
            write(c, JSONObject().put("t", "ok").put("token", token).put("key", b64(key)).put("udp", udpPort)
                .put("cursor", cursor).put("by", owner?.name ?: ""))
            main.post { phones() }
            while (true) {
                val m = JSONObject(r.readLine() ?: break)
                if (m.optString("t") != "ping") main.post { handle(s, m) }
            }
        } catch (e: Exception) {
            Log.i("Lazer", "client: $e")
        } finally {
            runCatching { c.close() }
            if (askedCode) main.post { ui.onPairCode(null) }
            mine?.let { s ->
                s.writer.shutdown()
                main.post { if (sessions.remove(s)) phones(); if (owner === s) claim(null) }
            }
        }
    }

    private fun tls(): SSLContext {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias("lazer")) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder("lazer", KeyProperties.PURPOSE_SIGN)
                        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                        .build()
                )
            }.generateKeyPair()
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, null) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun sha(s: String) = b64(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
}
