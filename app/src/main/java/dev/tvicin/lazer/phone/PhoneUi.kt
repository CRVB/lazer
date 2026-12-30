package dev.tvicin.lazer.phone

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import androidx.compose.ui.text.style.TextOverflow
import dev.tvicin.lazer.R
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.tvicin.lazer.net.NAME_PREFIX
import dev.tvicin.lazer.ui.Sym

@Composable
fun PhoneScreen(a: PhoneActivity) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (a.control) Control(a) else when (a.stage) {
                Stage.Search -> Search(a)
                Stage.Connecting -> Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("${a.tvName.removePrefix(NAME_PREFIX)} ile bağlanılıyor", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.titleMedium)
                }
                Stage.Code -> CodeEntry(a.tvName.removePrefix(NAME_PREFIX), a.wrongCode, false, a::sendCode)
                Stage.Remote -> if (a.away) Away(a) else Remote(a)
            }
        }
    }
    BackHandler(a.control || a.stage != Stage.Search) {
        when {
            a.control -> a.closeControl()
            a.stage == Stage.Remote && !a.away -> a.key("back")
            else -> a.leave()
        }
    }
}

@Composable
private fun Search(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text("TV'ni seç", Modifier.padding(top = 48.dp), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Medium)
        Text("İkisi aynı Wi-Fi'da olmalı. TV'de Lazer kapalıysa telefonun kumanda olur.", Modifier.padding(top = 12.dp, bottom = 32.dp),
            style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
        a.error?.let {
            Surface(Modifier.fillMaxWidth().padding(bottom = 16.dp), RoundedCornerShape(16.dp), c.errorContainer) { Text(it, Modifier.padding(16.dp), color = c.onErrorContainer) }
        }
        if (!a.laser.available) Text("Bu telefonda jiroskop yok, lazer çalışmaz.", color = c.error)
        val names = (a.tvs.keys.map { it.removePrefix(NAME_PREFIX) } + a.remotes.keys).distinct().sorted()
        names.forEach { n ->
            val lazer = NAME_PREFIX + n in a.tvs
            Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(24.dp)).clickable { if (lazer) a.connect(NAME_PREFIX + n) else a.openControl(n) }, color = c.secondaryContainer) {
                Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Sym(R.drawable.ic_tv, null, Modifier.size(28.dp), c.onSecondaryContainer)
                    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                        Text(n, style = MaterialTheme.typography.titleLarge, color = c.onSecondaryContainer)
                        if (!lazer) Text("Kumanda olarak bağlan", style = MaterialTheme.typography.bodyMedium, color = c.onSecondaryContainer)
                    }
                    if (lazer && n in a.remotes) FilledIconButton({ a.openControl(n) }, Modifier.size(48.dp)) { Sym(R.drawable.ic_remote, "$n kumandasını aç") }
                }
            }
        }
        if (names.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            Text("TV aranıyor", Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** TV'de uygulama kapalıyken: kumandaya dokunmadan tek düğmeyle açılır. */
@Composable
private fun Away(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    LaunchedEffect(a.opening) { if (a.opening) { delay(8000); a.openTimedOut() } }
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Sym(R.drawable.ic_tv, null, Modifier.size(64.dp), c.primary)
        Text("Lazer TV'de kapalı", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineSmall)
        Text(if (a.canOpen) "${a.tvName.removePrefix(NAME_PREFIX)} telefonunu bekliyor." else "Telefondan açabilmek için TV'de Lazer'e \"diğer uygulamaların üzerinde göster\" izni ver. Şimdilik kumandayla açabilirsin.",
            Modifier.padding(top = 8.dp, bottom = 32.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
        Button({ a.openTv() }, Modifier.fillMaxWidth().height(72.dp), enabled = !a.opening) {
            Text(if (a.opening) "Açılıyor" else "TV'de aç", style = MaterialTheme.typography.titleLarge)
        }
        ControlButton(a)
        TextButton({ a.leave() }, Modifier.padding(top = 8.dp)) { Text("Bağlantıyı kes") }
    }
}

/** [hex]: TV'nin kendi kumanda servisi kodda A-F harflerini de kullanır. */
@Composable
internal fun CodeEntry(tv: String, wrong: Boolean, hex: Boolean, send: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(wrong) { if (wrong) code = "" }
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text("Kodu yaz", Modifier.padding(top = 48.dp), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Medium)
        Text("$tv ekranında 6 haneli bir kod görünüyor." + if (hex) " Kumandayı bir kez eşleştirmen yeterli." else "", Modifier.padding(top = 12.dp, bottom = 32.dp),
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            code, { v ->
                code = v.uppercase(java.util.Locale.ROOT).filter { it in '0'..'9' || hex && it in 'A'..'F' }.take(6)
                if (code.length == 6) send(code)
            },
            Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, isError = wrong,
            supportingText = { if (wrong) Text("Kod yanlış, tekrar dene") },
            textStyle = MaterialTheme.typography.headlineLarge.copy(textAlign = TextAlign.Center, letterSpacing = 8.sp),
            keyboardOptions = if (hex) KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
                else KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            shape = RoundedCornerShape(20.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Remote(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    var typing by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var tabs by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    // Klavye kendiliğinden açılmaz; yazı alanı seçilince önce ses önerilir.
    LaunchedEffect(a.field) { if (a.field == null) typing = false }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        if (!typing) a.media?.let { PlayerCard(a, it) { a.askOptions(); options = true } }
        if (!typing) {
            Row(Modifier.height(56.dp), Arrangement.spacedBy(3.dp)) {
                Key(R.drawable.ic_arrow_back, "Geri", first = true) { a.key("back") }
                Key(R.drawable.ic_refresh, "Yenile") { a.command("reload") }
                Key(R.drawable.ic_tab, "${a.tabs.size} sekme") { tabs = true }
                Box(Modifier.weight(.6f)) {
                    var menu by remember { mutableStateOf(false) }
                    Row { Key(R.drawable.ic_more_vert, "Diğer", last = true) { menu = true } }
                    DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                        MenuRow(R.drawable.ic_mouse, "Sağ tık", a.cursorOn) { menu = false; a.button(2, true); a.button(2, false) }
                        MenuRow(R.drawable.ic_keyboard, "Klavye") { menu = false; typing = true }
                        MenuRow(R.drawable.ic_remote, "TV kumandası", a.hasRemote()) { menu = false; a.openControl() }
                        MenuRow(R.drawable.ic_settings, "Ayarlar") { menu = false; settings = true }
                    }
                }
            }
        }
        Pad(a, Modifier.weight(1f).fillMaxWidth())
        val input = a.field != null || typing || a.voice.error != null
        if (!input) CursorSlide(a)
        AnimatedVisibility(input) { InputPanel(a, typing) { typing = it } }
    }
    if (options && a.media != null) Sheet({ options = false }) { PlayerOptions(a) }
    if (tabs) Sheet({ tabs = false }) { Tabs(a) { tabs = false } }
    if (settings) Sheet({ settings = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            if (a.volumeMax > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("TV sesi", style = MaterialTheme.typography.titleLarge)
                    if (a.tvMuted || a.volume == 0) Text("Kapalı", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium, color = c.error)
                }
                Volume(a)
                Spacer(Modifier.height(16.dp))
            }
            Text("TV ekranı", style = MaterialTheme.typography.titleLarge)
            Stepper("Sayfa ölçeği", "%${1360 * 100 / a.pageWidth}", { a.setPage((a.pageWidth * 1.12f).toInt().coerceAtMost(2560)) }, { a.setPage((a.pageWidth / 1.12f).toInt().coerceAtLeast(800)) })
            Stepper("Sekme ve menü ölçeği", "%${(a.tvUi * 100).roundToInt()}", { a.setUi((a.tvUi - .1f).coerceAtLeast(.7f)) }, { a.setUi((a.tvUi + .1f).coerceAtMost(1.6f)) })
            Spacer(Modifier.height(24.dp))
            SubtitleLook(a)
            Spacer(Modifier.height(24.dp))
            Text("Tarayıcı", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Bu sitede reklam engelle", style = MaterialTheme.typography.bodyLarge)
                    Text("${a.blocked} istek engellendi", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                }
                Switch(a.adsOn, { a.command("ads") }, enabled = a.tabs.any { it.id == a.tabId && it.url.isNotEmpty() })
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Bu sitede masaüstü kimliği", style = MaterialTheme.typography.bodyLarge)
                    Text("Güvenlik kontrolü takılırsa kapat", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                }
                Switch(a.desktopOn, { a.command("desktop") }, enabled = a.tabs.any { it.id == a.tabId && it.url.isNotEmpty() })
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ a.command("reload") }, Modifier.weight(1f)) { Text("Sayfayı yenile") }
                FilledTonalButton({ a.command("forward") }, Modifier.weight(1f), enabled = a.canForward) { Text("İleri") }
            }
            var sure by remember { mutableStateOf(false) }
            TextButton({ if (sure) a.command("clear"); sure = !sure }, Modifier.padding(top = 4.dp)) {
                Text(if (sure) "Emin misin? Sitelerdeki oturumların kapanır" else "Çerezleri ve önbelleği temizle", color = c.error)
            }
            Spacer(Modifier.height(16.dp))
            Text("Lazer hassasiyeti", style = MaterialTheme.typography.titleLarge)
            Text("Sağa kaydırdıkça küçük bilek hareketleri imleci daha uzağa götürür.", Modifier.padding(vertical = 8.dp), color = c.onSurfaceVariant)
            Slider(70f - a.span, { a.updateSpan(70f - it) }, valueRange = 10f..52f)
            FilledTonalButton({ settings = false; a.command("quit") }, Modifier.fillMaxWidth().padding(top = 20.dp).height(64.dp)) {
                Sym(R.drawable.ic_close, null, Modifier.size(26.dp))
                Text("TV'deki uygulamayı kapat", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
            }
            OutlinedButton({ settings = false; a.leave() }, Modifier.fillMaxWidth().padding(top = 8.dp).height(64.dp)) {
                Sym(R.drawable.ic_link_off, null, Modifier.size(26.dp))
                Text("TV bağlantısını kes", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/**
 * Yarım açık durağı yok ve boyu ekranın %80'ini geçmez. Tepeye değen panelin durum çubuğu boşluğu
 * değişir, boyu yeniden hesaplanır ve hızlı fırlatınca zıplar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(close: () -> Unit, content: @Composable () -> Unit) =
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Box(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .8f).dp)) { content() }
    }

/** Yalnızca TV'de yazı alanı etkinken en altta açılır: klavye ve mikrofon. Söz yazılınca mikrofon Enter'a dönüşür. */
@Composable
private fun InputPanel(a: PhoneActivity, typing: Boolean, setTyping: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    val v = a.voice
    val said = a.spoken
    // Basılı tutulan düğme dinleme bitmeden ekrandan kalkmamalı, yoksa dinleme kesilir.
    val done = said != null && (!v.active || a.redoing)
    Surface(Modifier.fillMaxWidth().animateContentSize(), RoundedCornerShape(28.dp), c.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp), Arrangement.spacedBy(10.dp)) {
            if (typing) Typing(a) { setTyping(false) }
            else Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val error = v.error
                Text(when {
                    v.active -> v.partial.ifEmpty { "Dinliyorum" }
                    error != null -> error
                    !said.isNullOrEmpty() -> said
                    a.field?.password == true -> "Şifre alanı etkin"
                    a.draft.text.isNotEmpty() -> a.draft.text
                    else -> "Yazı alanı etkin"
                }, Modifier.weight(1f).padding(vertical = 8.dp), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                    color = if (error != null && !v.active) c.error else c.onSurface)
                if (!v.active && (error != null || said != null)) IconButton({ v.error = null; a.keepSpoken() }) { Sym(R.drawable.ic_close, "Kapat") }
            }
            if (done) TalkButton(a, "Yeniden söyle", true, Modifier.fillMaxWidth().height(52.dp))
            if (a.field != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!typing) FilledTonalIconButton({ setTyping(true) }, Modifier.size(64.dp)) { Sym(R.drawable.ic_keyboard, "Klavyeyi aç") }
                if (done) Button({ a.enter() }, Modifier.weight(1f).height(64.dp), enabled = !v.active && !said.isNullOrEmpty()) {
                    Sym(R.drawable.ic_keyboard_return, null)
                    Text("Enter", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                } else TalkButton(a, "Bas konuş", false, Modifier.weight(1f).height(64.dp))
            }
        }
    }
}

@Composable
private fun MenuRow(icon: Int, label: String, enabled: Boolean = true, f: () -> Unit) =
    DropdownMenuItem({ Text(label, style = MaterialTheme.typography.bodyLarge) }, f, leadingIcon = { Sym(icon, null) }, enabled = enabled)

/** İmleç sürgüsü; çekmek şart değil, dokunmak da yeter. Sağa çekince ortalar ve yaylanıp döner, sola çekince jiroskop durur ve topuz solda kalır. */
@Composable
private fun CursorSlide(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp).clip(CircleShape).background(c.surfaceContainerHighest)) {
        val max = (constraints.maxWidth - with(LocalDensity.current) { 88.dp.toPx() }) / 2
        val x = remember { Animatable(if (a.cursorOn) 0f else -max) }
        val spring = spring<Float>(dampingRatio = .55f, stiffness = 380f)
        LaunchedEffect(a.cursorOn, max) { x.animateTo(if (a.cursorOn) 0f else -max, spring) }
        val pull = (x.value / max).coerceIn(-1f, 1f)
        val tint by animateColorAsState(if (!a.cursorOn || pull < -.6f) c.outline else if (pull > .6f) c.tertiary else c.primary)
        fun stop() { if (a.cursorOn) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); a.toggleCursor() } }
        fun center() { haptic.performHapticFeedback(HapticFeedbackType.LongPress); if (a.cursorOn) a.laser.center() else a.toggleCursor() }
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            // Çekilen yöndeki yazı belirginleşir. Yazılara dokunmak da aynı işi yapar.
            Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = ::stop), Alignment.Center) {
                if (a.cursorOn) Text("Durdur", color = c.onSurfaceVariant.copy(alpha = .6f + .4f * (-pull).coerceAtLeast(0f)), style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(88.dp))
            Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = ::center), Alignment.Center) {
                Text(if (a.cursorOn) "Ortala" else "Başlat", color = c.onSurfaceVariant.copy(alpha = .6f + .4f * pull.coerceAtLeast(0f)), style = MaterialTheme.typography.labelLarge)
            }
        }
        Box(
            Modifier.align(Alignment.Center).offset { IntOffset(x.value.roundToInt(), 0) }.padding(4.dp).size(80.dp, 48.dp).clip(CircleShape).background(tint)
                .clickable(onClickLabel = if (a.cursorOn) "Ortala" else "Başlat", onClick = ::center)
                .pointerInput(max) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val p = x.value / max
                            if (a.cursorOn) { if (p > .6f) center() else if (p < -.6f) stop() } else if (p > -.5f) center()
                            scope.launch { x.animateTo(if (a.cursorOn) 0f else -max, spring) }
                        },
                        onDragCancel = { scope.launch { x.animateTo(if (a.cursorOn) 0f else -max, spring) } },
                    ) { ch, d -> ch.consume(); scope.launch { x.snapTo((x.value + d).coerceIn(-max, max)) } }
                },
            Alignment.Center,
        ) {
            Sym(if (!a.cursorOn || pull < -.6f) R.drawable.ic_near_me_disabled else if (pull > .6f) R.drawable.ic_my_location else R.drawable.ic_near_me, null, tint = c.surface)
        }
    }
}

