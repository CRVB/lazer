package dev.tvicin.lazer.phone

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tvicin.lazer.R
import dev.tvicin.lazer.ui.Sym
import kotlinx.coroutines.delay
import kotlin.math.abs

/** TV'nin kendi kumandası yerine geçen ekran; Lazer'in TV'de açık olması gerekmez. */
@Composable
fun Control(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(a.link) {
        if (a.link != Link.On) typing = false
        // TV uyurken veya Wi-Fi değişirken bağlantı kopar; ekran açık oldukça yeniden dene.
        if (a.link == Link.Off && a.remoteKnown()) { delay(2000); a.linkRemote() }
    }
    LaunchedEffect(a.opening) { if (a.opening) { delay(10_000); a.openTimedOut() } }
    if (a.link == Link.Code) { CodeEntry(a.remoteName, a.remoteWrong, true, a::sendRemoteCode); return }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ a.closeControl() }) { Sym(R.drawable.ic_close, "Kumandayı kapat") }
            Text(a.remoteName, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            if (a.link == Link.On) Press(a, KeyEvent.KEYCODE_POWER, "Aç veya kapat", R.drawable.ic_power, Modifier.size(56.dp),
                if (a.tvOn) c.surfaceContainerHighest else c.primary, if (a.tvOn) c.error else c.onPrimary)
        }
        if (a.link != Link.On) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                val waiting = a.link == Link.Connecting || a.remoteKnown()
                if (waiting) CircularProgressIndicator() else Sym(R.drawable.ic_remote, null, Modifier.size(64.dp), c.primary)
                Text(if (waiting) "Kumanda bağlanıyor" else "Kumanda bağlı değil", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.titleLarge)
                a.remoteError?.let { Text(it, Modifier.padding(top = 8.dp), textAlign = TextAlign.Center, color = c.onSurfaceVariant) }
                if (!waiting) Button({ a.linkRemote() }, Modifier.fillMaxWidth().padding(top = 32.dp).height(64.dp)) { Text("Eşleştir", style = MaterialTheme.typography.titleMedium) }
            }
            return@Column
        }
        FilledTonalButton({ a.openLazer() }, Modifier.fillMaxWidth().height(56.dp), enabled = !a.opening) {
            Sym(R.drawable.ic_near_me, null)
            Text(if (a.opening) "Lazer açılıyor" else "Lazer'e geç", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
        }
        a.remoteNote?.let { Text(it, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = c.error) }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { Arrows(a) }
        if (typing) RemoteTyping(a) { typing = false } else {
            Row(Modifier.height(64.dp), Arrangement.spacedBy(8.dp)) {
                Press(a, KeyEvent.KEYCODE_BACK, "Geri", R.drawable.ic_arrow_back, Modifier.weight(1f).fillMaxHeight())
                Press(a, KeyEvent.KEYCODE_HOME, "Ana ekran", R.drawable.ic_home, Modifier.weight(1f).fillMaxHeight())
                FilledTonalIconButton({ typing = true }, Modifier.weight(1f).fillMaxHeight(), shape = CircleShape,
                    colors = if (a.remoteField) IconButtonDefaults.filledTonalIconButtonColors(c.primary, c.onPrimary) else IconButtonDefaults.filledTonalIconButtonColors(c.surfaceContainerHighest, c.onSurface)) { Sym(R.drawable.ic_keyboard, "Klavye") }
            }
            Row(Modifier.height(56.dp), Arrangement.spacedBy(8.dp)) {
                Press(a, KeyEvent.KEYCODE_MEDIA_REWIND, "Geri sar", R.drawable.ic_replay_10, Modifier.weight(1f).fillMaxHeight(), repeat = true)
                Press(a, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Oynat veya duraklat", R.drawable.ic_play_arrow, Modifier.weight(1f).fillMaxHeight())
                Press(a, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, "İleri sar", R.drawable.ic_forward_10, Modifier.weight(1f).fillMaxHeight(), repeat = true)
            }
            Row(Modifier.height(64.dp), Arrangement.spacedBy(8.dp)) {
                Press(a, KeyEvent.KEYCODE_VOLUME_DOWN, "Sesi kıs", R.drawable.ic_volume_down, Modifier.weight(1f).fillMaxHeight(), repeat = true)
                Press(a, KeyEvent.KEYCODE_VOLUME_MUTE, "Sesi kapat veya aç", R.drawable.ic_volume_off, Modifier.weight(1f).fillMaxHeight())
                Press(a, KeyEvent.KEYCODE_VOLUME_UP, "Sesi artır", R.drawable.ic_volume_up, Modifier.weight(1f).fillMaxHeight(), repeat = true)
            }
        }
    }
}

