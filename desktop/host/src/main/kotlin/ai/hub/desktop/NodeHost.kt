package ai.hub.desktop

import ai.hub.phone.sessions.CoreHost
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** Runs the session core, [program], in [node] beside the app. */
class NodeHost(private val node: File, private val program: File) : CoreHost {
    // `address` is a rule for a web page; the program is our own code and reaches what `connect` names.
    override fun start(address: String, listener: CoreHost.Listener): CoreHost.Core {
        val process = try {
            if (!program.isFile) throw IOException("The session core is missing.")
            startNode(node, program)
        } catch (_: IOException) {
            listener.ended(CoreHost.End.UNSUPPORTED)
            return Nothing
        }
        return Running(process, listener)
    }

    private object Nothing : CoreHost.Core {
        override fun post(text: String) {}
        override fun end() {}
    }

    private class Running(private val process: Process, private val listener: CoreHost.Listener) : CoreHost.Core {
        /** Written on a thread of its own: a program that hangs and stops reading must not hold up the app. */
        private val out = LinkedBlockingQueue<String>()

        @Volatile
        private var over = false

        init {
            val writer = thread(isDaemon = true, name = "core-in") {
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
            thread(isDaemon = true, name = "core-out") {
                try {
                    process.inputStream.bufferedReader().forEachLine { if (!over) listener.said(it) }
                } catch (_: IOException) {
                    // The same as its end.
                }
                process.destroyForcibly()
                writer.interrupt()
                if (!over) listener.ended(CoreHost.End.DIED)
            }
        }

        override fun post(text: String) {
            out.add(text)
        }

        override fun end() {
            over = true
            process.destroyForcibly()
        }
    }
}

/**
 * Starts a Node program that talks over its standard input and output and ends with this app: by the end of its input,
 * and through [Together] also when it hangs. It gets no secret this way, only through its input.
 */
fun startNode(node: File, program: File): Process {
    // What it writes to the error output can hold a piece of a message, so nobody gets it.
    val builder = ProcessBuilder(node.path, program.path).directory(program.parentFile).redirectError(ProcessBuilder.Redirect.DISCARD)
    // Settings such as NODE_OPTIONS are for other programs.
    builder.environment().keys.retainAll { it.uppercase() in KEPT }
    return Together.start(builder)
}

private val KEPT = setOf("SYSTEMROOT", "TEMP", "TMP")