@Composable
private fun Stepper(label: String, value: String, less: () -> Unit, more: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        FilledTonalButton(less) { Text("−", style = MaterialTheme.typography.titleLarge) }
        Text(value, Modifier.width(64.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        FilledTonalButton(more) { Text("+", style = MaterialTheme.typography.titleLarge) }
    }

/** Kıs, sessize al (seviye ortasında yazar), artır. */
@Composable
private fun Volume(a: PhoneActivity) {
    val step = (a.volumeMax / 50).coerceAtLeast(1)
    val shape = RoundedCornerShape(28.dp)
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).height(88.dp), Arrangement.spacedBy(8.dp)) {
        FilledTonalButton({ a.changeVolume((a.volume - step).coerceAtLeast(0)) }, Modifier.weight(1f).fillMaxHeight(), shape = shape) {
            Sym(R.drawable.ic_volume_down, "TV sesini kıs", Modifier.size(36.dp))
        }
        Button({ a.command("mute") }, Modifier.weight(1f).fillMaxHeight(), shape = shape, contentPadding = PaddingValues(4.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${a.volume}", style = MaterialTheme.typography.headlineMedium)
                Text(if (a.tvMuted) "Sesi aç" else "Kapat", style = MaterialTheme.typography.labelLarge)
            }
        }
        FilledTonalButton({ a.changeVolume((a.volume + step).coerceAtMost(a.volumeMax)) }, Modifier.weight(1f).fillMaxHeight(), shape = shape) {
            Sym(R.drawable.ic_volume_up, "TV sesini artır", Modifier.size(36.dp))
        }
    }
}

