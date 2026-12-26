package ai.hub.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import ai.hub.phone.core.Voice
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Android's own speech, both ways. Recognition is the kind that runs on the phone only; where the phone has none,
 * the app speaks and does not listen. Call it from a worker thread, never from the main one.
 */
class AndroidVoice(private val context: Context) : Voice {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val ready = CompletableFuture<Boolean>()
    private val speaking = ConcurrentHashMap<String, CompletableFuture<Boolean>>()
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).build()
    private val speech = TextToSpeech(context) { ready.complete(it == TextToSpeech.SUCCESS) }.apply {
        setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) = finished(id, true)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) = finished(id, false)
            override fun onError(id: String, code: Int) = finished(id, false)
            override fun onStop(id: String, interrupted: Boolean) = finished(id, false)
        })
    }

    /** Why a spoken answer is not possible here, or null when it is. */
    @Volatile
    var deaf: String? = when {
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "The microphone is not allowed."
        Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> "This phone has no speech recognition of its own."
        else -> null
    }
        private set

    private fun finished(id: String, ok: Boolean) {
        speaking.remove(id)?.complete(ok)
    }

    override fun say(text: String): Boolean {
        // Any call, also one in another app, including a voice chat with an assistant.
        if (audio.mode != AudioManager.MODE_NORMAL) return false
        if (!runCatching { ready.get(10, TimeUnit.SECONDS) }.getOrDefault(false)) return false
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        val id = UUID.randomUUID().toString()
        val done = CompletableFuture<Boolean>()
        speaking[id] = done
        speech.setAudioAttributes(attributes)
        speech.language = Locale.US
        WakeLog.add(context, "SAID $text")
        if (speech.speak(text, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) {
            speaking.remove(id)
            return false
        }
        return runCatching { done.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
    }

    override fun hear(timeoutMs: Long): String? {
        if (deaf != null || Build.VERSION.SDK_INT < 31 || audio.mode != AudioManager.MODE_NORMAL) return null
        // Lets the speaker's own last word fade.
        Thread.sleep(300)
        val heard = CompletableFuture<String?>()
        var recognizer: SpeechRecognizer? = null
        main.post {
            runCatching {
                recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).apply {
                    setRecognitionListener(Listener(heard))
                    startListening(request())
                }
            }.onFailure { heard.complete(null) }
        }
        main.postDelayed({ recognizer?.stopListening() }, timeoutMs)
        val text = runCatching { heard.get(timeoutMs + 3_000, TimeUnit.MILLISECONDS) }.getOrNull()
        main.post { recognizer?.destroy(); recognizer = null }
        WakeLog.add(context, if (text == null) "HEARD nothing${deaf?.let { ": $it" } ?: ""}" else "HEARD \"$text\"")
        return text
    }

    /** Lets the music go on. */
    fun rest() {
        audio.abandonAudioFocusRequest(focus)
    }

    fun close() {
        rest()
        speaking.keys.forEach { finished(it, false) }
        speech.shutdown()
    }

    private fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")

    private inner class Listener(private val heard: CompletableFuture<String?>) : RecognitionListener {
        override fun onResults(results: Bundle) {
            val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
            val sure = results.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull() ?: 0f
            // Zero means the phone gives no score. With a poor one, a "yes" must not count.
            heard.complete(if (text != null && sure > 0f && sure < 0.5f) "unclear $text" else text)
        }

        override fun onError(error: Int) {
            if (Build.VERSION.SDK_INT >= 33 && error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) deaf = "This phone does not recognise English by itself."
            if (Build.VERSION.SDK_INT >= 33 && error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                deaf = "The phone's English speech pack is missing. Android has been asked to get it; try again in a few minutes."
                runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context).triggerModelDownload(request()) }
            }
            heard.complete(null)
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
