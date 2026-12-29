package ai.hub.desktop

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Talks with a program of this app in lines of text, over its standard input and output. */
internal class Lines(private val process: Process, private val name: String) {
    /** Written on a thread of its own: a program that hangs and stops reading must not hold up the app. */
    private val out = LinkedBlockingQueue<String>()

    @Volatile
    private var over = false

    private val writer = thread(isDaemon = true, name = "$name-in") {
        try {
            process.outputStream.bufferedWriter().use {
                while (true) {
                    it.write(out.take())
                    it.write("\n")
                    it.flush()
                }
            }
        } catch (_: IOException) {
            // The program is gone; the other thread tells of it.
        } catch (_: InterruptedException) {
        }
    }

    /** From now on [said] gets each line, on a background thread, and [ended] comes once, unless [end] or [close] was first. */
    fun read(said: (String) -> Unit, ended: () -> Unit) {
        thread(isDaemon = true, name = "$name-out") {
            try {
                process.inputStream.bufferedReader().forEachLine { if (!over) said(it) }
            } catch (_: IOException) {
                // The same as its end.
            }
            // One that ends by itself gets the time to say how.
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
            writer.interrupt()
            if (!over) ended()
        }
    }

    fun post(text: String) {
        out.add(text)
    }

    fun end() {
        over = true
        process.destroyForcibly()
    }

    /** Ends its input, so that it can end by itself, and does not wait for it long. */
    fun close() {
        over = true
        writer.interrupt()
        thread(isDaemon = true, name = "$name-end") { if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly() }
    }
}
