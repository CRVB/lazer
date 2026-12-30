package dev.tvicin.lazer.tv

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.phlox.tvwebbrowser.adblock.FilterCompiler
import com.phlox.tvwebbrowser.adblock.FilterEngine
import com.phlox.tvwebbrowser.adblock.MatchResult
import com.phlox.tvwebbrowser.adblock.ResourceType
import com.phlox.tvwebbrowser.adblock.psl.PublicSuffixList
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private val LISTS = listOf(
    "https://easylist.to/easylist/easylist.txt",
    "https://easylist.to/easylist/easyprivacy.txt",
    "https://filters.adtidy.org/extension/ublock/filters/13.txt", // AdGuard Türkçe
)
private const val WEEK = 7 * 24 * 3600_000L

/** TV Bro'nun filtre motorunu WebView'a bağlar. Listeler haftada bir yenilenir, derlenmiş hâli diskte durur. */
class AdBlock(private val ctx: Context) {
    private val ready = CountDownLatch(1)
    @Volatile private var engine: FilterEngine? = null
    private val prefs = ctx.getSharedPreferences("ads", Context.MODE_PRIVATE)
    private var off by mutableStateOf(prefs.getStringSet("off", emptySet())!!.toSet())

    init {
        thread(name = "adblock", priority = Thread.MIN_PRIORITY) {
            try {
                val psl = PublicSuffixList.load(ctx.assets.open("adblock/psl.txt").use { it.readBytes() })
                val file = File(ctx.filesDir, "filters.bin")
                if (file.exists()) engine = runCatching { FilterEngine.load(file, psl) }.getOrNull()
                if (engine != null) ready.countDown()
                if (engine == null || System.currentTimeMillis() - file.lastModified() > WEEK) {
                    val c = FilterCompiler()
                    LISTS.forEach { u -> open(u).bufferedReader().useLines { c.addList(it) } }
                    val e = c.build(psl)
                    e.writeTo(file)
                    engine = e
                }
                Log.i("Lazer", "adblock: ${engine?.filterCount} filtre")
            } catch (e: Exception) { Log.w("Lazer", "adblock", e) } finally { ready.countDown() }
        }
    }

    private fun open(u: String) = (URL(u).openConnection() as HttpURLConnection).run {
        connectTimeout = 15_000; readTimeout = 30_000
        check(responseCode == 200) { "$u: $responseCode" }
        inputStream
    }

    private fun host(u: String) = Uri.parse(u).host?.removePrefix("www.").orEmpty()
    fun enabledOn(page: String) = host(page) !in off
    fun toggle(page: String) {
        val h = host(page)
        off = if (h in off) off - h else off + h
        prefs.edit().putStringSet("off", off).apply()
    }

    fun blocks(r: WebResourceRequest, page: String): Boolean {
        // Uygulama yeni açıldıysa filtreler yüklenene dek kısa süre bekle (arka plan iş parçacığındayız).
        if (engine == null) ready.await(5, TimeUnit.SECONDS)
        val e = engine ?: return false
        if (!enabledOn(page)) return false
        // Güvenlik doğrulamasının dosyaları eksik kalırsa kontrol hiç geçilemez.
        if (r.url.host == "challenges.cloudflare.com" || r.url.path.orEmpty().startsWith("/cdn-cgi/challenge-platform/")) return false
        val url = r.url.toString()
        val accept = r.requestHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value
        return e.match(url, r.url.host ?: return false, page, Uri.parse(page).host,
            ResourceType.guessFromAccept(accept, url, false)) == MatchResult.BLOCK
    }

    fun cancelNavigation(url: Uri, page: String): Boolean {
        val e = engine ?: return false
        if (page.isEmpty() || !enabledOn(page)) return false
        return e.matchNavigation(url.toString(), url.host ?: return false, page, Uri.parse(page).host) == MatchResult.BLOCK
    }

    fun hiding(page: String, m: JSONObject): String {
        val e = engine ?: return ""
        if (!enabledOn(page)) return ""
        val doc = m.optString("url").takeIf { it.startsWith("http") } ?: page
        val h = Uri.parse(doc).host ?: return ""
        val base = e.hidingStyles(doc, h)
        val css = if (m.optBoolean("first")) base.css else ""
        return if (base.generic) css + "\n" + e.genericHidingStyles(doc, h, m.optJSONArray("cls").strings(), m.optJSONArray("ids").strings()) else css
    }

    private fun JSONArray?.strings() = if (this == null) emptyList() else List(length()) { optString(it) }
}
