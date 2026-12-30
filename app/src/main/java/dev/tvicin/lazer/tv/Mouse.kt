package dev.tvicin.lazer.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Build
import android.os.Parcel
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import android.view.inspector.WindowInspector
import kotlin.math.abs

/**
 * Uygulamanın kendi pencerelerine gerçek fare olayları (hover, buton, tekerlek) gönderir ve imleci çizer.
 * WebView'ın açtığı iletişim kutuları da ayrı pencere olduğundan hepsi taranır.
 */
class Mouse(private val act: Activity, private val page: () -> View?, private val icon: () -> PointerIcon?) : Choreographer.FrameCallback {
    private val w get() = act.resources.displayMetrics.widthPixels
    private val h get() = act.resources.displayMetrics.heightPixels
    private var x = 0f; private var y = 0f
    private var tx = 0f; private var ty = 0f
    private var buttons = 0
    private var downTime = 0L
    private var grabbed: View? = null
    private var hovered: View? = null
    private var ticking = false
    /** Ekran kapandı; imleç yüzeyi silindi, bir daha çizilemez. */
    private var dead = false
    private var lastMove = 0L
    var visible = false; private set
    private val cursor = CursorLayer(act.resources.displayMetrics.density)
    private val hand = PointerIcon.getSystemIcon(act, PointerIcon.TYPE_HAND)
    private val beam = PointerIcon.getSystemIcon(act, PointerIcon.TYPE_TEXT)

    fun moveTo(nx: Float, ny: Float) {
        val px = nx.coerceIn(0f, 1f) * (w - 1); val py = ny.coerceIn(0f, 1f) * (h - 1)
        if (abs(px - tx) + abs(py - ty) > 1.5f) lastMove = SystemClock.uptimeMillis()
        else if (visible) return // titreme: sayfaya boşuna olay gönderme
        tx = px; ty = py
        if (!visible) { x = tx; y = ty; visible = true }
        tick()
    }

    fun hide() { visible = false; paint() }

    private fun tick() { if (!ticking && !dead) { ticking = true; Choreographer.getInstance().postFrameCallback(this) } }

    override fun doFrame(t: Long) {
        ticking = false
        val dx = tx - x; val dy = ty - y
        if (abs(dx) + abs(dy) > .3f) {
            // Wi-Fi paketlerinin düzensiz gelişini yumuşatır.
            x += dx * .65f; y += dy * .65f
            if (buttons != 0) grabbed?.dispatchTouchEvent(event(grabbed!!, MotionEvent.ACTION_MOVE)) else hover()
            tick()
        }
        paint()
    }

    private fun hover() {
        val r = target() ?: return
        if (hovered !== r) hovered?.takeIf { it.isAttachedToWindow }?.let { it.dispatchGenericMotionEvent(event(it, MotionEvent.ACTION_HOVER_EXIT)) }
        hovered = r
        r.dispatchGenericMotionEvent(event(r, MotionEvent.ACTION_HOVER_MOVE))
    }

    fun press(button: Int) {
        if (buttons != 0) return
        x = tx; y = ty
        hover()
        val r = target() ?: return
        grabbed = r; buttons = button; downTime = SystemClock.uptimeMillis()
        r.dispatchTouchEvent(event(r, MotionEvent.ACTION_DOWN))
        r.dispatchGenericMotionEvent(withButton(r, MotionEvent.ACTION_BUTTON_PRESS, button))
        paint()
    }

    fun release() {
        val b = buttons
        if (b == 0) return
        val r = grabbed
        buttons = 0; grabbed = null
        if (r != null && r.isAttachedToWindow) {
            r.dispatchGenericMotionEvent(withButton(r, MotionEvent.ACTION_BUTTON_RELEASE, b))
            r.dispatchTouchEvent(event(r, MotionEvent.ACTION_UP))
        }
        paint()
    }

    fun scroll(dx: Float, dy: Float) {
        val r = target() ?: return
        r.dispatchGenericMotionEvent(event(r, MotionEvent.ACTION_SCROLL, dx, dy))
    }

    val px get() = x
    val py get() = y

    private fun windows() = WindowInspector.getGlobalWindowViews().filter { it.isAttachedToWindow && it.isShown }

    private fun target(): View? {
        val loc = IntArray(2)
        fun under(v: View): Boolean { v.getLocationOnScreen(loc); return x >= loc[0] && y >= loc[1] && x < loc[0] + v.width && y < loc[1] + v.height }
        val root = windows().lastOrNull(::under) ?: return null
        // Sayfanın üstündeyken olaylar Compose'dan geçmeden doğrudan WebView'a gider.
        return page()?.takeIf { it.isAttachedToWindow && it.rootView === root && under(it) } ?: root
    }