private fun clock(s: Double): String {
    val t = s.toInt()
    return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
}

@Composable
private fun Tabs(a: PhoneActivity, close: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(8.dp)) {
        Text("TV'deki sekmeler", Modifier.padding(8.dp), style = MaterialTheme.typography.titleLarge)
        a.tabs.forEach { t ->
            val on = t.id == a.tabId
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(if (on) c.secondaryContainer else c.surfaceContainerHigh)
                .clickable { a.tab("select", t.id); close() }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (t.url.isNotEmpty()) Text(t.url.substringAfter("://").removePrefix("www."), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
                IconButton({ a.tab("close", t.id) }) { Sym(R.drawable.ic_close, "${t.title} sekmesini kapat") }
            }
        }
        Button({ a.key("tab"); close() }, Modifier.fillMaxWidth().height(56.dp)) {
            Sym(R.drawable.ic_add, null)
            Text("Yeni sekme", Modifier.padding(start = 8.dp))
        }
    }
}

/** Videonun şu anki saniyesi; TV'den gelen son bilgiyle telefonda ilerletilir. */
@Composable
private fun position(m: Media): State<Double> = produceState(m.pos, m) {
    while (true) {
        val p = m.pos + if (m.playing) (SystemClock.elapsedRealtime() - m.at) / 1000.0 * m.rate else 0.0
        value = if (m.dur > 0) p.coerceAtMost(m.dur) else p
        if (!m.playing) break
        delay(500)
    }
}

