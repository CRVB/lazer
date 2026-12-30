package dev.tvicin.lazer.phone

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Bas-konuş: düğme basılıyken dinler. Tanıyıcı sessizlikte kendiliğinden durursa, düğme bırakılana dek yeniden başlatılır. */
class Voice(private val ctx: Context, private val onText: (String) -> Unit) : RecognitionListener {
    private var rec: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private var held = false
    private var session = false

    /** Düğme basılı veya son sözler hâlâ çözülüyor. */
    var active by mutableStateOf(false); private set
    var partial by mutableStateOf(""); private set
    var error by mutableStateOf<String?>(null)

    fun press() {
        error = null
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) { error = "Bu telefonda konuşma tanıma servisi yok"; return }
        held = true; active = true
        if (session) return // önceki cümle bitince done() yeniden başlatır
        if (rec == null) rec = SpeechRecognizer.createSpeechRecognizer(ctx).also { it.setRecognitionListener(this) }
        listen()
    }

    fun release() {
        if (!held) return
        held = false
        if (session) rec?.stopListening() else active = false
    }

    fun cancel() {
        held = false; session = false; active = false; partial = ""
        main.removeCallbacksAndMessages(null)
        rec?.destroy(); rec = null
    }

    private fun listen() {
        session = true; partial = ""
        rec?.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
    }

    private fun done() {
        session = false; partial = ""
        if (held) main.postDelayed({ if (held && !session) listen() }, 80) else active = false
    }

    private fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()

    override fun onPartialResults(b: Bundle?) { best(b).let { if (it.isNotEmpty()) partial = it } }
    override fun onResults(b: Bundle?) {
        if (!session) return
        best(b).let { if (it.isNotEmpty()) onText(it) }
        done()
    }
    override fun onError(e: Int) {
        if (!session) return
        Log.i("Lazer", "voice error $e")
        when (e) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> if (!held) error = "Anlaşılmadı. Basılı tutarken konuş."
            else -> {
                held = false
                error = when (e) {
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Ses tanıma için internet gerekiyor"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon izni gerekiyor"
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Türkçe ses tanıma bu telefonda kurulu değil"
                    else -> "Ses tanıma hatası ($e)"
                }
            }
        }
        done()
    }
    override fun onReadyForSpeech(b: Bundle?) { if (!held) rec?.stopListening() }
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(v: Float) {}
    override fun onBufferReceived(b: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(t: Int, b: Bundle?) {}
}
