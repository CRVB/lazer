package dev.tvicin.lazer.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

// Bu TV'de 1,3 GB RAM var; fazlası takasa düşüp her şeyi yavaşlatıyor.
private const val MAX_LIVE = 2

private var nextId = 1

class Tab {
    val id = nextId++
    var title by mutableStateOf("Yeni sekme")
    var url by mutableStateOf("")
    var icon by mutableStateOf<Bitmap?>(null)
    var progress by mutableIntStateOf(100)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var web: WebView? = null
    var main: JavaScriptReplyProxy? = null
    var startScript: ScriptHandler? = null
    var realAgent = ""
    var realMeta: UserAgentMetadata? = null
    var desktop = true
    var saved: Bundle? = null
    var used = 0L
    /** İstek denetimi başka iş parçacığında çalışır; url durumunun düz kopyası. */
    @Volatile var page = ""
    var blocked by mutableIntStateOf(0)
}

/** Lazer'in çizdiği altyazı. mode: own (tam ekranda Lazer çizer), site (sitenin kendisi), off (hiç gösterme). */
data class SubStyle(val mode: String = "own", val size: Int = 100, val color: String = "white", val back: String = "half", val bottom: Int = 7) {
    fun json(): JSONObject = JSONObject().put("mode", mode).put("size", size).put("color", color).put("back", back).put("bottom", bottom)
    companion object {
        fun of(m: JSONObject) = SubStyle(m.optString("mode", "own"), m.optInt("size", 100).coerceIn(50, 250), m.optString("color", "white"),
            m.optString("back", "half"), m.optInt("bottom", 7).coerceIn(0, 80))
    }
}

class Browser(private val act: Activity, val ads: AdBlock, private val onEditable: (JSONObject) -> Unit, private val onMedia: (JSONObject) -> Unit, private val onOptions: (JSONObject) -> Unit) {
    private val prefs = act.getSharedPreferences("browser", Activity.MODE_PRIVATE)
    private var player: JavaScriptReplyProxy? = null
    var media = JSONObject(); private set
    private val screenDp = act.resources.displayMetrics.run { widthPixels / density }
    /** Bu sitelere masaüstü Chrome değil, gerçek Android kimliğimiz gösterilir; bazı güvenlik kontrolleri tutarsızlığı reddediyor. */
    private var honest by mutableStateOf(prefs.getStringSet("honest", setOf("letterboxd.com"))!!.toSet())
    val holder = FrameLayout(act)
    val tabs = mutableStateListOf<Tab>()
    var current by mutableStateOf(Tab())
        private set
    var fullscreen by mutableStateOf<View?>(null)
        private set
    private var fullscreenDone: WebChromeClient.CustomViewCallback? = null
    var editor: JavaScriptReplyProxy? = null
    /** Tam ekranda Lazer'in çizeceği altyazı metni. */
    var cue by mutableStateOf("")
        private set
    var subs by mutableStateOf(SubStyle.of(runCatching { JSONObject(prefs.getString("subs", "{}")!!) }.getOrDefault(JSONObject())))
        private set
    var lastClick = 0L

    /** Sitelerin gördüğü CSS genişliği; küçük değer sayfayı büyütür. */
    var pageWidth by mutableIntStateOf(prefs.getInt("width", 1360))
        private set