@Composable
private fun Seek(a: PhoneActivity, m: Media) {
    if (m.dur <= 0) return
    var drag by remember { mutableStateOf<Float?>(null) }
    val now by position(m)
    Slider(drag ?: (now / m.dur).toFloat().coerceIn(0f, 1f), { drag = it }, onValueChangeFinished = { drag?.let { a.mediaCmd("seek", it * m.dur) }; drag = null })
    Row {
        Text(clock(drag?.let { it * m.dur } ?: now), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Text(clock(m.dur), style = MaterialTheme.typography.labelLarge)
    }
}

/** Yalnızca videonun oynatıcısının gerçekten sunduğu ayarlar listelenir. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerOptions(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    val all = a.options
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), Arrangement.spacedBy(8.dp)) {
        if (all == null) {
            Text("Oynatıcının ayarları alınıyor", Modifier.padding(vertical = 24.dp), style = MaterialTheme.typography.titleMedium)
            SubtitleLook(a)
            return@Column
        }
        listOf("subs" to "Altyazı", "audio" to "Ses dili", "quality" to "Kalite", "speed" to "Hız").forEach { (kind, title) ->
            val list = all[kind].orEmpty()
            if (list.isEmpty()) return@forEach
            Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                list.forEach { o ->
                    FilterChip(o.on, { a.choose(kind, title, o) }, { Text(o.label, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.labelLarge) }, shape = RoundedCornerShape(16.dp))
                }
            }
        }
        if (all.keys.none { it != "speed" }) Text("Bu sitenin oynatıcısı altyazı, ses dili ve kaliteyi dışarıya açmıyor. Onları TV'de oynatıcının kendi menüsünden seçebilirsin.",
            Modifier.padding(top = 8.dp), color = c.onSurfaceVariant)
        SubtitleLook(a)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Picks(now: String, list: List<Pair<String, String>>, pick: (String) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        list.forEach { (id, label) ->
            FilterChip(id == now, { pick(id) }, { Text(label, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.labelLarge) }, shape = RoundedCornerShape(16.dp))
        }
    }

/** Her değişiklik TV'de anında uygulanır; konuşma yoksa kısa bir örnek yazı çıkar. */
@Composable
private fun SubtitleLook(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    val s = a.subs
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Text("Altyazı görünümü", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)
        Picks(s.mode, listOf("own" to "Lazer", "site" to "Sitenin kendisi", "off" to "Gizle")) { a.changeSubs(s.copy(mode = it)) }
        Text(when (s.mode) {
            "own" -> "Tam ekranda altyazıyı Lazer çizer, aşağıdaki ayarlar geçerli olur."
            "off" -> "Altyazı hiç gösterilmez."
            else -> "Altyazı sitenin kendi görünümüyle kalır."
        }, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        if (s.mode == "own") {
            Stepper("Boyut", "%${s.size}", { a.changeSubs(s.copy(size = (s.size - 10).coerceAtLeast(50))) }, { a.changeSubs(s.copy(size = (s.size + 10).coerceAtMost(250))) })
            Stepper("Yükseklik", "%${s.bottom}", { a.changeSubs(s.copy(bottom = (s.bottom - 3).coerceAtLeast(0))) }, { a.changeSubs(s.copy(bottom = (s.bottom + 3).coerceAtMost(80))) })
            Text("Renk", style = MaterialTheme.typography.bodyLarge)
            Picks(s.color, listOf("white" to "Beyaz", "yellow" to "Sarı", "gray" to "Gri", "green" to "Yeşil")) { a.changeSubs(s.copy(color = it)) }
            Text("Arka plan", style = MaterialTheme.typography.bodyLarge)
            Picks(s.back, listOf("none" to "Yok", "half" to "Yarı saydam", "full" to "Siyah")) { a.changeSubs(s.copy(back = it)) }
        }
    }
}

/** Kartın içindeki ses sırası; oynatma düğmeleriyle aynı boyda. */
@Composable
private fun VolumeRow(a: PhoneActivity) {
    val step = (a.volumeMax / 50).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        IconButton({ a.changeVolume((a.volume - step).coerceAtLeast(0)) }) { Sym(R.drawable.ic_volume_down, "Sesi azalt") }
        FilledTonalButton({ a.command("mute") }, contentPadding = PaddingValues(horizontal = 16.dp)) {
            Sym(R.drawable.ic_volume_off, null, Modifier.size(20.dp))
            Text(if (a.tvMuted) "Sesi aç" else "Kapat  ${a.volume}", Modifier.padding(start = 8.dp))
        }
        IconButton({ a.changeVolume((a.volume + step).coerceAtMost(a.volumeMax)) }) { Sym(R.drawable.ic_volume_up, "Sesi artır") }
    }
}

