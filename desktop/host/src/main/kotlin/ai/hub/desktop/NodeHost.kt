package ai.hub.desktop

import ai.hub.phone.sessions.CoreHost
import java.io.File
import java.io.IOException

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

    private class Running(process: Process, private val listener: CoreHost.Listener) : CoreHost.Core {
        private val lines = Lines(process, "core")

        init {
            lines.read(listener::said) { listener.ended(CoreHost.End.DIED) }
        }

        override fun post(text: String) = lines.post(text)
        override fun end() = lines.end()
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
