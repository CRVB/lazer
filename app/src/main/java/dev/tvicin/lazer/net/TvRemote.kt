package dev.tvicin.lazer.net

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread

const val REMOTE_SERVICE = "_androidtvremote2._tcp"
private const val ALIAS = "remote"

/** Ping, tuş, yazı, güç, ses ve uygulama bağlantısı. */
private const val FEATURES = 1 or 2 or 4 or 32 or 64 or 512

/**
 * TV'nin kendi kumanda servisi (Android TV Remote v2); Lazer TV'de kurulu veya açık olmasa da çalışır.
 * Google bu protokolü belgelemiyor, alan numaraları github.com/tronikos/androidtvremote2 projesinden.
 * TV'nin sertifikası eşleştirmede kodla doğrulanıp kaydedilir, sonra değişirse bağlantı reddedilir.
 */
class TvRemote(ctx: Context, private val ui: Listener) {
    interface Listener {
        fun onRemoteCode(wrong: Boolean)
        fun onRemoteReady()
        fun onRemotePower(on: Boolean)
        /** TV'deki yazı alanının içeriği; seçili alan yoksa null. */
        fun onRemoteField(value: String?)
        fun onRemoteClosed(reason: String)
    }

    private class Refused(message: String) : IOException(message)

    private val main = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("remotes", Context.MODE_PRIVATE)
    private val out = Executors.newSingleThreadExecutor()
    private val codes = LinkedBlockingQueue<String>()
    /** Geçerli bağlantı denemesi; yenisi başlayınca eskisi sessizce ölür. */
    @Volatile private var job: Any? = null
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var ready = false
    @Volatile private var ime = 0
    @Volatile private var field = 0
    @Volatile private var tvText: String? = null
    /** Silmeden sonra TV'de kalması gereken yazı; yalnızca [out] kullanır. */
    private var awaited: String? = null

    fun known(tv: String) = prefs.contains(tv)

    fun connect(tv: String, host: InetAddress, port: Int) {
        close()
        val me = Any()
        job = me
        codes.clear()
        thread(name = "lazer-remote") {
            var reason = "Kumanda bağlantısı koptu"
            try {
                if (!known(tv)) pair(me, tv, host, port + 1)
                serve(me, tv, host, port)
            } catch (e: Exception) {
                Log.i("Lazer", "remote: $e")
                val was = job === me && ready
                if (e is Refused) reason = e.message!!
                else if (!was && e is SSLException && e.toString().contains("alert", true)) {
                    prefs.edit().remove(tv).apply()
                    reason = "TV bu telefonu tanımadı. Yeniden eşleştir."
                } else if (!was) reason = "TV'nin kumanda servisine bağlanılamadı"
            } finally {
                main.post { if (job === me) { close(); ui.onRemoteClosed(reason) } }
            }
        }
    }

    fun code(c: String) { codes.offer(c) }

    /** [direction]: 1 basıldı, 2 bırakıldı, 3 kısa basış. */
    fun key(code: Int, direction: Int = 3) = send(pb(10 to pb(1 to code, 2 to direction)))

    fun launch(link: String) = send(pb(90 to pb(1 to link)))

    /** TV'deki alanı [old] hâlinden [new] hâline getirir. */
    fun text(old: String, new: String) {
        val s = socket ?: return
        if (!ready) return
        val left = old.commonPrefixWith(new)
        val ins = new.substring(left.length)
        out.execute {
            runCatching {
                val del = old.codePointCount(left.length, old.length)
                repeat(del) { write(s, pb(10 to pb(1 to 67, 2 to 3))) }
                if (del > 0) awaited = left
                if (ins.isEmpty()) return@runCatching
                // TV silme tuşlarını yazıdan yavaş işler; beklenmezse yeni yazının sonunu siler.
                awaited?.let { w -> for (i in 1..30) { if (tvText == w || socket !== s) break; Thread.sleep(20) } }
                awaited = null
                write(s, pb(21 to pb(1 to ime, 2 to field, 3 to pb(1 to 1, 2 to pb(1 to ins.length, 2 to ins.length, 3 to ins)))))
            }
        }
    }

    fun close() {
        job = null; ready = false
        val s = socket ?: return
        socket = null
        out.execute { runCatching { s.close() } }
    }