/** Oynatıcı kartı; hep açık durur, üç nokta videonun ayarlarını açar. */
@Composable
private fun PlayerCard(a: PhoneActivity, m: Media, options: () -> Unit) {
    val c = MaterialTheme.colorScheme
    var sound by remember { mutableStateOf(false) }
    val silent = a.tvMuted || a.volume == 0
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(28.dp), c.secondaryContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.title, Modifier.weight(1f).padding(horizontal = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                IconButton(options) { Sym(R.drawable.ic_more_vert, "Altyazı, ses, kalite ve hız") }
            }
            Seek(a, m)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                FilledIconToggleButton(sound, { sound = it }, colors = IconButtonDefaults.filledIconToggleButtonColors(containerColor = Color.Transparent, contentColor = c.onSecondaryContainer)) {
                    Sym(if (silent) R.drawable.ic_volume_off else R.drawable.ic_volume_up, if (sound) "Ses düğmelerini kapat" else "Ses düğmelerini aç")
                }
                IconButton({ a.mediaCmd("skip", -10.0) }) { Sym(R.drawable.ic_replay_10, "10 saniye geri") }
                FilledIconButton({ a.mediaCmd("toggle") }, Modifier.size(56.dp)) { Sym(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, if (m.playing) "Duraklat" else "Oynat") }
                IconButton({ a.mediaCmd("skip", 10.0) }) { Sym(R.drawable.ic_forward_10, "10 saniye ileri") }
                IconButton({ a.mediaCmd("full") }) { Sym(R.drawable.ic_fullscreen, "TV'de tam ekran") }
            }
            AnimatedVisibility(sound) { VolumeRow(a) }
        }
    }
}

