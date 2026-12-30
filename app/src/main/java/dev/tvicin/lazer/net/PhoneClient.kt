package dev.tvicin.lazer.net

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** Telefon tarafı. TV'nin sertifikası ilk eşleşmede kaydedilir, sonra değişirse bağlantı reddedilir. */
class PhoneClient(ctx: Context, private val ui: Listener) {
    interface Listener {
        fun onNeedCode(wrong: Boolean)
        fun onReady(cursor: Boolean, by: String)
        fun onMessage(m: JSONObject)
        fun onClosed(reason: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("tvs", Context.MODE_PRIVATE)
    private val out = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var ready = false
    private var udp: DatagramSocket? = null
    private var motion: Motion? = null
    private var target: InetSocketAddress? = null

    fun known(tv: String) = prefs.contains("$tv/token")

    fun connect(tv: String, host: InetAddress, port: Int) {
        close()
        thread(name = "lazer-client") {
            var reason: String? = "Bağlantı koptu"
            var s: SSLSocket? = null
            try {
                val c = tls().socketFactory.createSocket() as SSLSocket
                s = c; socket = c
                c.connect(InetSocketAddress(host, port), 4000)
                c.tcpNoDelay = true
                c.startHandshake()
                val fp = b64(MessageDigest.getInstance("SHA-256").digest(c.session.peerCertificates[0].encoded))
                val pinned = prefs.getString("$tv/fp", null)
                if (pinned != null && pinned != fp) {
                    prefs.edit().remove("$tv/fp").remove("$tv/token").apply()
                    reason = "TV'nin kimliği değişmiş. Yeniden eşleştir."
                    return@thread
                }
                val r = c.inputStream.bufferedReader()
                write(c, JSONObject().put("name", Build.MODEL).put("token", prefs.getString("$tv/token", "")))
                while (true) {
                    val m = JSONObject(r.readLine() ?: break)
                    when (m.getString("t")) {
                        "code" -> main.post { ui.onNeedCode(false) }
                        "wrong" -> main.post { ui.onNeedCode(true) }
                        "ok" -> {
                            prefs.edit().putString("$tv/fp", fp).putString("$tv/token", m.getString("token")).apply()
                            motion = Motion(Base64.decode(m.getString("key"), Base64.NO_WRAP))
                            target = InetSocketAddress(host, m.getInt("udp"))
                            udp = DatagramSocket()
                            ready = true
                            main.post { ui.onReady(m.optBoolean("cursor", true), m.optString("by")) }
                            ping(c)
                        }
                        else -> main.post { ui.onMessage(m) }
                    }
                }
            } catch (e: Exception) {
                Log.i("Lazer", "client: $e")
                if (!ready) reason = "TV'ye bağlanılamadı"
            } finally {
                runCatching { s?.close() }
                if (socket === s) {
                    socket = null; ready = false
                    runCatching { udp?.close() }
                    main.post { ui.onClosed(reason) }
                }
            }
        }
    }

    private fun ping(c: SSLSocket) {
        if (socket !== c) return
        runCatching { write(c, JSONObject().put("t", "ping")) }
        out.schedule({ ping(c) }, 5, TimeUnit.SECONDS)
    }

    fun move(x: Float, y: Float) {
        if (!ready) return
        out.execute {
            runCatching {
                val d = motion!!.seal(x, y)
                udp!!.send(DatagramPacket(d, d.size, target))
            }
        }
    }

    fun send(m: JSONObject) {
        val s = socket ?: return
        out.execute { runCatching { write(s, m) } }
    }

    fun close() {
        val s = socket ?: return
        socket = null; ready = false
        out.execute { runCatching { s.close() }; runCatching { udp?.close() } }
    }

    private fun write(s: SSLSocket, m: JSONObject) {
        synchronized(s) { s.outputStream.write((m.toString() + "\n").toByteArray()); s.outputStream.flush() }
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    // Yerel TV'nin CA imzalı sertifikası olamaz; doğrulama connect() içindeki parmak iziyle yapılır.
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun tls() = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }), null)
    }
}