    private fun send(m: ByteArray) {
        val s = socket ?: return
        if (ready) out.execute { runCatching { write(s, m) } }
    }

    private fun post(me: Any, f: () -> Unit) = main.post { if (job === me) f() }

    private fun open(me: Any, host: InetAddress, port: Int): SSLSocket {
        val s = tls().socketFactory.createSocket() as SSLSocket
        try {
            s.connect(InetSocketAddress(host, port), 4000)
            s.tcpNoDelay = true
            s.soTimeout = 10_000
            s.startHandshake()
            socket = s
            if (job !== me) throw IOException("vazgeçildi")
            return s
        } catch (e: Exception) { runCatching { s.close() }; throw e }
    }

    private fun pair(me: Any, tv: String, host: InetAddress, port: Int) = open(me, host, port).use { s ->
        val r = DataInputStream(s.inputStream.buffered())
        fun say(field: Int, body: ByteArray) = write(s, pb(1 to 2, 2 to 200, field to body))
        fun hear(field: Int) {
            val m = Msg(read(r))
            if (m.int(2) != 200 || m.msg(field) == null) throw Refused("TV eşleştirmeyi kabul etmedi. Yeniden dene.")
        }
        val hex = pb(1 to 3, 2 to 6)
        say(10, pb(1 to "atvremote", 2 to Build.MODEL)); hear(11)
        say(20, pb(1 to hex, 3 to 1)); hear(20)
        say(30, pb(1 to hex, 2 to 1)); hear(31)
        post(me) { ui.onRemoteCode(false) }

        val server = s.session.peerCertificates[0] as X509Certificate
        while (true) {
            if (job !== me) throw IOException("vazgeçildi")
            val code = codes.poll(500, TimeUnit.MILLISECONDS) ?: continue
            val b = runCatching { code.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }.getOrNull()
            // Kodun ilk baytı özetin ilk baytıdır: yanlış yazılan kod TV'ye gitmeden anlaşılır.
            val hash = MessageDigest.getInstance("SHA-256").run {
                for (k in listOf(own().publicKey, server.publicKey)) { k as RSAPublicKey; update(k.modulus.bytes()); update(k.publicExponent.bytes()) }
                if (b?.size == 3) update(b, 1, 2)
                digest()
            }
            if (b?.size != 3 || hash[0] != b[0]) { post(me) { ui.onRemoteCode(true) }; continue }
            try { say(40, pb(1 to hash)); hear(41) }
            catch (e: IOException) { throw Refused("Kodun süresi doldu. Yeniden dene.") }
            prefs.edit().putString(tv, print(server)).apply()
            break
        }
    }

    private fun serve(me: Any, tv: String, host: InetAddress, port: Int) = open(me, host, port).use { s ->
        if (print(s.session.peerCertificates[0] as X509Certificate) != prefs.getString(tv, null)) {
            prefs.edit().remove(tv).apply()
            throw Refused("TV'nin kimliği değişmiş. Yeniden eşleştir.")
        }
        s.soTimeout = 20_000 // TV 5 saniyede bir ping atar
        val r = DataInputStream(s.inputStream.buffered())
        var features = FEATURES
        ime = 0; field = 0; tvText = null
        while (true) {
            val m = Msg(read(r))
            m.msg(1)?.let {
                features = FEATURES and it.int(1)
                write(s, pb(1 to pb(1 to features, 2 to pb(3 to 1, 4 to "1", 5 to "atvremote", 6 to "1.0.0"))))
            }
            m.msg(2)?.let { write(s, pb(2 to pb(1 to features))) }
            m.msg(8)?.let { write(s, pb(9 to pb(1 to it.int(1)))) }
            m.msg(20)?.let { ime = it.msg(1)?.int(1) ?: 0; focus(me, it.msg(2)) }
            m.msg(22)?.let { focus(me, it.msg(2)) }
            m.msg(40)?.let {
                val on = it.int(1) != 0
                if (!ready) { ready = job === me; post(me) { ui.onRemoteReady() } }
                post(me) { ui.onRemotePower(on) }
            }
        }
    }

    private fun focus(me: Any, f: Msg?) {
        field = f?.int(1) ?: 0
        val t = f?.text(2)
        tvText = t
        post(me) { ui.onRemoteField(t) }
    }