/** Bitişik düğme grubunun bir parçası: dış köşeler yuvarlak, iç köşeler dar. */
@Composable
private fun RowScope.Key(icon: Int, label: String, first: Boolean = false, last: Boolean = false, on: Boolean = false, enabled: Boolean = true, f: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val l = if (first) 24.dp else 8.dp
    val r = if (last) 24.dp else 8.dp
    val ink = (if (on) c.onTertiary else c.onSurface).copy(alpha = if (enabled) 1f else .38f)
    Column(
        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(l, r, r, l)).background(if (on) c.tertiary else c.surfaceContainerHighest)
            .clickable(enabled = enabled, role = Role.Button, onClick = f),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Sym(icon, null, Modifier.size(22.dp), ink)
        Text(label, Modifier.padding(top = 3.dp), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = ink)
    }
}

@Composable
private fun TalkButton(a: PhoneActivity, label: String, redo: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val on = a.voice.active
    val ink = if (on) c.onTertiary else c.onPrimary
    Row(
        modifier.clip(RoundedCornerShape(if (on) 24.dp else 36.dp)).background(if (on) c.tertiary else c.primary)
            .semantics { role = Role.Button; contentDescription = "$label, basılı tut" }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    a.talk(redo)
                    try { tryAwaitRelease() } finally { a.voice.release() }
                })
            },
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Sym(R.drawable.ic_mic, null, tint = ink)
        Text(if (on) "Dinliyorum" else label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleSmall, color = ink)
    }
}

