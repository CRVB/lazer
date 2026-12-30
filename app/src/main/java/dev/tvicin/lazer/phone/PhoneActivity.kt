package dev.tvicin.lazer.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import dev.tvicin.lazer.net.Finder
import dev.tvicin.lazer.net.NAME_PREFIX
import dev.tvicin.lazer.net.PhoneClient
import dev.tvicin.lazer.net.REMOTE_SERVICE
import dev.tvicin.lazer.net.SERVICE
import dev.tvicin.lazer.net.TvRemote
import dev.tvicin.lazer.net.address
import dev.tvicin.lazer.ui.AppTheme
import org.json.JSONObject

enum class Stage { Search, Connecting, Code, Remote }
/** TV'nin kendi kumanda servisiyle bağlantı; Lazer bağlantısından ([Stage]) bağımsızdır. */
enum class Link { Off, Connecting, Code, On }
/** at: konumun alındığı an; arada geçen süre telefonda hesaplanır. */
class Media(val title: String, val playing: Boolean, val pos: Double, val dur: Double, val muted: Boolean, val rate: Double, val at: Long)
class Option(val id: Any, val label: String, val on: Boolean)
/** TV'nin çizdiği altyazının görünümü; TV'de saklanır. */
data class Subs(val mode: String = "own", val size: Int = 100, val color: String = "white", val back: String = "half", val bottom: Int = 7)
class TvTab(val id: Int, val title: String, val url: String)
class Field(val value: String, val password: Boolean, val omni: Boolean)

class PhoneActivity : ComponentActivity(), PhoneClient.Listener, TvRemote.Listener {
    private lateinit var client: PhoneClient
    lateinit var laser: Laser
    private lateinit var remote: TvRemote
    private val prefs by lazy { getSharedPreferences("ui", Context.MODE_PRIVATE) }
    private var finders = emptyList<Finder>()
    private var wifi: WifiManager.WifiLock? = null
    private var auto = true
    private var front = false
    private var lasing = false
    private val main = Handler(Looper.getMainLooper())

