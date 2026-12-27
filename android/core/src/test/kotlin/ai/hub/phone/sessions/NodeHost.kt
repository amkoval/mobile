package ai.hub.phone.sessions

import java.io.File
import kotlin.concurrent.thread
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/** Runs a [program] of session-core in Node. */
class NodeHost(private val program: File) : CoreHost {
    val processes = ArrayList<Process>()

    override fun start(address: String, listener: CoreHost.Listener): CoreHost.Core {
        val process = node(program.path).also { processes += it }
        thread(isDaemon = true) {
            process.inputStream.bufferedReader().forEachLine(listener::said)
            listener.ended(CoreHost.End.DIED)
        }
        val input = process.outputStream.bufferedWriter()
        return object : CoreHost.Core {
            override fun post(text: String) {
                // A write to a program that has just ended fails; `ended` tells of it.
                val _ = runCatching {
                    input.write(text + "\n")
                    input.flush()
                }
            }

            override fun end() {
                process.destroy()
            }
        }
    }

    companion object {
        private val files = File("../../session-core").canonicalFile

        fun program(name: String) = File(files, "dist/$name")

        fun node(vararg arguments: String, direct: Boolean = false): Process =
            ProcessBuilder("node", *arguments).directory(files).redirectError(ProcessBuilder.Redirect.INHERIT)
                .apply { if (direct) environment()["DIRECT"] = "1" }.start()

        /** Skips the test without Node or the bundle, but not in CI. */
        fun need(program: File) {
            val able = program.exists() && runCatching { node("--version").waitFor() == 0 }.getOrDefault(false)
            if (System.getenv("CI") == null) assumeTrue(able, "no Node or no bundle") else assertTrue(able, "no Node or no bundle")
        }
    }
}