    private fun event(v: View, action: Int, hs: Float = 0f, vs: Float = 0f): MotionEvent {
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        val now = SystemClock.uptimeMillis()
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val c = MotionEvent.PointerCoords().apply {
            x = this@Mouse.x - loc[0]; y = this@Mouse.y - loc[1]
            pressure = if (buttons != 0) 1f else 0f; size = 1f
            setAxisValue(MotionEvent.AXIS_HSCROLL, hs); setAxisValue(MotionEvent.AXIS_VSCROLL, vs)
        }
        return MotionEvent.obtain(if (buttons != 0) downTime else now, now, action, 1, arrayOf(p), arrayOf(c),
            0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    }

    /**
     * Chromium tıkları getActionButton() ile okur, ama setActionButton() gizli API.
     * Parcel'da actionButton, action alanının hemen ardındadır; yeri iki olayı karşılaştırarak bulunur.
     */
    private fun withButton(v: View, action: Int, button: Int): MotionEvent {
        val e = event(v, action)
        val pos = actionOffset(v)
        if (pos < 0) return e
        val p = Parcel.obtain()
        try {
            e.writeToParcel(p, 0)
            p.setDataPosition(pos + 4); p.writeInt(button)
            p.setDataPosition(0)
            val out = MotionEvent.CREATOR.createFromParcel(p)
            return if (out.actionButton == button && out.action == action) out else e
        } finally { p.recycle() }
    }

    private var offset = -2
    private fun actionOffset(v: View): Int {
        if (offset != -2) return offset
        val a = Parcel.obtain(); val b = Parcel.obtain()
        try {
            event(v, MotionEvent.ACTION_BUTTON_PRESS).writeToParcel(a, 0)
            event(v, MotionEvent.ACTION_BUTTON_RELEASE).writeToParcel(b, 0)
            offset = (0 until a.dataSize() - 4 step 4).firstOrNull {
                a.setDataPosition(it); b.setDataPosition(it)
                a.readInt() == MotionEvent.ACTION_BUTTON_PRESS && b.readInt() == MotionEvent.ACTION_BUTTON_RELEASE
            } ?: -1
        } finally { a.recycle(); b.recycle() }
        android.util.Log.i("Lazer", "actionButton offset=$offset")
        return offset
    }

    private fun paint() = if (dead) Unit else cursor.show(
        if (visible) target()?.rootView else null, x, y, when (icon()) { hand -> 1; beam -> 2; else -> 0 }, buttons != 0)

    fun dispose() {
        dead = true
        Choreographer.getInstance().removeFrameCallback(this)
        cursor.release()
    }
}

/**
 * İmleç kendi küçük yüzeyinde durur; hareket yalnızca yüzeyin yerini değiştirir.
 * Pencerenin içine çizilseydi her harekette bütün sayfa yeniden çizilirdi.
 */
private class CursorLayer(private val d: Float) {
    private val r = (24 * d).toInt()
    private val sc = SurfaceControl.Builder().setName("lazer-cursor").setBufferSize(2 * r, 2 * r).setFormat(PixelFormat.TRANSLUCENT).build()
    private val surface = Surface(sc)
    private var host: View? = null
    private var shape = -1
    private var down = false
    private val loc = IntArray(2)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.6f * d; strokeJoin = Paint.Join.ROUND
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55A8C7FA }
    private val arrow = Path().apply {
        moveTo(0f, 0f); lineTo(0f, 19f); lineTo(4.6f, 14.8f); lineTo(7.6f, 21.6f)
        lineTo(10.6f, 20.3f); lineTo(7.7f, 13.6f); lineTo(13.8f, 13.4f); close()
        transform(android.graphics.Matrix().apply { setScale(d * 1.1f, d * 1.1f) })
    }

    fun show(root: View?, x: Float, y: Float, s: Int, pressed: Boolean) {
        val t = SurfaceControl.Transaction()
        if (root == null) { host = null; t.setVisibility(sc, false).apply(); return }
        if (root !== host) {
            val re = root.rootSurfaceControl?.buildReparentTransaction(sc) ?: return
            t.merge(re); t.setLayer(sc, Int.MAX_VALUE - 1); host = root
        }
        if (s != shape || pressed != down) { shape = s; down = pressed; draw() }
        root.getLocationOnScreen(loc)
        val px = x.toInt() - loc[0] - r; val py = y.toInt() - loc[1] - r
        if (Build.VERSION.SDK_INT >= 33) t.setPosition(sc, px.toFloat(), py.toFloat())
        else t.setGeometry(sc, Rect(0, 0, 2 * r, 2 * r), Rect(px, py, px + 2 * r, py + 2 * r), Surface.ROTATION_0)
        t.setVisibility(sc, true).apply()
    }

    private fun draw() {
        val c = surface.lockCanvas(null)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        c.translate(r.toFloat(), r.toFloat())
        if (shape == 1 || down) c.drawCircle(0f, 0f, if (down) 11 * d else 15 * d, halo)
        if (shape == 2) {
            c.drawRoundRect(-2f * d, -11 * d, 2f * d, 11 * d, 2 * d, 2 * d, line)
            c.drawRoundRect(-2f * d, -11 * d, 2f * d, 11 * d, 2 * d, 2 * d, fill)
        } else { c.drawPath(arrow, line); c.drawPath(arrow, fill) }
        surface.unlockCanvasAndPost(c)
    }

    fun release() { surface.release(); sc.release() }
}
