package dev.tvicin.lazer.net

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

const val SERVICE = "_lazertv._tcp"

/** Cihaz adı tek başına, TV'nin kendi kumanda servisiyle çakışıyor. */
const val NAME_PREFIX = "Lazer "

/** İmleç konumunu taşıyan şifreli UDP paketi: seq(8) | AES-GCM(x, y). Anahtar her oturumda yenidir. */
class Motion(key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var sent = 0L
    private var seen = 0L

    private fun iv(seq: Long) = GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(seq).array())

    fun seal(x: Float, y: Float): ByteArray {
        val seq = ++sent
        cipher.init(Cipher.ENCRYPT_MODE, key, iv(seq))
        val body = cipher.doFinal(ByteBuffer.allocate(8).putFloat(x).putFloat(y).array())
        return ByteBuffer.allocate(8 + body.size).putLong(seq).put(body).array()
    }

    /** Sahte, bozuk veya geç kalmış paketlerde null döner. */
    fun open(data: ByteArray, len: Int): Pair<Float, Float>? {
        if (len != 32) return null
        val seq = ByteBuffer.wrap(data).getLong()
        if (seq <= seen) return null
        val out = try {
            cipher.init(Cipher.DECRYPT_MODE, key, iv(seq))
            ByteBuffer.wrap(cipher.doFinal(data, 8, len - 8))
        } catch (_: java.security.GeneralSecurityException) { return null }
        val x = out.getFloat(); val y = out.getFloat()
        if (!x.isFinite() || !y.isFinite()) return null
        seen = seq
        return x to y
    }
}
