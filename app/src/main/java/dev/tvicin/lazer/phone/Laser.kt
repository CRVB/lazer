package dev.tvicin.lazer.phone

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.tan

/** Titremeyi yavaş harekette süzer, hızlı harekette gecikme eklemez. */
class OneEuro(private val minCutoff: Float, private val beta: Float) {
    private var x = Float.NaN
    private var dx = 0f
    private fun alpha(cut: Float, dt: Float): Float { val r = 2 * PI.toFloat() * cut * dt; return r / (r + 1) }
    fun reset() { x = Float.NaN; dx = 0f }
    fun filter(v: Float, dt: Float): Float {
        if (x.isNaN()) { x = v; return v }
        dx += alpha(1f, dt) * ((v - x) / dt - dx)
        x += alpha(minCutoff + beta * abs(dx), dt) * (v - x)
        return x
    }
}

/**
 * Telefonun üst kenarından çıkan sanal ışının TV düzleminde değdiği nokta (0..1).
 * Yalnızca yön vektörü kullanıldığı için telefonu elde çevirmek imleci oynatmaz.
 */
class Laser(ctx: Context, private val onPoint: (Float, Float) -> Unit) : SensorEventListener {
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    val available get() = sensor != null

    /** Ekranın bir ucundan diğerine gitmek için gereken açı. */
    var spanDegrees = 34f

    private val m = FloatArray(9)
    private var yaw0 = Float.NaN
    private var pitch0 = 0f
    private var last = 0L
    private val fx = OneEuro(1.3f, 9f)
    private val fy = OneEuro(1.3f, 9f)

    private var rawX = .5f; private var rawY = .5f
    private var offX = 0f; private var offY = 0f
    private var held = false
    private val history = ArrayDeque<Triple<Long, Float, Float>>()
    private var sentX = -1f; private var sentY = -1f; private var sentAt = 0L
    var x = .5f; private set
    var y = .5f; private set

    fun start() { center(); sentX = -1f; sensor?.let { sm.registerListener(this, it, 5000) } }
    fun stop() = sm.unregisterListener(this)
    fun center() { yaw0 = Float.NaN; offX = 0f; offY = 0f; held = false }

    /** Dokunuş telefonu sarsar; imleci dokunuştan hemen önceki yerde sabitler. */
    fun hold() {
        val p = history.firstOrNull()
        if (p != null) { x = p.second; y = p.third }
        held = true
    }

    /** Sabitlemeyi bırakır; imleç sıçramadan bulunduğu yerden devam eder. */
    fun release() {
        if (!held) return
        held = false
        offX = x - rawX; offY = y - rawY
    }

    /** Basılıyken gerçek bir hareket var mı (sürükleme)? */
    fun movedWhileHeld() = held && hypot(rawX + offX - x, (rawY + offY - y) * 9 / 16) > .02f

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val dt = ((e.timestamp - last) / 1e9f).coerceIn(.001f, .1f)
        last = e.timestamp
        SensorManager.getRotationMatrixFromVector(m, e.values)
        val yaw = atan2(m[1], m[4])
        val pitch = asin(m[7].coerceIn(-1f, 1f))
        if (yaw0.isNaN()) { yaw0 = yaw; pitch0 = pitch; fx.reset(); fy.reset(); history.clear() }

        val half = tan(Math.toRadians(spanDegrees / 2.0)).toFloat()
        val lim = 1.2f
        var dYaw = wrap(yaw - yaw0)
        // Ekranın epey dışına çıkınca referansı sürükle: dönünce imleç hemen gelir, sensör kayması da düzelir.
        val maxYaw = kotlin.math.atan(half * lim)
        if (abs(dYaw) > maxYaw) { val c = dYaw.coerceIn(-maxYaw, maxYaw); yaw0 = wrap(yaw0 + dYaw - c); dYaw = c }
        var dPitch = pitch - pitch0
        val maxPitch = kotlin.math.atan(half * 9 / 16 * lim)
        if (abs(dPitch) > maxPitch) { val c = dPitch.coerceIn(-maxPitch, maxPitch); pitch0 += dPitch - c; dPitch = c }

        rawX = fx.filter(.5f + tan(dYaw) / (2 * half), dt)
        rawY = fy.filter(.5f - tan(dPitch) * 16 / 9 / (2 * half), dt)
        if (!held) {
            offX *= .985f; offY *= .985f
            x = (rawX + offX).coerceIn(0f, 1f); y = (rawY + offY).coerceIn(0f, 1f)
            history.addLast(Triple(e.timestamp, x, y))
            while (history.size > 1 && e.timestamp - history.first().first > 70_000_000) history.removeFirst()
        }
        // Telefon dururken gönderme: sensör gürültüsü TV'yi boşuna çalıştırmasın.
        if (hypot(x - sentX, y - sentY) > .0004f && e.timestamp - sentAt > 7_000_000) { sentX = x; sentY = y; sentAt = e.timestamp; onPoint(x, y) }
    }

    private fun wrap(a: Float): Float {
        val p = PI.toFloat()
        return if (a > p) a - 2 * p else if (a < -p) a + 2 * p else a
    }
}
