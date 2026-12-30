package dev.tvicin.lazer.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.provider.Settings
import android.util.Log
import dev.tvicin.lazer.R
import dev.tvicin.lazer.net.TvServer
import org.json.JSONObject

/**
 * TV uygulaması ekranda değilken telefonları dinler; yalnızca eşleşmiş bir telefonun "aç" isteğini yerine getirir.
 * Sunucu süreç boyunca tektir: ekran açılınca dinleyicisi TvActivity olur, kapanınca yine burası.
 */
class Standby(private val ctx: Context) : TvServer.Listener {
    override val pairs = false
    override fun onPairCode(code: String?) {}
    override fun onOwnerChanged() {}
    override fun onMove(x: Float, y: Float) {}
    override fun onPhones(names: List<String>) { if (names.isNotEmpty()) tell() }

    /** Arka plandan ekran açmak "diğer uygulamaların üzerinde göster" izni ister. */
    private fun tell() = server(ctx).send(JSONObject().put("t", "away").put("can", Settings.canDrawOverlays(ctx)))

    override fun onMessage(m: JSONObject) {
        if (m.optString("t") != "open") return
        if (!Settings.canDrawOverlays(ctx)) { tell(); return }
        ctx.startActivity(Intent(ctx, TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object {
        private var server: TvServer? = null
        private var idle: Standby? = null

        fun server(c: Context): TvServer = server ?: run {
            val app = c.applicationContext
            val s = Standby(app)
            idle = s
            TvServer(app, s).also { server = it }
        }

        /** Ekran kapandı; başka bir ekran devralmadıysa beklemeye geç. */
        fun rest(from: TvServer.Listener) {
            val s = server ?: return
            if (s.ui !== from) return
            s.ui = idle!!
            idle!!.tell()
        }
    }
}

class StandbyService : Service() {
    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("standby", "Telefonu bekle", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "standby").setSmallIcon(R.drawable.ic_tv).setContentTitle("Lazer telefondan açılmayı bekliyor").build()
        try { startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) }
        catch (e: Exception) { Log.w("Lazer", "standby", e); stopSelf(); return START_NOT_STICKY }
        Standby.server(this).start()
        return START_STICKY
    }
}