    val tvs = mutableStateMapOf<String, NsdServiceInfo>()
    /** Kendi kumanda servisi açık TV'ler; adları Lazer öneki taşımaz. */
    val remotes = mutableStateMapOf<String, NsdServiceInfo>()
    var control by mutableStateOf(false)
        private set
    var link by mutableStateOf(Link.Off)
        private set
    var remoteName by mutableStateOf("")
        private set
    var remoteError by mutableStateOf<String?>(null)
        private set
    /** Kumanda bağlıyken gösterilen uyarı; [remoteError] ise bağlantının neden koptuğunu söyler. */
    var remoteNote by mutableStateOf<String?>(null)
        private set
    var remoteWrong by mutableStateOf(false)
        private set
    var tvOn by mutableStateOf(true)
        private set
    var remoteDraft by mutableStateOf(TextFieldValue(""))
        private set
    /** TV'de yazı alanı seçili. */
    var remoteField by mutableStateOf(false)
        private set
    private var remoteTyped = 0L
    private var remoteAt: NsdServiceInfo? = null
    /** Kumanda kendiliğinden açıldıysa Lazer TV'de açılınca kendiliğinden kapanır. */
    private var controlAuto = false
    private var wantLazer = false
    private var resumeCursor = false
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
        remote = TvRemote(this, this)
        laser = Laser(this) { x, y -> client.move(x, y) }
        updateSpan(prefs.getFloat("span", 34f))
        setContent {
            AppTheme(if (isSystemInDarkTheme()) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)) { PhoneScreen(this) }
        }
    }

    fun updateSpan(v: Float) { span = v; laser.spanDegrees = v; prefs.edit().putFloat("span", v).apply() }

    override fun onStart() {
        super.onStart()
        front = true
        auto = true
        val fail = { e: Int -> error = "Ağ taraması başlatılamadı ($e)" }
        finders = listOf(Finder(this, SERVICE, tvs, ::onLazerFound, fail), Finder(this, REMOTE_SERVICE, remotes, ::onRemoteFound, fail))
        finders.forEach(Finder::start)
        if (control) linkRemote()
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "lazer").apply { acquire() }
    }

    override fun onStop() {
        super.onStop()
        finders.forEach(Finder::stop)
        front = false
        remote.close(); link = Link.Off
        leave()
        wifi?.release(); wifi = null
    }

    override fun onDestroy() { remote.close(); super.onDestroy() }

    /** Sensör yalnızca imleç bizdeyken ve TV'de işe yararken çalışır. */
    private fun syncLaser() {
        val on = front && !control && stage == Stage.Remote && !away && cursorOn
        if (on == lasing) return
        lasing = on
        if (on) laser.start() else laser.stop()
    }

    fun connect(name: String) {
        val i = tvs[name] ?: return
        val host = i.address() ?: return
        tvName = name; error = null; stage = Stage.Connecting
        client.connect(name, host, i.port)
    }

    fun leave() {
        auto = false
        client.close(); voice.cancel(); voice.error = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        autoStopReady = true; mediaGoneAt = 0L
        field = null; media = null; spoken = null; away = false; opening = false; stage = Stage.Search
        syncLaser()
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

    // --- TV'nin kendi kumandası ---
    private fun onLazerFound(name: String) {
        if (stage != Stage.Search) return
        if (control) { if (name == NAME_PREFIX + remoteName && (wantLazer || controlAuto && client.known(name))) connect(name) }
        else if (auto && client.known(name)) { auto = false; connect(name) }
    }

    /** Lazer'e öncelik tanınır; kısa sürede bulunmazsa daha önce eşleşmiş TV'nin kumandası açılır. */
    private fun onRemoteFound(name: String) {
        if (control && name == remoteName) remoteAt = remotes[name]
        main.postDelayed({ if (front && auto && stage == Stage.Search && remote.known(name)) openControl(name, true) }, 2000)
    }

    /** Seçili TV kumanda servisini de sunuyor mu? */
    fun hasRemote() = tvName.removePrefix(NAME_PREFIX) in remotes
    fun remoteKnown() = remote.known(remoteName)

    fun openControl(name: String = tvName.removePrefix(NAME_PREFIX), byItself: Boolean = false) {
        if (control) return
        remoteAt = remotes[name] ?: return
        remoteName = name; controlAuto = byItself; control = true
        // Yön tuşlarıyla gezerken lazer imleci ekranda kalmasın.
        if (stage == Stage.Remote && !away && cursorOn) { toggleCursor(); resumeCursor = true }
        syncLaser()
        linkRemote()
    }

    fun linkRemote() {
        if (!front) return
        val at = remoteAt ?: return
        val host = at.address() ?: return
        remoteError = null; remoteWrong = false; link = Link.Connecting
        remote.connect(remoteName, host, at.port)
    }

    fun closeControl() {
        if (!control) return
        remote.close()
        auto = false
        control = false; controlAuto = false; wantLazer = false; opening = false; link = Link.Off; remoteError = null; remoteNote = null
        remoteDraft = TextFieldValue(""); remoteField = false
        if (resumeCursor && stage == Stage.Remote && !cursorOn) toggleCursor()
        resumeCursor = false
        syncLaser()
    }

    fun sendRemoteCode(c: String) { remoteWrong = false; remote.code(c) }
    fun remoteKey(code: Int, direction: Int = 3) { remoteNote = null; remote.key(code, direction) }
    fun remoteEdit(n: TextFieldValue) {
        val o = remoteDraft.text
        remoteDraft = n
        if (o == n.text) return
        remoteTyped = SystemClock.elapsedRealtime()
        remote.text(o, n.text)
    }

    /** Lazer'i TV'de öne getirir. Lazer hiç çalışmıyorsa bile TV'nin kumanda servisi başlatabilir. */
    fun openLazer() {
        remoteNote = null
        if (stage == Stage.Remote && !away) { closeControl(); return }
        remote.launch("lazer://open")
        wantLazer = true; opening = true
        val name = NAME_PREFIX + remoteName
        if (stage == Stage.Search && name in tvs) connect(name)
    }

    override fun onRemoteCode(wrong: Boolean) { remoteWrong = wrong; link = Link.Code }
    override fun onRemoteReady() { link = Link.On }
    override fun onRemotePower(on: Boolean) { tvOn = on }
    override fun onRemoteField(value: String?) {
        remoteField = value != null
        // Telefonda yazılanın geç gelen yankısı imleci ve metni geri almasın.
        if (SystemClock.elapsedRealtime() - remoteTyped < 1500 || value.orEmpty() == remoteDraft.text) return
        remoteDraft = TextFieldValue(value.orEmpty(), TextRange(value.orEmpty().length))
    }
    override fun onRemoteClosed(reason: String) {
        link = Link.Off; remoteError = reason
        // TV açamadığı adrese bağlantıyı keserek yanıt veriyor.
        if (wantLazer && stage == Stage.Search) openTimedOut()
    }

    fun openTimedOut() {
        if (control && wantLazer) { wantLazer = false; remoteNote = "Lazer TV'de açılmadı. Kurulu ve güncel mi?" }
        opening = false
    }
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
        syncLaser()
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
        syncLaser()
    }
    override fun onMessage(m: JSONObject) {
        if (m.optString("t") == "cursor") { cursorOn = false; cursorBy = m.optString("by"); syncLaser() }
        if (m.optString("t") == "away") {
            away = true; opening = false; canOpen = m.optBoolean("can", true)
            syncLaser(); voice.cancel(); field = null; media = null; spoken = null
            if (front && remote.known(tvName.removePrefix(NAME_PREFIX))) openControl(byItself = true)
        }
        if (m.optString("t") == "state") {
            if (away) { away = false; opening = false; syncLaser() }
            if (controlAuto || wantLazer) closeControl()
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
    override fun onClosed(reason: String?) {
        if (stage == Stage.Search) return
        val name = tvName.removePrefix(NAME_PREFIX)
        leave(); error = reason
        if (front && remote.known(name)) openControl(name, true)
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val volume = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
        if (volume && control && link == Link.On) { remoteKey(code); return true }
        if (stage == Stage.Remote) when (code) {
            KeyEvent.KEYCODE_VOLUME_UP -> { key("volup"); return true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { key("voldown"); return true }
        }
        return super.onKeyDown(code, e)
    }
}
