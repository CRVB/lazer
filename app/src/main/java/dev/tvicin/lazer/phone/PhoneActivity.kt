package dev.tvicin.lazer.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.tvicin.lazer.net.PhoneClient
import dev.tvicin.lazer.net.SERVICE
import dev.tvicin.lazer.ui.AppTheme
import org.json.JSONObject

enum class Stage { Search, Connecting, Code, Remote }
/** at: konumun alındığı an; arada geçen süre telefonda hesaplanır. */
class Media(val title: String, val playing: Boolean, val pos: Double, val dur: Double, val muted: Boolean, val rate: Double, val at: Long)
class Option(val id: Any, val label: String, val on: Boolean)
/** TV'nin çizdiği altyazının görünümü; TV'de saklanır. */
data class Subs(val mode: String = "own", val size: Int = 100, val color: String = "white", val back: String = "half", val bottom: Int = 7)
class TvTab(val id: Int, val title: String, val url: String)
class Field(val value: String, val password: Boolean, val omni: Boolean)

class PhoneActivity : ComponentActivity(), PhoneClient.Listener, NsdManager.DiscoveryListener {
    private lateinit var client: PhoneClient
    lateinit var laser: Laser
    private val nsd by lazy { getSystemService(NsdManager::class.java) }
    private val prefs by lazy { getSharedPreferences("ui", Context.MODE_PRIVATE) }
    private val watchers = HashMap<String, NsdManager.ServiceInfoCallback>()
    private var wifi: WifiManager.WifiLock? = null
    private var discovering = false
    private var auto = true

    val tvs = mutableStateMapOf<String, NsdServiceInfo>()
    var stage by mutableStateOf(Stage.Search)
    var tvName by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var wrongCode by mutableStateOf(false)
    /** Oynatıcının sunduğu ayarlar (altyazı, ses, kalite, hız); null: henüz yanıt yok. */
    var options by mutableStateOf<Map<String, List<Option>>?>(null)
        private set
    var tabs by mutableStateOf(emptyList<TvTab>())
    var tabId by mutableIntStateOf(0)
    var desktopOn by mutableStateOf(true)
    var adsOn by mutableStateOf(true)
    var blocked by mutableIntStateOf(0)
    var canForward by mutableStateOf(false)

