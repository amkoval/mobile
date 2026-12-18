package ai.hub.phone

import android.content.Context
import ai.hub.phone.core.WakeWords
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Hey Hub, stop / pause / play / next / previous" with sherpa-onnx keyword spotting (English gigaspeech
 * zipformer, about 5 MB). The keywords are in assets/kws/keywords.txt, written in the model's word pieces;
 * [accept] returns the name after `@`, such as HEY_HUB_STOP, which [WakeWords] maps to a media command.
 */
class WakeWordEngine(context: Context, threshold: Float) {
    private val spotter = KeywordSpotter(
        context.assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "kws/encoder.int8.onnx",
                    decoder = "kws/decoder.onnx",
                    joiner = "kws/joiner.int8.onnx",
                ),
                tokens = "kws/tokens.txt",
                modelType = "zipformer2",
                numThreads = 1,
            ),
            keywordsFile = "kws/keywords.txt",
            keywordsThreshold = threshold,
        ),
    )
    private val stream: OnlineStream = spotter.createStream()

    /** Feeds 16 kHz samples in [-1, 1]; returns the keyword when it was heard in them. */
    fun accept(samples: FloatArray): String? {
        stream.acceptWaveform(samples, SAMPLE_RATE)
        var heard: String? = null
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val keyword = spotter.getResult(stream).keyword
            if (keyword.isNotBlank()) {
                heard = keyword
                spotter.reset(stream)
            }
        }
        return heard
    }

    fun release() {
        stream.release()
        spotter.release()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val PHRASE = WakeWords.PHRASES
    }
}

/** The test log: what the listening did, newest last, kept in the app's private storage. */
object WakeLog {
    private const val MAX_LINES = 400
    private val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    fun add(context: Context, line: String) {
        val prefs = context.getSharedPreferences("wake-log", Context.MODE_PRIVATE)
        val lines = (prefs.getString("lines", "") ?: "").lines().filter { it.isNotBlank() } + "${time.format(Date())} $line"
        prefs.edit().putString("lines", lines.takeLast(MAX_LINES).joinToString("\n")).apply()
    }

    fun read(context: Context): String =
        context.getSharedPreferences("wake-log", Context.MODE_PRIVATE).getString("lines", "") ?: ""

    fun clear(context: Context) {
        context.getSharedPreferences("wake-log", Context.MODE_PRIVATE).edit().clear().apply()
    }
}
