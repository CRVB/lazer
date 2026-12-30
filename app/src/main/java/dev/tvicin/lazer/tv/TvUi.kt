package dev.tvicin.lazer.tv

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import org.json.JSONObject
import dev.tvicin.lazer.R
import dev.tvicin.lazer.ui.Sym

@Composable
fun TvScreen(a: TvActivity) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density * a.ui, d.fontScale)) { Screen(a) }
}

@Composable
private fun Screen(a: TvActivity) {
    val b = a.browser
    val c = MaterialTheme.colorScheme
    LaunchedEffect(b) {
        snapshotFlow { b.summary().toString() }.conflate().collect { a.sendTabs(JSONObject(it)); delay(400) }
    }
    Box(Modifier.fillMaxSize().background(c.surface)) {
        Column(Modifier.fillMaxSize()) {
            TabStrip(a)
            Toolbar(a)
            Box(Modifier.fillMaxSize()) {
                AndroidView({ b.holder }, Modifier.fillMaxSize())
                if (b.current.url.isEmpty()) HomePage(a)
            }
        }
        b.fullscreen?.let { v ->
            key(v) {
                AndroidView({ (v.parent as? ViewGroup)?.removeView(v); v }, Modifier.fillMaxSize().background(Color.Black))
            }
        }
        Subtitle(a)
        a.menu?.let { Menu(a, it) }
        OsdView(a, Modifier.align(Alignment.TopEnd))
        a.pairCode?.let { Pairing(it) }
    }
}