    /** Son bas-konuşta söylenen; yanlışsa silinip yeniden söylenebilir. */
    var spoken by mutableStateOf<String?>(null)
        private set
    var redoing by mutableStateOf(false)
        private set
    private var beforeTalk = ""
    var volume by mutableIntStateOf(0)
    var tvMuted by mutableStateOf(false)
    var volumeMax by mutableIntStateOf(0)
    var media by mutableStateOf<Media?>(null)
    var cursorOn by mutableStateOf(true)
        private set
    /** İmleci süren diğer telefonun adı; boşsa kimse sürmüyor. */
    var cursorBy by mutableStateOf("")
        private set
    var pageWidth by mutableIntStateOf(1360)
    var tvUi by mutableFloatStateOf(1f)
    /** TV bağlı ama Lazer orada ekranda değil. */
    var away by mutableStateOf(false)
        private set
    var canOpen by mutableStateOf(true)
        private set
    var opening by mutableStateOf(false)
        private set
    var subs by mutableStateOf(Subs())
        private set
    var field by mutableStateOf<Field?>(null)
    /** TV'deki alanın telefondaki kopyası; klavye ve ses aynı metni düzenler. */
    var draft by mutableStateOf(TextFieldValue(""))
        private set
    val voice by lazy { Voice(this, ::speak) }
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        voice.error = if (ok) "İzin verildi. Şimdi basılı tutup konuş." else "Sesle yazmak için mikrofon izni gerekiyor"
    }
    var span by mutableFloatStateOf(34f)
        private set

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        client = PhoneClient(this, this)
        laser = Laser(this) { x, y -> client.move(x, y) }
        updateSpan(prefs.getFloat("span", 34f))
        setContent {
            AppTheme(if (isSystemInDarkTheme()) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)) { PhoneScreen(this) }
        }
    }

    fun updateSpan(v: Float) { span = v; laser.spanDegrees = v; prefs.edit().putFloat("span", v).apply() }

    override fun onStart() {
        super.onStart()
        auto = true
        discovering = true
        nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, this)
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "lazer").apply { acquire() }
    }

    override fun onStop() {
        super.onStop()
        if (discovering) runCatching { nsd.stopServiceDiscovery(this) }
        discovering = false
        watchers.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        watchers.clear(); tvs.clear()
        leave()
        wifi?.release(); wifi = null
    }

    fun connect(name: String) {
        val i = tvs[name] ?: return
        val host = i.hostAddresses.firstOrNull { it is java.net.Inet4Address } ?: i.hostAddresses.firstOrNull() ?: return
        tvName = name; error = null; stage = Stage.Connecting
        client.connect(name, host, i.port)
    }

    fun leave() {
        auto = false
        client.close(); laser.stop(); voice.cancel(); voice.error = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        autoStopReady = true; mediaGoneAt = 0L
        field = null; media = null; spoken = null; away = false; opening = false; stage = Stage.Search
    }

    fun sendCode(c: String) { wrongCode = false; client.send(JSONObject().put("code", c)) }
    fun key(k: String) = client.send(JSONObject().put("t", "key").put("k", k))
    fun mediaCmd(c: String, v: Double = 0.0) = client.send(JSONObject().put("t", "media").put("c", c).put("v", v))
    fun changeVolume(v: Int) { if (v != volume) { volume = v; client.send(JSONObject().put("t", "vol").put("v", v)) } }
    fun askOptions() { options = null; mediaCmd("options") }
    fun choose(kind: String, title: String, o: Option) =
        client.send(JSONObject().put("t", "media").put("c", "opt").put("k", kind).put("id", o.id).put("label", "$title: ${o.label}"))
    fun setPage(w: Int) { pageWidth = w; client.send(JSONObject().put("t", "width").put("v", w)) }
    fun setUi(s: Float) { tvUi = s; client.send(JSONObject().put("t", "ui").put("v", s.toDouble())) }

    fun openTimedOut() { opening = false }
    fun openTv() { opening = true; client.send(JSONObject().put("t", "open")) }

    fun changeSubs(s: Subs) {
        subs = s
        client.send(JSONObject().put("t", "subs").put("mode", s.mode).put("size", s.size).put("color", s.color).put("back", s.back).put("bottom", s.bottom))
    }

    private var autoStopReady = true
    private var mediaGoneAt = 0L

    /**
     * Video ilk oynadığında imleci durdurur. Kullanıcı geri açarsa aynı videoda bir daha karışmaz;
     * reklam veya kalite değişiminde oynatıcı kısa süre kaybolabildiği için 10 saniye beklenir.
     */
    private fun autoStop() {
        val now = SystemClock.elapsedRealtime()
        val m = media
        if (m == null) { if (mediaGoneAt == 0L) mediaGoneAt = now; return }
        if (mediaGoneAt != 0L && now - mediaGoneAt > 10_000) autoStopReady = true
        mediaGoneAt = 0L
        if (m.playing && autoStopReady) { autoStopReady = false; if (cursorOn) toggleCursor() }
    }

    /** Kapalıyken sensör durur, TV'ye konum gitmez ve imleç gizlenir. */
    fun toggleCursor() {
        cursorOn = !cursorOn; cursorBy = ""
        client.send(JSONObject().put("t", "cursor").put("on", cursorOn))
        if (cursorOn) laser.start() else laser.stop()
    }

    fun button(b: Int, down: Boolean) =
        client.send(JSONObject().put("t", "btn").put("b", b).put("d", down).put("x", laser.x.toDouble()).put("y", laser.y.toDouble()))
    fun scroll(x: Float, y: Float) = client.send(JSONObject().put("t", "scroll").put("x", x.toDouble()).put("y", y.toDouble()))
    fun edit(n: TextFieldValue) {
        val o = draft.text
        draft = n
        if (o == n.text) return
        val keep = o.commonPrefixWith(n.text).length
        text(o.codePointCount(keep, o.length), n.text.substring(keep))
    }

    fun talk(redo: Boolean = false) {
        when {
            field == null -> voice.error = "Önce TV'de bir yazı alanına tıkla"
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> askMic.launch(Manifest.permission.RECORD_AUDIO)
            else -> {
                if (redo) edit(TextFieldValue(beforeTalk, TextRange(beforeTalk.length))) else beforeTalk = draft.text
                // Kart açık kalmalı: basılı tutulan "Yeniden söyle" düğmesi onun içinde.
                spoken = if (redo) "" else null
                redoing = redo
                voice.press()
            }
        }
    }

    private fun speak(s: String) {
        if (field == null) { voice.error = "TV'de yazı alanı artık seçili değil"; return }
        val old = draft.text
        val t = if (old.isEmpty() || old.last().isWhitespace()) old + s else "$old $s"
        edit(TextFieldValue(t, TextRange(t.length)))
        spoken = t.removePrefix(beforeTalk).trim()
    }

    /** Söyleneni olduğu gibi bırakıp Bas konuş'a döner; sonraki söz sona eklenir. */
    fun keepSpoken() { spoken = null }

    fun enter() { spoken = null; key("enter") }
    fun tab(c: String, id: Int) = client.send(JSONObject().put("t", "tab").put("c", c).put("id", id))
    fun command(t: String) = client.send(JSONObject().put("t", t))

    private fun text(del: Int, ins: String) = client.send(JSONObject().put("t", "text").put("del", del).put("ins", ins))

    override fun onNeedCode(wrong: Boolean) { wrongCode = wrong; stage = Stage.Code }
    override fun onReady(cursor: Boolean, by: String) {
        stage = Stage.Remote; cursorOn = cursor; cursorBy = if (cursor) "" else by
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (cursor) laser.start()
    }
    override fun onMessage(m: JSONObject) {
        if (m.optString("t") == "cursor") { cursorOn = false; cursorBy = m.optString("by"); laser.stop() }
        if (m.optString("t") == "away") {
            away = true; opening = false; canOpen = m.optBoolean("can", true)
            laser.stop(); voice.cancel(); field = null; media = null; spoken = null
        }
        if (m.optString("t") == "state") {
            if (away) { away = false; opening = false; if (cursorOn) laser.start() }
             pageWidth = m.optInt("width", 1360); tvUi = m.optDouble("ui", 1.0).toFloat()
            m.optJSONObject("subs")?.let { subs = Subs(it.optString("mode", "own"), it.optInt("size", 100), it.optString("color", "white"), it.optString("back", "half"), it.optInt("bottom", 7)) }
        }
        if (m.optString("t") == "options") m.optJSONObject("opts")?.let { all ->
            options = all.keys().asSequence().associateWith { k ->
                all.getJSONArray(k).let { l -> List(l.length()) { i -> l.getJSONObject(i).let { Option(it.get("id"), it.optString("label"), it.optBoolean("on")) } } }
            }
        }
        if (m.optString("t") == "tabs") {
            val l = m.optJSONArray("list")
            tabs = List(l?.length() ?: 0) { i -> l!!.getJSONObject(i).let { TvTab(it.optInt("id"), it.optString("title"), it.optString("url")) } }
            tabId = m.optInt("cur"); adsOn = m.optBoolean("ads"); desktopOn = m.optBoolean("desktop", true); blocked = m.optInt("blocked"); canForward = m.optBoolean("forward")
        }
        if (m.optString("t") == "vol") { volume = m.optInt("v"); volumeMax = m.optInt("max"); tvMuted = m.optBoolean("muted") }
        if (m.optString("t") == "media") media = if (m.optInt("media") != 1) null else Media(m.optString("title"), m.optBoolean("playing"),
            m.optDouble("pos", .0), m.optDouble("dur", .0), m.optBoolean("muted"), m.optDouble("rate", 1.0), SystemClock.elapsedRealtime())
        if (m.optString("t") == "media") autoStop()
        if (m.optString("t") == "focus") {
            field = if (m.optBoolean("on")) Field(m.optString("value"), m.optBoolean("pw"), m.optBoolean("omni")) else null
            val s = field?.value.orEmpty()
            draft = TextFieldValue(s, TextRange(s.length)); spoken = null
        }
    }
    override fun onClosed(reason: String?) { if (stage != Stage.Search) { leave(); error = reason } }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (stage == Stage.Remote) when (code) {
            KeyEvent.KEYCODE_VOLUME_UP -> { key("volup"); return true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { key("voldown"); return true }
        }
        return super.onKeyDown(code, e)
    }

    // --- TV keşfi ---
    override fun onServiceFound(i: NsdServiceInfo) = runOnUiThread {
        if (!discovering || watchers.containsKey(i.serviceName)) return@runOnUiThread
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(e: Int) {}
            override fun onServiceUpdated(s: NsdServiceInfo) {
                tvs[i.serviceName] = s
                if (auto && stage == Stage.Search && client.known(i.serviceName)) { auto = false; connect(i.serviceName) }
            }
            override fun onServiceLost() { tvs.remove(i.serviceName) }
            override fun onServiceInfoCallbackUnregistered() {}
        }
        watchers[i.serviceName] = cb
        nsd.registerServiceInfoCallback(i, mainExecutor, cb)
    }
    override fun onServiceLost(i: NsdServiceInfo) = runOnUiThread {
        watchers.remove(i.serviceName)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        tvs.remove(i.serviceName)
        Unit
    }
    override fun onDiscoveryStarted(t: String) {}
    override fun onDiscoveryStopped(t: String) {}
    override fun onStartDiscoveryFailed(t: String, e: Int) = runOnUiThread { discovering = false; error = "Ağ taraması başlatılamadı ($e)" }
    override fun onStopDiscoveryFailed(t: String, e: Int) {}
}