    init {
        val old = runCatching { JSONArray(prefs.getString("tabs", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until old.length()) tabs += Tab().apply { title = old.getJSONArray(i).getString(0); url = old.getJSONArray(i).getString(1); page = url }
        if (tabs.isEmpty()) tabs += current
        else { current = tabs[prefs.getInt("tab", 0).coerceIn(tabs.indices)]; select(current) }
    }

    /** Uygulama kapansa veya güncellense de sekmeler geri gelsin. */
    fun remember() {
        val a = JSONArray()
        tabs.forEach { a.put(JSONArray().put(it.title).put(it.url)) }
        prefs.edit().putString("tabs", a.toString()).putInt("tab", tabs.indexOf(current)).apply()
    }

    fun newTab(url: String? = null) {
        val t = Tab()
        tabs.add(tabs.indexOf(current) + 1, t)
        select(t)
        if (url != null) go(url)
    }

    fun select(t: Tab) {
        exitFullscreen()
        editor = null
        if (t !== current) clearMedia()
        current.web?.apply { onPause(); visibility = View.GONE }
        current = t
        t.used = SystemClock.uptimeMillis()
        val s = t.saved
        if (t.web == null && t.url.isNotEmpty()) {
            t.saved = null
            val w = create(t)
            if (s == null || w.restoreState(s) == null) w.loadUrl(t.url)
        }
        t.web?.apply { visibility = View.VISIBLE; onResume(); requestFocus() }
        trim()
    }

    fun close(t: Tab) {
        val i = tabs.indexOf(t)
        if (i < 0) return
        if (tabs.size == 1) tabs += Tab()
        if (t === current) select(tabs[if (i + 1 < tabs.size) i + 1 else i - 1])
        tabs.remove(t)
        destroy(t)
    }

    fun go(input: String) {
        val q = input.trim()
        if (q.isEmpty()) return
        val url = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            !q.contains(' ') && Regex("^[^/?#]+\\.[\\p{L}]{2,}(:\\d+)?([/?#].*)?$").matches(q) -> "https://$q"
            else -> "https://www.google.com/search?q=" + Uri.encode(q)
        }
        val t = current
        t.url = url; t.page = url
        val w = t.web ?: create(t)
        if (desktopOn(url) != t.desktop) identify(t, w, url)
        w.loadUrl(url)
        w.requestFocus()
        trim()
    }

    private fun setMedia(m: JSONObject) { media = m; onMedia(m) }

    private fun clearMedia() { cue = ""; if (player != null) { player = null; setMedia(JSONObject()) } }

    fun updateSubs(s: SubStyle) {
        subs = s
        prefs.edit().putString("subs", s.json().toString()).apply()
        syncSubs()
    }

    /** Oynatıcının bulunduğu çerçeveye altyazıyı kimin göstereceğini bildirir. */
    private fun syncSubs() {
        val mode = if (subs.mode == "own" && fullscreen == null) "site" else subs.mode
        if (mode != "own") cue = ""
        player?.postMessage(JSONObject().put("subs", mode).toString())
    }

    fun mediaCommand(m: JSONObject) {
        val p = player ?: return
        if (m.optString("c") == "full") {
            if (fullscreen != null) { exitFullscreen(); return }
            // Tam ekran kullanıcı hareketi ister; etkisiz bir tuş bunu sağlar.
            val w = current.web ?: return
            val n = SystemClock.uptimeMillis()
            w.dispatchKeyEvent(KeyEvent(n, n, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F10, 0))
            w.dispatchKeyEvent(KeyEvent(n, n, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F10, 0))
            w.postDelayed({ p.postMessage(m.toString()) }, 60)
        } else p.postMessage(m.toString())
    }

    private fun host(u: String) = Uri.parse(u).host?.removePrefix("www.").orEmpty()
    fun desktopOn(u: String) = host(u).let { h -> honest.none { h == it || h.endsWith(".$it") } }

    fun toggleDesktop() {
        val t = current
        val h = host(t.url)
        if (h.isEmpty()) return
        honest = if (desktopOn(t.url)) honest + h else honest.filterNot { h == it || h.endsWith(".$it") }.toSet()
        prefs.edit().putStringSet("honest", honest).apply()
        t.web?.let { identify(t, it, t.url); it.loadUrl(t.url) }
    }

    private fun identify(t: Tab, w: WebView, url: String) {
        val desktop = desktopOn(url)
        t.desktop = desktop
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, !desktop)
        val meta = WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)
        if (!desktop) {
            w.settings.userAgentString = t.realAgent
            t.realMeta?.let { WebSettingsCompat.setUserAgentMetadata(w.settings, it) }
            return
        }
        val full = Regex("Chrome/([\\d.]+)").find(t.realAgent)?.groupValues?.get(1) ?: "159.0.0.0"
        val major = full.substringBefore('.')
        w.settings.userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
        if (!meta) return
        fun brand(n: String, m: String, f: String) =
            UserAgentMetadata.BrandVersion.Builder().setBrand(n).setMajorVersion(m).setFullVersion(f).build()
        WebSettingsCompat.setUserAgentMetadata(w.settings, UserAgentMetadata.Builder()
            .setBrandVersionList(listOf(brand("Chromium", major, full), brand("Not_A Brand", "24", "24.0.0.0")))
            .setFullVersion(full).setPlatform("Linux").setPlatformVersion("").setArchitecture("x86")
            .setBitness(64).setModel("").setMobile(false).build())
    }

    fun back(): Boolean {
        if (fullscreen != null) { exitFullscreen(); return true }
        val w = current.web ?: return false
        if (w.canGoBack()) { step(-1); return true }
        return false
    }

    fun forward() { if (current.web?.canGoForward() == true) step(1) }

    /** Geçmişte gezinirken shouldOverrideUrlLoading çağrılmaz; kimlik istekten önce hedef siteye göre seçilir. */
    private fun step(n: Int) {
        val t = current
        val w = t.web ?: return
        val list = w.copyBackForwardList()
        val i = list.currentIndex + n
        val url = if (i in 0 until list.size) list.getItemAtIndex(i).url else ""
        if (url.startsWith("http") && desktopOn(url) != t.desktop) identify(t, w, url)
        w.goBackOrForward(n)
    }

    fun updateWidth(px: Int) {
        pageWidth = px
        prefs.edit().putInt("width", px).apply()
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            t.startScript?.remove()
            t.startScript = WebViewCompat.addDocumentStartJavaScript(w, script(px), setOf("*"))
            // Açık sayfa yeniden yüklenmeden ölçeklenir; video kaldığı yerden sürer.
            t.main?.postMessage(JSONObject().put("width", px).toString())
            w.postDelayed({ var n = 0; while (n++ < 12 && t.web === w && w.zoomOut()) Unit }, 350)
        }
    }

    private fun trim() {
        tabs.filter { it.web != null && it !== current }.sortedByDescending { it.used }.drop(MAX_LIVE - 1).forEach(::suspendTab)
    }

    fun freeBackground() = tabs.filter { it !== current }.forEach(::suspendTab)

    private fun suspendTab(t: Tab) {
        val w = t.web ?: return
        t.saved = Bundle().also { w.saveState(it) }
        destroy(t)
    }

    private fun destroy(t: Tab) {
        val w = t.web ?: return
        t.web = null; t.main = null; t.startScript = null
        holder.removeView(w)
        w.destroy()
    }

    fun exitFullscreen() {
        if (fullscreen == null) return
        fullscreen = null
        fullscreenDone?.onCustomViewHidden()
        fullscreenDone = null
        syncSubs()
    }

    /** Telefondaki sekme listesi ve site ayarları için özet. */
    fun summary(): JSONObject {
        val list = JSONArray()
        tabs.forEach { list.put(JSONObject().put("id", it.id).put("title", it.title).put("url", it.url.take(300))) }
        return JSONObject().put("list", list).put("cur", current.id).put("ads", ads.enabledOn(current.url))
            .put("blocked", current.blocked).put("forward", current.canForward).put("desktop", desktopOn(current.url))
    }

    fun clearData() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        (current.web ?: WebView(act)).clearCache(true)
        current.web?.reload()
    }

    fun pause() { current.web?.onPause() }
    fun resume() { current.web?.onResume() }
    fun destroyAll() = tabs.forEach(::destroy)

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(t: Tab, from: String = t.url): WebView {
        val w = WebView(act)
        t.web = w
        holder.addView(w, ViewGroup.LayoutParams(-1, -1))
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        t.realAgent = w.settings.userAgentString
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) t.realMeta = WebSettingsCompat.getUserAgentMetadata(w.settings)
        identify(t, w, from)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
            WebViewCompat.addWebMessageListener(w, "lazerBridge", setOf("*")) { _, msg, _, isMain, reply ->
                val m = runCatching { JSONObject(msg.data ?: "") }.getOrNull()
                if (m != null && m.has("hello")) { if (isMain) t.main = reply }
                else if (m != null && m.has("nofull")) Toast.makeText(act, "Tam ekran için sayfadaki düğmeye tıkla", Toast.LENGTH_SHORT).show()
                else if (m != null && m.has("opts")) { if (reply === player) onOptions(m) }
                else if (m != null && m.has("cue")) { if (reply === player && fullscreen != null && subs.mode == "own") cue = m.optString("cue").take(500) }
                else if (m != null && m.has("media")) {
                    if (t === current && (m.optBoolean("playing") || player == null || player === reply)) {
                        if (m.optInt("media") == 0) clearMedia() else {
                            val new = player !== reply
                            player = reply
                            if (new) syncSubs()
                            if (!isMain) m.put("title", t.title)
                            setMedia(m)
                        }
                    }
                } else if (m != null && m.has("cls")) {
                    val css = ads.hiding(t.page, m)
                    if (css.isNotEmpty()) reply.postMessage(JSONObject().put("css", css).toString())
                } else if (m != null && t === current) {
                    if (!m.optBoolean("on")) { if (editor === reply || editor == null) { editor = null; onEditable(m) } }
                    // Sayfa kendiliğinden klavye açamasın: yalnızca tıktan hemen sonra kabul et.
                    else if (SystemClock.uptimeMillis() - lastClick < 1500) { editor = reply; onEditable(m) }
                }
            }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            t.startScript = WebViewCompat.addDocumentStartJavaScript(w, script(pageWidth), setOf("*"))

        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.scheme !in setOf("http", "https", "about", "data", "blob")) return true
                if (!r.isForMainFrame) return false
                if (ads.cancelNavigation(r.url, t.page)) return true
                val u = r.url.toString()
                if (!u.startsWith("http") || desktopOn(u) == t.desktop) return false
                identify(t, v, u); v.loadUrl(u) // kimlik değişen siteye baştan, tutarlı git
                return true
            }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (r.isForMainFrame || !ads.blocks(r, t.page)) return null
                holder.post { t.blocked++ }
                return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            override fun onPageStarted(v: WebView, url: String, icon: Bitmap?) { t.url = url; t.page = url; t.blocked = 0; t.icon = null; if (t === current) { editor = null; clearMedia() }
                // Sayfanın kendi history.back() çağrısı gibi kaçaklar: yanlış kimlikle açılan siteyi baştan, doğru kimlikle yükle.
                if (url.startsWith("http") && desktopOn(url) != t.desktop) { identify(t, v, url); v.post { if (t.web === v) v.reload() } }
            }
            override fun doUpdateVisitedHistory(v: WebView, url: String, reload: Boolean) {
                t.url = url; t.page = url; t.canBack = v.canGoBack(); t.canForward = v.canGoForward()
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                // Bellek yetmeyince Chromium süreci ölebilir; uygulama kapanmasın.
                tabs.filter { it.web === v }.forEach { destroy(it) }
                if (t === current) {
                    if (d.didCrash()) Toast.makeText(act, "Sayfa çöktü. Yenileyerek tekrar açabilirsin.", Toast.LENGTH_LONG).show()
                    else holder.post { if (t === current) select(t) }
                }
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { t.progress = p }
            override fun onReceivedTitle(v: WebView, s: String?) { t.title = s.orEmpty().ifEmpty { t.url } }
            override fun onReceivedIcon(v: WebView, b: Bitmap?) { t.icon = b }
            override fun onCreateWindow(v: WebView, dialog: Boolean, gesture: Boolean, result: Message): Boolean {
                if (!gesture) return false
                val n = Tab()
                tabs.add(tabs.indexOf(t) + 1, n)
                val nw = create(n, t.url)
                (result.obj as WebView.WebViewTransport).webView = nw
                result.sendToTarget()
                select(n)
                return true
            }
            override fun onCloseWindow(v: WebView) = close(t)
            override fun onShowCustomView(v: View, cb: CustomViewCallback) { fullscreenDone = cb; fullscreen = v; syncSubs() }
            override fun onHideCustomView() { fullscreen = null; fullscreenDone = null; syncSubs() }
        }
        w.setDownloadListener { _, _, _, _, _ -> Toast.makeText(act, "İndirme henüz desteklenmiyor", Toast.LENGTH_SHORT).show() }
        return w
    }

    private fun script(width: Int) = """
(function(){
  // Güvenlik doğrulama çerçevesine karışma.
  if (location.hostname === 'challenges.cloudflare.com') return;
  var setWidth, fix;
  if (window === window.top) {
    var W;
    // Arayüz 1080p çiziliyor: sitelere gerçek yoğunluğu bildir, gereksiz 4K video istemesinler.
    setWidth = function(px){
      // En küçük ve en büyük ölçek aynı: sayfa her zaman tam ekrana sığar, sağa taşmaz.
      var k = (Math.floor($screenDp / px * 10000) / 10000);
      W = 'width=' + px + ', initial-scale=' + k + ', minimum-scale=' + k + ', maximum-scale=' + k;
      if (!/Android/.test(navigator.userAgent)) try { Object.defineProperty(window, 'devicePixelRatio', {configurable:true, get:function(){ return 1920 / px; }}); } catch (e) {}
    };
    setWidth($width);
    fix = function(){
      var ms = document.querySelectorAll('meta[name="viewport" i]');
      if (!ms.length && document.head) {
        var n = document.createElement('meta'); n.name = 'viewport'; n.content = W; document.head.appendChild(n);
      }
      ms.forEach(function(m){ if (m.content !== W) m.content = W; });
    };
    var early = new MutationObserver(fix);
    early.observe(document, {childList:true, subtree:true});
    addEventListener('DOMContentLoaded', function(){
      fix(); early.disconnect();
      if (document.head) new MutationObserver(fix).observe(document.head, {childList:true, attributes:true, subtree:true, attributeFilter:['content']});
    });
  }
  var bridge = window.lazerBridge; if (!bridge) return;
  bridge.postMessage('{"hello":1}');
  // Oynatıcıyı bul: sessiz önizleme ve arka plan videolarını sayma.
  var cur = null, lastTick = 0;
  var real = function(v){
    if (!(v instanceof HTMLMediaElement)) return false;
    if (!v.muted) return true;
    var r = v.getBoundingClientRect();
    return !v.loop && r.width * r.height > innerWidth * innerHeight * .2;
  };
  var report = function(){
    if (!cur) return;
    var md = navigator.mediaSession && navigator.mediaSession.metadata;
    bridge.postMessage(JSON.stringify({media:1, playing:!cur.paused && !cur.ended, pos:cur.currentTime || 0,
      dur:isFinite(cur.duration) ? cur.duration : 0, muted:cur.muted, rate:cur.playbackRate,
      title:String(md && md.title || document.title).slice(0, 200)}));
  };
  ['play','playing','pause','seeked','durationchange','volumechange','ratechange','ended','timeupdate','emptied'].forEach(function(n){
    addEventListener(n, function(ev){
      var v = ev.target;
      if (n === 'emptied') { if (v === cur) { cur = null; bridge.postMessage('{"media":0}'); } return; }
      if (!real(v)) return;
      if (v !== cur && cur && cur.isConnected && !cur.paused) return;
      if (v !== cur && v.paused) return;
      if (n === 'timeupdate') { var now = Date.now(); if (now - lastTick < 3000) return; lastTick = now; }
      cur = v; report();
    }, true);
  });
  // Oynatıcının sunduğu ayarlar. Her grup: list [{id,label,on}] ve set(id).
  var row = function(id, label, on){ return {id:id, label:String(label || id).slice(0, 60), on:!!on}; };
  var arr = function(l){ return Array.prototype.slice.call(l || []); };
  var generic = function(o){
    var subs = arr(cur.textTracks).filter(function(t){ return t.kind === 'subtitles' || t.kind === 'captions'; });
    if (!o.subs && subs.length) o.subs = {
      list:[row(-1, 'Kapalı', !subs.some(function(t){ return t.mode === 'showing'; }))].concat(subs.map(function(t, i){ return row(i, t.label || t.language, t.mode === 'showing'); })),
      set:function(id){ subs.forEach(function(t, i){ t.mode = i === id ? 'showing' : 'disabled'; }); }};
    var au = arr(cur.audioTracks);
    if (!o.audio && au.length > 1) o.audio = {list:au.map(function(t, i){ return row(i, t.label || t.language, t.enabled); }),
      set:function(id){ au.forEach(function(t, i){ t.enabled = i === id; }); }};
  };
  var youtube = function(o){
    var p = document.getElementById('movie_player');
    if (!p || !p.getAvailableQualityLevels || !p.contains(cur)) return;
    var names = {highres:'4320p', hd2880:'2880p', hd2160:'2160p', hd1440:'1440p', hd1080:'1080p', hd720:'720p', large:'480p', medium:'360p', small:'240p', tiny:'144p', auto:'Otomatik'};
    var now = p.getPlaybackQuality();
    o.quality = {list:p.getAvailableQualityLevels().map(function(q){ return row(q, names[q] || q, q === now); }), set:function(id){ p.setPlaybackQualityRange(id, id); }};
    var r = p.getPlayerResponse && p.getPlayerResponse();
    var caps = r && r.captions && r.captions.playerCaptionsTracklistRenderer && r.captions.playerCaptionsTracklistRenderer.captionTracks || [];
    var sel = p.getOption && p.getOption('captions', 'track') || {};
    if (caps.length) o.subs = {
      list:[row('', 'Kapalı', !sel.languageCode)].concat(caps.map(function(t){
        var n = t.name && (t.name.simpleText || arr(t.name.runs).map(function(x){ return x.text; }).join(''));
        return row(t.languageCode, n || t.languageCode, sel.languageCode === t.languageCode); })),
      set:function(id){ if (id) { p.loadModule('captions'); p.setOption('captions', 'track', {languageCode:id}); } else p.setOption('captions', 'track', {}); }};
    var au = p.getAvailableAudioTracks && p.getAvailableAudioTracks() || [];
    var ac = p.getAudioTrack && p.getAudioTrack();
    if (au.length > 1) o.audio = {list:au.map(function(t, i){ return row(i, t.getLanguageInfo().name, ac && ac.id === t.id); }), set:function(id){ p.setAudioTrack(au[id]); }};
  };
  var jw = function(o){
    if (typeof window.jwplayer !== 'function') return;
    var j = window.jwplayer(); if (!j || !j.getQualityLevels) return;
    var make = function(l, now, set){ return l && l.length > 1 ? {list:l.map(function(t, i){ return row(i, /^off$/i.test(t.label) ? 'Kapalı' : /^auto$/i.test(t.label) ? 'Otomatik' : t.label || t.name || t.language, i === now); }), set:set} : null; };
    o.quality = make(j.getQualityLevels(), j.getCurrentQuality(), function(i){ j.setCurrentQuality(i); });
    o.audio = make(j.getAudioTracks(), j.getCurrentAudioTrack(), function(i){ j.setCurrentAudioTrack(i); });
    o.subs = make(j.getCaptionsList(), j.getCurrentCaptions(), function(i){ j.setCurrentCaptions(i); });
  };
  var vjs = function(o){
    if (!window.videojs || !window.videojs.getPlayers) return;
    var ps = window.videojs.getPlayers(), p = Object.keys(ps).map(function(k){ return ps[k]; }).filter(function(x){ return x && x.el && x.el() && x.el().contains(cur); })[0];
    if (!p) return;
    var au = arr(p.audioTracks && p.audioTracks());
    if (au.length > 1) o.audio = {list:au.map(function(t, i){ return row(i, t.label || t.language, t.enabled); }), set:function(id){ au[id].enabled = true; }};
    var q = arr(typeof p.qualityLevels === 'function' && p.qualityLevels());
    if (q.length > 1) { var all = q.every(function(l){ return l.enabled; });
      o.quality = {list:[row(-1, 'Otomatik', all)].concat(q.map(function(l, i){ return row(i, l.height ? l.height + 'p' : Math.round(l.bitrate / 1000) + ' kbps', !all && l.enabled); })),
        set:function(id){ q.forEach(function(l, i){ l.enabled = id < 0 || i === id; }); }}; }
  };
  var hlsjs = function(o){
    var h = window.hls; if (!h || h.media !== cur) return;
    if (!o.quality && arr(h.levels).length > 1) o.quality = {list:[row(-1, 'Otomatik', h.autoLevelEnabled)].concat(h.levels.map(function(l, i){ return row(i, l.height ? l.height + 'p' : l.name, !h.autoLevelEnabled && h.currentLevel === i); })), set:function(i){ h.currentLevel = i; }};
    if (!o.audio && arr(h.audioTracks).length > 1) o.audio = {list:h.audioTracks.map(function(t, i){ return row(i, t.name || t.lang, h.audioTrack === i); }), set:function(i){ h.audioTrack = i; }};
    if (!o.subs && arr(h.subtitleTracks).length) o.subs = {list:[row(-1, 'Kapalı', h.subtitleTrack < 0)].concat(h.subtitleTracks.map(function(t, i){ return row(i, t.name || t.lang, h.subtitleTrack === i); })), set:function(i){ h.subtitleTrack = i; h.subtitleDisplay = i >= 0; }};
  };
  var options = function(){
    var o = {};
    [youtube, jw, vjs, hlsjs, generic].forEach(function(f){ try { f(o); } catch (e) {} });
    o.speed = {list:[.5, .75, 1, 1.25, 1.5, 2].map(function(r){ return row(r, r + 'x', cur.playbackRate === r); }), set:function(r){ cur.playbackRate = r; }};
    return o;
  };
  var sendOptions = function(){
    if (!cur) return;
    var o = options(), out = {};
    Object.keys(o).forEach(function(k){ if (o[k]) out[k] = o[k].list; });
    bridge.postMessage(JSON.stringify({opts:out}));
  };
  var command = function(m){
    if (!cur) return;
    if (m.c === 'options') { sendOptions(); return; }
    if (m.c === 'opt') { try { options()[m.k].set(m.id); } catch (e) {} setTimeout(sendOptions, 700); return; }
    if (m.c === 'toggle') { if (cur.paused) cur.play().catch(function(){}); else cur.pause(); }
    else if (m.c === 'skip') cur.currentTime = Math.max(0, cur.currentTime + m.v);
    else if (m.c === 'seek') cur.currentTime = m.v;
    else if (m.c === 'mute') cur.muted = !cur.muted;
    else if (m.c === 'full') {
      // Oynatıcının kendi düğmesi, düğmeleri ve altyazı katmanını da tam ekrana taşır; yoksa yalnız video büyür.
      var only = function(){ if (cur && cur.requestFullscreen) cur.requestFullscreen().catch(function(){ bridge.postMessage('{"nofull":1}'); }); };
      var b = null;
      [['#movie_player', '.ytp-fullscreen-button'], ['.jwplayer', '.jw-icon-fullscreen'], ['.video-js', '.vjs-fullscreen-control'], ['.plyr', '[data-plyr="fullscreen"]'],
        ['.shaka-video-container', '.shaka-fullscreen-button'], ['.art-video-player', '.art-control-fullscreen'], ['.dplayer', '.dplayer-full-icon']].forEach(function(x){
        var p = !b && cur.closest(x[0]); if (p) b = p.querySelector(x[1]);
      });
      if (!b) only(); else { b.click(); setTimeout(function(){ if (!document.fullscreenElement) only(); }, 900); }
    }
  };
  // Altyazı: metni oku, sitenin çizimini gizle; Lazer videonun üstüne kendisi çizer.
  var BOX = '.ytp-caption-window-container,.jw-captions,.vjs-text-track-display,.plyr__captions,.shaka-text-container,.player-timedtext,.art-subtitle,.dplayer-subtitle,.bmpui-ui-subtitle-overlay,.theoplayer-texttracks,.mejs__captions-layer,.fp-captions';
  var subMode = 'site', subTimer = 0, lastCue = '', sheet = null, sheetRoots = [];
  var hideSite = function(on){
    if (!on) { sheetRoots.forEach(function(r){ r.adoptedStyleSheets = arr(r.adoptedStyleSheets).filter(function(s){ return s !== sheet; }); }); sheetRoots = []; return; }
    if (!sheet) { sheet = new CSSStyleSheet(); sheet.insertRule('video::-webkit-media-text-track-container{opacity:0!important}'); sheet.insertRule(BOX + '{opacity:0!important}'); }
    [document, cur && cur.getRootNode()].forEach(function(r){
      if (r && r.adoptedStyleSheets && arr(r.adoptedStyleSheets).indexOf(sheet) < 0) { r.adoptedStyleSheets = arr(r.adoptedStyleSheets).concat(sheet); sheetRoots.push(r); }
    });
  };
  var cueText = function(){
    if (!cur) return '';
    var root = cur.getRootNode(), out = [];
    arr((root.querySelectorAll ? root : document).querySelectorAll(BOX)).forEach(function(e){ var s = (e.innerText || '').trim(); if (s) out.push(s); });
    if (!out.length) arr(cur.textTracks).forEach(function(t){
      if (t.mode === 'showing' && t.kind !== 'chapters' && t.kind !== 'metadata') arr(t.activeCues).forEach(function(c){
        var s = (c.getCueAsHTML ? c.getCueAsHTML().textContent : c.text || '').trim(); if (s) out.push(s);
      });
    });
    return out.join('\n').replace(/\u200b/g, '').replace(/\n{2,}/g, '\n').slice(0, 500);
  };
  var subTick = function(){
    hideSite(true);
    var s = subMode === 'own' ? cueText() : '';
    if (s !== lastCue) { lastCue = s; bridge.postMessage(JSON.stringify({cue:s})); }
  };
  var setSubs = function(mode){
    subMode = mode; lastCue = '';
    clearInterval(subTimer); subTimer = 0;
    if (mode === 'site') { hideSite(false); return; }
    subTick(); subTimer = setInterval(subTick, 120);
  };
  var skip = /^(button|submit|reset|checkbox|radio|range|color|file|image|hidden)$/;
  var editable = function(e){
    return e && (e.isContentEditable || e.tagName === 'TEXTAREA' || (e.tagName === 'INPUT' && !skip.test(e.type)));
  };
  var tell = function(e){
    if (!editable(e)) return;
    var pw = e.type === 'password';
    bridge.postMessage(JSON.stringify({on:true, pw:pw, value: pw || e.isContentEditable ? '' : String(e.value || '').slice(0, 2000)}));
  };
  addEventListener('focusin', function(ev){ tell(ev.composedPath()[0]); }, true);
  addEventListener('mouseup', function(ev){ var e = ev.composedPath()[0]; if (editable(e)) tell(e); }, true);
  addEventListener('focusout', function(ev){ if (editable(ev.composedPath()[0])) bridge.postMessage('{"on":false}'); }, true);
  bridge.onmessage = function(ev){
    var m = JSON.parse(ev.data);
    if (m.width) { if (window === window.top) { setWidth(m.width); fix(); dispatchEvent(new Event('resize')); } return; }
    if (m.c) { command(m); return; }
    if (m.subs) { setSubs(m.subs); return; }
    if (m.css) {
      var s = document.createElement('style'); s.textContent = m.css;
      (document.head || document.documentElement).appendChild(s); return;
    }
    for (var i = 0; i < m.del; i++) document.execCommand('delete');
    if (m.ins) document.execCommand('insertText', false, m.ins);
  };
  // Reklam kutularını gizle: yeni görülen sınıf ve id'leri motora sor.
  var seen = new Set(), timer = 0, fresh = [];
  var ask = function(first){
    timer = 0; var cls = [], ids = [];
    var look = function(e){
      if (e.id && !seen.has('#' + e.id)) { seen.add('#' + e.id); ids.push(e.id); }
      e.classList.forEach(function(k){ if (!seen.has(k)) { seen.add(k); cls.push(k); } });
    };
    // İlk sefer tüm sayfa, sonra yalnızca yeni eklenenler taranır.
    var roots = first ? [document.documentElement] : fresh; fresh = [];
    roots.forEach(function(r){ if (first || r.isConnected) { look(r); r.querySelectorAll('[class],[id]').forEach(look); } });
    if (first || cls.length || ids.length) bridge.postMessage(JSON.stringify({cls:cls, ids:ids, first:first, url:location.href}));
  };
  addEventListener('DOMContentLoaded', function(){
    ask(true);
    new MutationObserver(function(rs){
      rs.forEach(function(r){ r.addedNodes.forEach(function(n){ if (n.nodeType === 1) fresh.push(n); }); });
      if (fresh.length && !timer) timer = setTimeout(ask, 700, false);
    }).observe(document.documentElement, {childList:true, subtree:true});
  });
})();"""
}
