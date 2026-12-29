package ai.hub.desktop

import ai.hub.phone.app.AskProblem
import ai.hub.phone.app.Unanswered
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.TargetDataLine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Without a real microphone. */
class LineMicrophoneTest {
    private class FakeLine {
        /** What is left to read. */
        @Volatile var waiting = byteArrayOf()
        @Volatile var format: AudioFormat? = null
        @Volatile var closed = false
        @Volatile var gone = false
        var refuses = false

        val line = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TargetDataLine::class.java)) { _, method, arguments ->
            when (method.name) {
                "open" -> if (refuses) throw LineUnavailableException() else format = arguments[0] as AudioFormat
                "close" -> closed = true
                "available" -> if (gone) throw IllegalStateException() else return@newProxyInstance waiting.size
                "read" -> {
                    val size = arguments[2] as Int
                    waiting.copyInto(arguments[0] as ByteArray, arguments[1] as Int, 0, size)
                    // Not without need: the test may be adding to it.
                    if (size > 0) waiting = waiting.drop(size).toByteArray()
                    return@newProxyInstance size
                }
                "start" -> {}
                else -> throw UnsupportedOperationException(method.name)
            }
            null
        } as TargetDataLine
    }

    @Test
    fun givesAllThatWasSaidUntilItIsClosed() = runBlocking {
        val fake = FakeLine()
        val heard = CopyOnWriteArrayList<Byte>()
        val first = CountDownLatch(1)
        var ended = false
        fake.waiting = byteArrayOf(1, 2, 3, 4, 5)
        val recording = LineMicrophone { fake.line }.open({ heard += it.toList(); first.countDown() }, { ended = true })
        assertTrue(first.await(5, TimeUnit.SECONDS))
        // Half of a number stays until the rest is there.
        assertContentEquals(listOf<Byte>(1, 2, 3, 4), heard)
        fake.waiting += byteArrayOf(6, 7, 8)
        recording.close()
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6, 7, 8), heard.toList())
        assertTrue(fake.closed)
        recording.close()
        assertEquals(false, ended)
        assertEquals("16000.0 16 1 false", fake.format!!.run { "$sampleRate $sampleSizeInBits $channels $isBigEndian" })
    }

    @Test
    fun saysWhenItIsGoneOrCannotBeUsed() = runBlocking {
        val fake = FakeLine()
        val ended = CountDownLatch(1)
        LineMicrophone { fake.line }.open({}, ended::countDown)
        fake.gone = true
        assertTrue(ended.await(5, TimeUnit.SECONDS))
        assertTrue(fake.closed)

        val refusing = FakeLine().apply { refuses = true }
        assertFailsWith<Unanswered> { LineMicrophone { refusing.line }.open({}, {}) }
        assertTrue(refusing.closed)
        // As without any microphone.
        assertFailsWith<Unanswered> { LineMicrophone { throw IllegalArgumentException() }.open({}, {}) }
        Unit
    }

    @Test
    fun refusesADictationBelowTwoGigabytesOfFreeMemory() = runBlocking {
        val limit = 2L * 1024 * 1024 * 1024
        assertEquals(AskProblem.LOW_MEMORY, assertFailsWith<Unanswered> { LineMicrophone(free = { limit - 1 }).check() }.problem)
    }

    @Test
    fun takesADictationFromTwoGigabytesOfFreeMemory() = runBlocking {
        LineMicrophone(free = { 2L * 1024 * 1024 * 1024 }).check()
    }

    /** One recording has just ended. */
    private class Used(var free: Long) {
        var now = 5L
        val microphone = LineMicrophone(free = { free }, clock = { now }) { FakeLine().line }

        init {
            runBlocking { microphone.open({}, {}).close() }
        }
    }

    @Test
    fun needsOneGigabyteWithinFourMinutesOfTheLastDictation() = runBlocking {
        val used = Used(free = 1L shl 30)
        used.now += TimeUnit.MINUTES.toNanos(4) - 1
        used.microphone.check()
        used.free--
        assertEquals(AskProblem.LOW_MEMORY, assertFailsWith<Unanswered> { used.microphone.check() }.problem)
    }

    @Test
    fun needsTwoGigabytesAgainFourMinutesAfterTheLastDictation() = runBlocking {
        val used = Used(free = (2L shl 30) - 1)
        used.now += TimeUnit.MINUTES.toNanos(4)
        assertEquals(AskProblem.LOW_MEMORY, assertFailsWith<Unanswered> { used.microphone.check() }.problem)
        used.free++
        used.microphone.check()
    }
}