/** Altyazı; sekme ölçeğinden bağımsız, ekran yüksekliğine göre boyutlanır. */
@Composable
private fun Subtitle(a: TvActivity) {
    val s = a.browser.subs
    var sample by remember { mutableStateOf(false) }
    LaunchedEffect(a.subsPreview) { if (a.subsPreview != 0L) { sample = true; delay(2500); sample = false } }
    if (s.mode != "own") return
    val text = a.browser.cue.takeIf { a.browser.fullscreen != null }.orEmpty().ifEmpty { if (sample) "Altyazı böyle görünecek" else return }
    BoxWithConstraints(Modifier.fillMaxSize(), Alignment.BottomCenter) {
        val h = constraints.maxHeight
        val d = LocalDensity.current
        val px = h * .05f * s.size / 100
        val style = with(d) {
            MaterialTheme.typography.titleLarge.copy(fontSize = px.toSp(), lineHeight = (px * 1.3f).toSp(), letterSpacing = 0.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        }
        val back = when (s.back) { "none" -> Color.Transparent; "full" -> Color.Black; else -> Color.Black.copy(alpha = .6f) }
        val ink = when (s.color) { "yellow" -> Color(0xFFFFE14D); "gray" -> Color(0xFFBDBDBD); "green" -> Color(0xFF7CF59A); else -> Color.White }
        val pad = with(d) { (px * .35f).toDp() }
        Box(Modifier.padding(bottom = with(d) { (h * s.bottom / 100f).toDp() }).widthIn(max = maxWidth * .84f)
            .background(back, RoundedCornerShape(pad)).padding(horizontal = pad, vertical = pad / 3)) {
            // Arka plan yokken bile açık sahnelerde okunsun diye siyah kenar çizgisi.
            Text(text, style = style.copy(drawStyle = Stroke(px * .13f, join = StrokeJoin.Round)), color = Color.Black)
            Text(text, style = style, color = ink)
        }
    }
}

@Composable
private fun OsdView(a: TvActivity, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val now = a.osd
    // Kaybolurken içeriği boşalmasın diye son bilgi tutulur.
    var last by remember { mutableStateOf<Osd?>(null) }
    LaunchedEffect(now) { if (now != null) { last = now; delay(1800); a.osd = null } }
    AnimatedVisibility(now != null, modifier.padding(24.dp), enter = fadeIn(), exit = fadeOut()) {
        (now ?: last)?.let {
            Surface(shape = RoundedCornerShape(24.dp), color = c.surfaceContainerHighest.copy(alpha = .92f), contentColor = c.onSurface) {
                Row(Modifier.padding(start = 18.dp, end = 24.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Sym(it.icon, null, Modifier.size(28.dp), c.primary)
                    Text(it.text, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

@Composable
private fun TabStrip(a: TvActivity) {
    val b = a.browser
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        b.tabs.forEach { t ->
            val on = t === b.current
            val src = remember { MutableInteractionSource() }
            val hover by src.collectIsHoveredAsState()
            Row(
                Modifier.weight(1f, false).widthIn(max = 200.dp).fillMaxHeight().padding(top = 4.dp)
                    .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                    .background(if (on) c.surfaceContainerHigh else if (hover) c.surfaceContainer else Color.Transparent)
                    .hoverable(src).clickable { if (!on) b.select(t) }.padding(start = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val ic = t.icon
                if (ic != null) Image(ic.asImageBitmap(), null, Modifier.size(14.dp)) else Sym(R.drawable.ic_language, null, Modifier.size(14.dp), c.onSurfaceVariant)
                Text(t.title, Modifier.weight(1f).padding(horizontal = 8.dp), color = if (on) c.onSurface else c.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Tool(R.drawable.ic_close, "Sekmeyi kapat", 22) { b.close(t) }
            }
        }
        Tool(R.drawable.ic_add, "Yeni sekme", 28) { b.newTab() }
      }
        Row(Modifier.padding(start = 8.dp).height(28.dp).clip(CircleShape).background(c.surfaceContainerHigh).clickable(onClickLabel = "Uygulamayı kapat") { a.quit() }
            .padding(start = 8.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Sym(R.drawable.ic_close, null, Modifier.size(16.dp), c.onSurface)
            Text("Uygulamayı kapat", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium, color = c.onSurface)
        }
    }
}

@Composable
private fun Tool(icon: Int, desc: String, size: Int = 34, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(size.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick), Alignment.Center) {
        Sym(icon, desc, Modifier.size((size * .58f).dp), if (enabled) c.onSurfaceVariant else c.onSurfaceVariant.copy(alpha = .35f))
    }
}

@Composable
private fun Toolbar(a: TvActivity) {
    val b = a.browser
    val t = b.current
    val c = MaterialTheme.colorScheme
    Column(Modifier.background(c.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 8.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
            Tool(R.drawable.ic_arrow_back, "Geri", enabled = t.canBack) { b.back() }
            Tool(R.drawable.ic_arrow_forward, "İleri", enabled = t.canForward) { b.forward() }
            Tool(R.drawable.ic_refresh, "Yenile", enabled = t.url.isNotEmpty()) { t.web?.reload() ?: b.select(t) }
            // Yeni sekmede arama kutusu sayfanın ortasında durur; aynı anda tek kutu olsun.
            if (t.url.isEmpty()) Spacer(Modifier.weight(1f)) else Omnibox(a, Modifier.weight(1f).padding(horizontal = 6.dp).height(32.dp))
            if (t.url.isNotEmpty()) {
                val on = b.ads.enabledOn(t.url)
                Row(Modifier.height(30.dp).clip(CircleShape).background(if (on) c.secondaryContainer else c.surfaceContainerHighest)
                    .clickable { b.ads.toggle(t.url); t.web?.reload() }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Sym(if (on) R.drawable.ic_shield else R.drawable.ic_remove_moderator, "Reklam engelleme", Modifier.size(16.dp), if (on) c.onSecondaryContainer else c.outline)
                    Text(if (on) "${t.blocked}" else "Kapalı", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium, color = if (on) c.onSecondaryContainer else c.outline)
                }
                Spacer(Modifier.width(6.dp))
            }
            ZoomButton(b)
            Row(Modifier.padding(start = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Sym(if (a.phone != null) R.drawable.ic_wifi_tethering else R.drawable.ic_link_off, null, Modifier.size(16.dp), if (a.phone != null) c.primary else c.outline)
                Text(a.phone ?: "Telefon yok", Modifier.padding(start = 6.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (t.progress < 100 && t.url.isNotEmpty())
                Box(Modifier.fillMaxHeight().fillMaxWidth(t.progress / 100f).background(c.primary))
        }
    }
}

private val widths = listOf(2560, 1920, 1600, 1360, 1120, 960, 800)

@Composable
private fun ZoomButton(b: Browser) {
    val c = MaterialTheme.colorScheme
    val i = widths.indices.minBy { kotlin.math.abs(widths[it] - b.pageWidth) }
    Row(Modifier.clip(CircleShape).background(c.surfaceContainerHighest), verticalAlignment = Alignment.CenterVertically) {
        ZoomStep("−", "Küçült", i > 0) { b.updateWidth(widths[i - 1]) }
        Text("%${1360 * 100 / b.pageWidth}", style = MaterialTheme.typography.labelMedium, color = c.onSurface)
        ZoomStep("+", "Büyüt", i < widths.lastIndex) { b.updateWidth(widths[i + 1]) }
    }
}

@Composable
private fun ZoomStep(s: String, desc: String, on: Boolean, f: () -> Unit) =
    Box(Modifier.size(30.dp).clip(CircleShape).clickable(on, onClickLabel = desc, onClick = f), Alignment.Center) {
        Text(s, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (on) 1f else .35f), fontSize = 16.sp, style = MaterialTheme.typography.labelLarge)
    }

@Composable
private fun Omnibox(a: TvActivity, modifier: Modifier, big: Boolean = false) {
    val focus = remember { FocusRequester() }
    val c = MaterialTheme.colorScheme
    val url = a.browser.current.url
    Row(modifier.clip(CircleShape).background(if (a.omniFocused && !big) c.surface else c.surfaceContainerHighest)
        .then(if (big && a.omniFocused) Modifier.border(2.dp, c.primary, CircleShape) else Modifier)
        .clickable(remember { MutableInteractionSource() }, null) { focus.requestFocus() }.padding(horizontal = if (big) 22.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Sym(if (url.startsWith("https") && !a.omniFocused) R.drawable.ic_lock else R.drawable.ic_search, null, Modifier.size(if (big) 24.dp else 15.dp), if (big) c.primary else c.onSurfaceVariant)
        Box(Modifier.weight(1f).padding(start = 10.dp), Alignment.CenterStart) {
            val base = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium
            val style = base.copy(color = c.onSurface)
            BasicTextField(
                a.omni, { a.omni = it }, Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { a.setOmniFocus(it.isFocused) },
                singleLine = true, textStyle = if (a.omniFocused) style else style.copy(color = Color.Transparent), cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { a.submit() }),
            )
            if (!a.omniFocused || a.omni.text.isEmpty()) Text(
                if (a.omniFocused || url.isEmpty()) "Google'da ara veya adres yaz" else pretty(url), color = if (a.omniFocused || url.isEmpty()) c.onSurfaceVariant else c.onSurface,
                style = base, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun pretty(u: String) = Uri.decode(u.removePrefix("https://").removePrefix("www.").removeSuffix("/"))

private val shortcuts = listOf(
    Triple("YouTube", "https://www.youtube.com", 0xFFEA4335),
    Triple("Google", "https://www.google.com", 0xFF4285F4),
    Triple("Letterboxd", "https://letterboxd.com", 0xFF00C030),
    Triple("IMDb", "https://www.imdb.com", 0xFFF5C518),
)

@Composable
private fun HomePage(a: TvActivity) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(c.surface), Arrangement.Center, Alignment.CenterHorizontally) {
        Omnibox(a, Modifier.width(560.dp).height(60.dp), big = true)
        if (a.phone == null) Text("Telefonunda Lazer'i aç ve bu TV'yi seç", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            shortcuts.forEach { (name, url, color) ->
                Column(Modifier.clip(RoundedCornerShape(20.dp)).clickable { a.browser.go(url) }.width(96.dp).padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(48.dp).clip(CircleShape).background(c.surfaceContainerHigh), Alignment.Center) {
                        Text(name.take(1), color = Color(color), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                    }
                    Text(name, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge, color = c.onSurface)
                }
            }
        }
    }
}

@Composable
private fun Menu(a: TvActivity, m: ContextMenu) {
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { a.menu = null }) {
        val items = buildList {
            m.link?.let { l ->
                add(Triple(R.drawable.ic_open_in_new, "Bağlantıyı yeni sekmede aç") { a.browser.newTab(l) })
                add(Triple(R.drawable.ic_content_copy, "Bağlantıyı kopyala") {
                    a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("url", l))
                })
            }
            add(Triple(R.drawable.ic_arrow_back, "Geri") { a.browser.back(); Unit })
            add(Triple(R.drawable.ic_arrow_forward, "İleri") { a.browser.forward() })
            add(Triple(R.drawable.ic_refresh, "Yenile") { a.browser.current.web?.reload(); Unit })
        }
        val x = m.x.toInt().coerceAtMost(constraints.maxWidth - (520 * a.ui).toInt())
        val y = m.y.toInt().coerceAtMost(constraints.maxHeight - ((items.size * 76 + 32) * a.ui).toInt())
        Surface(Modifier.offset { IntOffset(x, y) }.width(250.dp), RoundedCornerShape(16.dp), c.surfaceContainerHighest, shadowElevation = 6.dp) {
            Column(Modifier.padding(vertical = 8.dp)) {
                items.forEach { (icon, label, run) ->
                    Row(Modifier.fillMaxWidth().height(38.dp).clickable { a.menu = null; run() }.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Sym(icon, null, Modifier.size(18.dp), c.onSurfaceVariant)
                        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun Pairing(code: String) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)), Alignment.Center) {
        Surface(shape = RoundedCornerShape(28.dp), color = c.surfaceContainerHigh) {
            Column(Modifier.padding(horizontal = 48.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Telefonu eşleştir", style = MaterialTheme.typography.headlineSmall)
                Text("Bu kodu telefonuna yaz", Modifier.padding(top = 8.dp, bottom = 24.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                Text(code.chunked(3).joinToString(" "), color = c.primary, style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Medium, letterSpacing = 4.sp)
            }
        }
    }
}