/** Dokun: tık. Kaydır: sayfa kaydırma. Basılı tut: sürükle. İki parmak: sağ tık. */
@Composable
private fun Pad(a: PhoneActivity, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var active by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val fling = remember { arrayOfNulls<Job>(1) }
    Box(modifier.clip(RoundedCornerShape(36.dp)).background(if (active) c.primaryContainer else c.surfaceContainerHigh).pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        val step = 34.dp.toPx() // bir tekerlek adımı
        awaitEachGesture {
            val first = awaitFirstDown()
            val start = System.nanoTime()
            fling[0]?.cancel()
            val speed = VelocityTracker()
            var vertical = true
            var total = Offset.Zero
            var mode = 0 // 0 bekliyor, 1 kaydırma, 2 basılı
            var two = false
            a.laser.hold(); active = a.cursorOn
            try {
                while (true) {
                    val wait = 320 - (System.nanoTime() - start) / 1_000_000
                    val e = when {
                        mode == 0 && !two && wait > 0 -> withTimeoutOrNull(wait) { awaitPointerEvent() }
                        mode == 0 && !two -> null
                        mode == 2 -> withTimeoutOrNull(16) { awaitPointerEvent() }
                        else -> awaitPointerEvent()
                    }
                    if (mode == 2 && a.laser.movedWhileHeld()) a.laser.release()
                    if (e == null) {
                        if (mode == 0 && !a.cursorOn) { mode = 3; continue }
                        if (mode == 0) { mode = 2; a.button(1, true); haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                        continue
                    }
                    if (e.changes.count { it.pressed } > 1) two = true
                    val ch = e.changes.firstOrNull { it.id == first.id }
                    if (ch != null && mode != 2) {
                        val d = ch.position - ch.previousPosition
                        total += d
                        if ((mode == 0 || mode == 3) && total.getDistance() > slop) { mode = 1; vertical = abs(total.y) >= abs(total.x) }
                        speed.addPosition(ch.uptimeMillis, ch.position)
                        // Baskın yöne kilitlenir; aşağı kaydırırken sayfa yana kaymaz.
                        if (mode == 1 && d != Offset.Zero) { if (vertical) a.scroll(0f, d.y / step) else a.scroll(-d.x / step, 0f) }
                    }
                    e.changes.forEach { it.consume() }
                    if (e.changes.none { it.pressed }) break
                }
                if (mode == 1 && vertical) {
                    var v = speed.calculateVelocity().y.coerceIn(-9000f, 9000f)
                    if (abs(v) > 400) fling[0] = scope.launch {
                        while (abs(v) > 60) { a.scroll(0f, v * .016f / step); v *= .95f; delay(16) }
                    }
                }
                if (mode == 0 && a.cursorOn) {
                    val b = if (two) 2 else 1
                    a.button(b, true); a.button(b, false)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            } finally {
                if (mode == 2) a.button(1, false)
                a.laser.release(); active = false
            }
        }
    }, Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Sym(if (a.cursorOn) R.drawable.ic_near_me else R.drawable.ic_near_me_disabled, null, Modifier.size(48.dp), if (a.cursorOn) c.primary else c.outline)
            Text(if (a.cursorOn) "Telefonu TV'ye doğrult" else if (a.cursorBy.isEmpty()) "İmleç durduruldu" else "İmleç şu an ${a.cursorBy} telefonunda", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text(if (a.cursorOn) "Dokun: tıkla\nTek parmakla kaydır: sayfa kayar\nBasılı tut: sürükle" else "Kaydırma hâlâ çalışır.\nBaşlatmak için alttaki topuza dokun.", Modifier.padding(top = 8.dp),
                textAlign = TextAlign.Center, lineHeight = 24.sp, color = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun Typing(a: PhoneActivity, close: () -> Unit) {
    val f = a.field
    val focus = remember { FocusRequester() }
    LaunchedEffect(f) { focus.requestFocus() }
    OutlinedTextField(
        a.draft, a::edit,
        Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, shape = RoundedCornerShape(20.dp),
        label = { Text(if (f?.omni == true) "Ara veya adres yaz" else if (f?.password == true) "Şifre" else "TV'ye yaz") },
        visualTransformation = if (f?.password == true) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = f?.password != true && f?.omni != true,
            keyboardType = if (f?.password == true) KeyboardType.Password else KeyboardType.Text),
        keyboardActions = KeyboardActions(onGo = { a.key("enter"); close() }),
        trailingIcon = { IconButton(close) { Sym(R.drawable.ic_close, "Klavyeyi kapat") } },
    )
}
