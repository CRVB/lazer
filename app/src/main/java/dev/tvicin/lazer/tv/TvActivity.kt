package dev.tvicin.lazer.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.addCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.tvicin.lazer.R
import dev.tvicin.lazer.net.TvServer
import dev.tvicin.lazer.ui.AppTheme
import org.json.JSONObject

/** Telefondan yapılan işlemin sağ üstte kısa süre görünen bilgisi. */
class Osd(val icon: Int, val text: String)

class ContextMenu(val x: Float, val y: Float, val link: String?)

class TvActivity : ComponentActivity(), TvServer.Listener {
    lateinit var browser: Browser
    private lateinit var server: TvServer
    override val pairs = true
    private lateinit var mouse: Mouse
    private val prefs by lazy { getSharedPreferences("tv", Context.MODE_PRIVATE) }
    /** Sekme ve araç çubuğunun büyüklüğü. */
    var ui by mutableFloatStateOf(1f)
        private set
    private var wifi: WifiManager.WifiLock? = null

    var pairCode by mutableStateOf<String?>(null)
    var phone by mutableStateOf<String?>(null)
    var menu by mutableStateOf<ContextMenu?>(null)
    var osd by mutableStateOf<Osd?>(null)
    var omni by mutableStateOf(TextFieldValue(""))
    /** Görünüm değişince örnek altyazı göstermek için son değişiklik anı. */
    var subsPreview by mutableLongStateOf(0L)
    var omniFocused by mutableStateOf(false)
        private set

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // Yazı telefondan gelir; TV'nin ekran klavyesi sayfayı kapatmasın.
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        ui = prefs.getFloat("ui", 1f)
        browser = Browser(this, AdBlock(applicationContext), { server.sendOwner(it.put("t", "focus")) },
            { server.send(JSONObject(it.toString()).put("t", "media")) }, { server.send(it.put("t", "options")) })
        server = Standby.server(this)
        mouse = Mouse(this, {
            if (menu != null || pairCode != null) null else browser.fullscreen ?: browser.current.takeIf { it.url.isNotEmpty() }?.web
        }) { browser.current.web?.takeIf { mouse.py >= browser.holder.top }?.pointerIcon }
        onBackPressedDispatcher.addCallback(this) { back() }
        setContent { AppTheme { TvScreen(this@TvActivity) } }
    }

    override fun onStart() {
        super.onStart()
        server.ui = this
        server.start()
        server.phones()
        runCatching { startForegroundService(Intent(this, StandbyService::class.java)) }
        browser.resume()
        ContextCompat.registerReceiver(this, volumeWatcher, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_NOT_EXPORTED)
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "lazer").apply { acquire() }
    }

    override fun onStop() {
        super.onStop()
        // Bağlantı kesilmez: telefon, uygulamayı buradan yeniden açabilir.
        Standby.rest(this)
        pairCode = null
        browser.pause()
        unregisterReceiver(volumeWatcher)
        wifi?.release(); wifi = null
        phone = null
        mouse.hide()
    }

    override fun onDestroy() { mouse.dispose(); browser.destroyAll(); super.onDestroy() }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) browser.freeBackground()
    }

    private fun back() {
        when {
            menu != null -> menu = null
            browser.back() -> {}
            phone == null -> moveTaskToBack(true)
        }
    }

    /** Ekranı ve sayfaları kapatır; bekleme servisi çalışmayı sürdürür. */
    fun quit() { browser.remember(); finishAndRemoveTask() }

    fun setOmniFocus(on: Boolean) {
        if (omniFocused == on) return
        omniFocused = on
        if (on) {
            browser.editor = null
            omni = TextFieldValue(browser.current.url, TextRange(0, browser.current.url.length))
        } else omni = TextFieldValue("")
        server.sendOwner(JSONObject().put("t", "focus").put("on", on).put("value", "").put("omni", on))
    }

    fun submit(text: String = omni.text) {
        currentFocus?.clearFocus()
        browser.go(text)
    }

    override fun onPairCode(code: String?) { pairCode = code }
    override fun onOwnerChanged() { mouse.release(); mouse.hide() }

    override fun onPhones(names: List<String>) {
        phone = when (names.size) { 0 -> null; 1 -> names[0]; else -> "${names.size} telefon" }
        if (names.isNotEmpty()) {
            sendState(); sendVolume(); sendTabs(browser.summary())
            server.send(JSONObject(browser.media.toString()).put("t", "media"))
        }
    }

    fun sendTabs(s: JSONObject) { browser.remember(); server.send(s.put("t", "tabs")) }

    private fun sendState() = server.send(JSONObject().put("t", "state").put("width", browser.pageWidth).put("ui", ui.toDouble()).put("subs", browser.subs.json()))

    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private fun sendVolume() = server.send(JSONObject().put("t", "vol")
        .put("v", audio.getStreamVolume(AudioManager.STREAM_MUSIC)).put("max", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        .put("muted", audio.isStreamMute(AudioManager.STREAM_MUSIC)))

    /** Ses TV'nin kendi kumandasından değişince telefondaki çubuk da güncellensin. */
    private val volumeWatcher = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = sendVolume() }
    override fun onMove(x: Float, y: Float) = mouse.moveTo(x, y)

    override fun onMessage(m: JSONObject) {
        when (m.optString("t")) {
            "btn" -> {
                mouse.moveTo(m.optDouble("x", .5).toFloat(), m.optDouble("y", .5).toFloat())
                val right = m.optInt("b") == 2
                if (m.optBoolean("d")) {
                    browser.lastClick = SystemClock.uptimeMillis()
                    mouse.press(if (right) MotionEvent.BUTTON_SECONDARY else MotionEvent.BUTTON_PRIMARY)
                } else {
                    browser.lastClick = SystemClock.uptimeMillis()
                    mouse.release()
                    if (right) openMenu()
                }
            }
            "scroll" -> mouse.scroll(m.optDouble("x").toFloat(), m.optDouble("y").toFloat())
            "text" -> text(m.optInt("del").coerceIn(0, 4000), m.optString("ins"))
            "media" -> { showMedia(m); browser.mediaCommand(m) }
            "vol" -> {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, m.optInt("v").coerceIn(0, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0)
                showVolume()
            }
            "tab" -> browser.tabs.firstOrNull { it.id == m.optInt("id") }?.let {
                if (m.optString("c") == "close") browser.close(it) else if (it !== browser.current) browser.select(it)
            }
            "ads" -> browser.current.let { if (it.url.isNotEmpty()) { browser.ads.toggle(it.url); it.web?.reload() } }
            "quit" -> quit()
            "reload" -> browser.current.web?.reload()
            "forward" -> browser.forward()
            "subs" -> { browser.updateSubs(SubStyle.of(m)); subsPreview = SystemClock.uptimeMillis(); sendState() }
            "mute" -> { volume(AudioManager.ADJUST_TOGGLE_MUTE); sendVolume() }
            "desktop" -> browser.toggleDesktop()
            "clear" -> browser.clearData()
            "width" -> { browser.updateWidth(m.optInt("v", 1360).coerceIn(800, 2560)); sendState() }
            "ui" -> { ui = m.optDouble("v", 1.0).toFloat().coerceIn(.7f, 1.6f); prefs.edit().putFloat("ui", ui).apply(); sendState() }
            "key" -> when (m.optString("k")) {
                "back" -> back()
                "enter" -> if (omniFocused) submit() else key(KeyEvent.KEYCODE_ENTER)
                "tab" -> browser.newTab()
                "volup" -> volume(AudioManager.ADJUST_RAISE)
                "voldown" -> volume(AudioManager.ADJUST_LOWER)
            }
        }
    }

    private fun showVolume() {
        val v = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        osd = if (audio.isStreamMute(AudioManager.STREAM_MUSIC) || v == 0) Osd(R.drawable.ic_volume_off, "Ses kapalı") else Osd(R.drawable.ic_volume_up, "Ses $v")
    }

    private fun showMedia(m: JSONObject) {
        val now = browser.media
        if (now.optInt("media") != 1) return
        val v = m.optDouble("v", 0.0).toInt()
        osd = when (m.optString("c")) {
            "toggle" -> if (now.optBoolean("playing")) Osd(R.drawable.ic_pause, "Duraklatıldı") else Osd(R.drawable.ic_play_arrow, "Oynatılıyor")
            "skip" -> if (v < 0) Osd(R.drawable.ic_replay_10, "${-v} sn geri") else Osd(R.drawable.ic_forward_10, "$v sn ileri")
            "seek" -> Osd(R.drawable.ic_play_arrow, if (v >= 3600) "%d:%02d:%02d".format(v / 3600, v / 60 % 60, v % 60) else "%d:%02d".format(v / 60, v % 60))
            "opt" -> Osd(R.drawable.ic_settings, m.optString("label").take(60))
            "full" -> if (browser.fullscreen == null) Osd(R.drawable.ic_fullscreen, "Tam ekran") else Osd(R.drawable.ic_fullscreen_exit, "Tam ekran kapandı")
            else -> return
        }
    }

    private fun openMenu() {
        val w = browser.current.web ?: return
        if (mouse.py < browser.holder.top || browser.fullscreen != null) return
        val hit = w.hitTestResult
        val link = hit.extra.takeIf {
            hit.type == android.webkit.WebView.HitTestResult.SRC_ANCHOR_TYPE || hit.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        }
        menu = ContextMenu(mouse.px, mouse.py, link)
    }

    private fun text(del: Int, ins: String) {
        if (omniFocused) {
            val sel = !omni.selection.collapsed
            val base = if (sel) omni.text.removeRange(omni.selection.min, omni.selection.max) else omni.text
            val s = base.dropLast(if (sel) (del - 1).coerceAtLeast(0) else del) + ins
            omni = TextFieldValue(s, TextRange(s.length))
        } else browser.editor?.postMessage(JSONObject().put("del", del).put("ins", ins).toString())
    }

    private fun key(code: Int) {
        val t = SystemClock.uptimeMillis()
        window.decorView.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        window.decorView.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    private fun volume(dir: Int) =
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0).also { showVolume() }
}
