package ai.hub.desktop

import ai.hub.phone.app.AskProblem
import ai.hub.phone.app.Microphone
import ai.hub.phone.app.Unanswered
import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Of this PC, in bytes. Needs the module jdk.management. */
fun freeMemory(): Long = (ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean).freeMemorySize

/**
 * The microphone that Windows uses for recordings. When Windows does not let apps use it, it either cannot be opened or
 * gives only zeros, which the app core notices. [free] gives the free memory of this PC in bytes, [clock] a time in
 * nanoseconds, [find] the line, not opened yet.
 */
class LineMicrophone(
    private val free: () -> Long = ::freeMemory,
    private val clock: () -> Long = System::nanoTime,
    private val find: () -> TargetDataLine = { AudioSystem.getTargetDataLine(FORMAT) },
) : Microphone {
    /** When the last recording ended. */
    @Volatile private var ended: Long? = null

    /** Looks at this PC, also when Paseo, and with it the speech model, is on another computer. */
    override suspend fun check() {
        val loaded = ended?.let { clock() - it < LOADED } ?: false
        if (free() < if (loaded) NEEDED_LOADED else NEEDED) throw Unanswered(AskProblem.LOW_MEMORY)
    }

    override suspend fun open(heard: (ByteArray) -> Unit, ended: () -> Unit): Microphone.Recording = withContext(Dispatchers.IO) {
        val line = try {
            find()
        } catch (_: Exception) {
            throw Unanswered(AskProblem.FAILED)
        }
        try {
            line.open(FORMAT, SECOND)
            line.start()
        } catch (_: Exception) {
            line.close()
            throw Unanswered(AskProblem.FAILED)
        }
        Reader(line, heard, { this@LineMicrophone.ended = clock() }, ended)
    }

    private class Reader(private val line: TargetDataLine, private val heard: (ByteArray) -> Unit, private val over: () -> Unit, private val ended: () -> Unit) : Microphone.Recording {
        @Volatile private var closing = false
        private val reader = thread(isDaemon = true, name = "microphone", block = ::read)

        private fun read() {
            try {
                val buffer = ByteArray(SECOND)
                var silent = 0
                while (silent < GONE) {
                    // Before the look, so that all that was said until the end is in it.
                    val last = closing
                    // Never more than there is: a read would wait for a device that was unplugged.
                    val size = line.read(buffer, 0, minOf(line.available(), SECOND) / 2 * 2)
                    if (size > 0) heard(buffer.copyOf(size))
                    if (last) break
                    silent = if (size > 0) 0 else silent + 1
                    Thread.sleep(PAUSE)
                }
            } catch (_: Exception) {
                // It is gone, which is said below.
            } finally {
                runCatching { line.close() }
                over()
                if (!closing) ended()
            }
        }

        override suspend fun close() {
            closing = true
            withContext(Dispatchers.IO) { reader.join() }
        }
    }

    private companion object {
        /** What the contract of the app core asks for. */
        val FORMAT = AudioFormat(16_000f, 16, 1, true, false)
        const val SECOND = 32_000

        /** Paseo's speech model takes up to 1.4 GB. */
        const val NEEDED = 2L shl 30

        /** While the model is still loaded from the dictation before. */
        const val NEEDED_LOADED = 1L shl 30

        /** Four minutes: Paseo keeps the model for five. */
        const val LOADED = 4 * 60 * 1_000_000_000L
        const val PAUSE = 100L

        /** So often without a sound, not even a silent one, that the device must be gone. */
        const val GONE = 30
    }
}