    private fun write(s: SSLSocket, m: ByteArray) = synchronized(s) {
        s.outputStream.write(varint(m.size.toLong()) + m); s.outputStream.flush()
    }

    private fun read(r: DataInputStream): ByteArray {
        var n = 0; var shift = 0
        do { val b = r.readUnsignedByte(); n = n or ((b and 127) shl shift); shift += 7 } while (b > 127 && shift < 28)
        if (n > 1 shl 20) throw IOException("ileti çok büyük")
        return ByteArray(n).also(r::readFully)
    }

    private fun BigInteger.bytes() = toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
    private fun print(c: X509Certificate) = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(c.encoded), Base64.NO_WRAP)

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun own() = store().getCertificate(ALIAS)

    /** TV telefonu bu sertifikayla tanır. TLS imzayı ham RSA olarak istediği için dolgusuz kullanıma da izin verilir. */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun tls(): SSLContext {
        val ks = store()
        if (!ks.containsAlias(ALIAS)) KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048).setCertificateSubject(X500Principal("CN=Lazer"))
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKeyPair()
        // Uygulamanın öteki anahtarı da aynı depoda; TV'ye yalnızca bu gitsin.
        val only = object : javax.net.ssl.X509ExtendedKeyManager() {
            override fun getClientAliases(t: String?, i: Array<java.security.Principal>?) = arrayOf(ALIAS)
            override fun chooseClientAlias(t: Array<String>?, i: Array<java.security.Principal>?, s: java.net.Socket?) = ALIAS
            override fun getServerAliases(t: String?, i: Array<java.security.Principal>?) = null
            override fun chooseServerAlias(t: String?, i: Array<java.security.Principal>?, s: java.net.Socket?) = null
            override fun getCertificateChain(a: String?) = arrayOf(ks.getCertificate(ALIAS) as X509Certificate)
            override fun getPrivateKey(a: String?) = ks.getKey(ALIAS, null) as java.security.PrivateKey
        }
        return SSLContext.getInstance("TLS").apply {
            init(arrayOf(only), arrayOf(object : X509TrustManager {
                // CA imzası olamaz; kimlik pair() içinde kodla, serve() içinde parmak iziyle doğrulanır.
                override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
                override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }), null)
        }
    }
}

// --- Protobuf'un burada gereken kadarı ---

private fun varint(n: Long): ByteArray {
    val o = ByteArrayOutputStream(); var v = n
    while (v and 127L.inv() != 0L) { o.write((v.toInt() and 127) or 128); v = v ushr 7 }
    o.write(v.toInt())
    return o.toByteArray()
}

private fun pb(vararg fields: Pair<Int, Any>): ByteArray {
    val o = ByteArrayOutputStream()
    for ((n, v) in fields) if (v is Int) { o.write(varint(n * 8L)); o.write(varint(v.toLong())) } else {
        val b = if (v is String) v.toByteArray() else v as ByteArray
        o.write(varint(n * 8L + 2)); o.write(varint(b.size.toLong())); o.write(b)
    }
    return o.toByteArray()
}

private class Msg(private val b: ByteArray) {
    private val fields = HashMap<Int, Any>()
    private var i = 0

    init {
        while (i < b.size) {
            val tag = next().toInt()
            fields[tag ushr 3] = when (tag and 7) {
                0 -> next()
                1 -> skip(8)
                2 -> skip(next().toInt())
                5 -> skip(4)
                else -> throw IOException("bozuk ileti")
            }
        }
    }

    private fun next(): Long {
        var v = 0L; var shift = 0
        while (true) {
            if (i >= b.size || shift > 63) throw IOException("bozuk ileti")
            val x = b[i++].toInt()
            v = v or ((x and 127).toLong() shl shift)
            if (x >= 0) return v
            shift += 7
        }
    }
    private fun skip(n: Int): ByteArray {
        if (n < 0 || n > b.size - i) throw IOException("bozuk ileti")
        return b.copyOfRange(i, i + n).also { i += n }
    }

    fun int(n: Int) = (fields[n] as? Long)?.toInt() ?: 0
    fun text(n: Int) = (fields[n] as? ByteArray)?.decodeToString().orEmpty()
    fun msg(n: Int) = (fields[n] as? ByteArray)?.let(::Msg)
}