/** Lazer'e bağlanmadan kumandaya geçiş; TV kumanda servisini sunmuyorsa görünmez. */
@Composable
internal fun ControlButton(a: PhoneActivity) {
    if (a.hasRemote()) FilledTonalButton({ a.openControl() }, Modifier.fillMaxWidth().padding(top = 8.dp).height(64.dp)) {
        Sym(R.drawable.ic_remote, null)
        Text("Telefonu kumanda yap", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
    }
}

/** Yön halkası: halkanın neresine basılırsa en yakın yön, ortası Tamam. */
@Composable
private fun Arrows(a: PhoneActivity) {
    val c = MaterialTheme.colorScheme
    var down by remember { mutableIntStateOf(0) }
    Box(Modifier.sizeIn(maxWidth = 340.dp, maxHeight = 340.dp).aspectRatio(1f).fillMaxSize().clip(CircleShape).background(c.surfaceContainerHigh)
        .keys(a, true, { down = it }) { p, w, h ->
            val x = p.x - w / 2; val y = p.y - h / 2
            if (abs(x) > abs(y)) { if (x < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT }
            else if (y < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
        }) {
        @Composable
        fun arrow(key: Int, label: String, turn: Float, at: Alignment) = Box(
            Modifier.align(at).fillMaxSize(.3f).semantics { role = Role.Button; contentDescription = label; onClick { a.remoteKey(key); true } }, Alignment.Center,
        ) { Sym(R.drawable.ic_keyboard_arrow_down, null, Modifier.size(if (down == key) 52.dp else 40.dp).rotate(turn), if (down == key) c.primary else c.onSurface) }
        arrow(KeyEvent.KEYCODE_DPAD_UP, "Yukarı", 180f, Alignment.TopCenter)
        arrow(KeyEvent.KEYCODE_DPAD_DOWN, "Aşağı", 0f, Alignment.BottomCenter)
        arrow(KeyEvent.KEYCODE_DPAD_LEFT, "Sol", 90f, Alignment.CenterStart)
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT, "Sağ", 270f, Alignment.CenterEnd)
        Press(a, KeyEvent.KEYCODE_DPAD_CENTER, "Tamam", null, Modifier.align(Alignment.Center).fillMaxSize(.4f), c.primary, c.onPrimary)
    }
}

@Composable
private fun Press(a: PhoneActivity, key: Int, label: String, icon: Int?, modifier: Modifier, back: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
                  ink: Color = MaterialTheme.colorScheme.onSurface, repeat: Boolean = false) {
    var down by remember { mutableStateOf(false) }
    Box(modifier.clip(if (down) RoundedCornerShape(20.dp) else CircleShape).background(back)
        .semantics { role = Role.Button; contentDescription = label; onClick { a.remoteKey(key); true } }
        .keys(a, repeat, { down = it != 0 }) { _, _, _ -> key }, Alignment.Center) {
        if (icon == null) Text("OK", style = MaterialTheme.typography.headlineSmall, color = ink) else Sym(icon, null, Modifier.size(28.dp), ink)
    }
}

/** [repeat]: basılı tutunca tuş yinelenir. Değilse TV'ye gerçek uzun basış gider. */
@Composable
private fun Modifier.keys(a: PhoneActivity, repeat: Boolean, pressed: (Int) -> Unit, pick: (Offset, Int, Int) -> Int): Modifier {
    val haptic = LocalHapticFeedback.current
    return pointerInput(Unit) {
        awaitEachGesture {
            val d = awaitFirstDown()
            d.consume()
            val k = pick(d.position, size.width, size.height)
            var long = false
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            pressed(k)
            try {
                if (repeat) {
                    var wait = 400L
                    do { a.remoteKey(k); val up = withTimeoutOrNull(wait) { waitForUpOrCancellation(); true }; wait = 110 } while (up == null)
                } else when (withTimeoutOrNull(450) { waitForUpOrCancellation() != null }) {
                    true -> a.remoteKey(k)
                    false -> {}
                    null -> { long = true; a.remoteKey(k, 1); haptic.performHapticFeedback(HapticFeedbackType.LongPress); waitForUpOrCancellation() }
                }
            } finally { if (long) a.remoteKey(k, 2); pressed(0) }
        }
    }
}

@Composable
private fun RemoteTyping(a: PhoneActivity, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        a.remoteDraft, a::remoteEdit, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true, shape = RoundedCornerShape(20.dp),
        label = { Text("TV'de seçili alana yaz") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { a.remoteKey(KeyEvent.KEYCODE_ENTER); close() }),
        trailingIcon = { IconButton(close) { Sym(R.drawable.ic_close, "Klavyeyi kapat") } },
    )
}
