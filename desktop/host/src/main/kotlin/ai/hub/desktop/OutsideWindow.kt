package ai.hub.desktop

import ai.hub.phone.link.AppLink
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An interface that is a program with a window of its own. It gets the [AppLink] and nothing else, in lines: each
 * `AppEvent` on its standard input, each `AppCommand` on its standard output. The line [CONNECTIONS] is not a command:
 * it asks for the host's window for the connections. All other lines go on unread, as said by an interface, so this
 * program can allow nothing. When its input ends, it has to close its window.
 */
class OutsideWindow(private val command: List<String>, private val link: AppLink, private val patience: Duration = 30.seconds, private val connections: () -> Unit) {
    enum class End {
        /** The user closed the window. */
        CLOSED,

        /** It did not start, said nothing, or ended in another way: Windows can block it. Another interface has to open. */
        FAILED,
    }

    /** Opens the window and waits for its end. Cancelling closes it. */
    suspend fun run(): End {
        val process = try {
            startWindow(command)
        } catch (_: IOException) {
            return End.FAILED
        }
        val lines = Lines(process, "window")
        val spoke = CompletableDeferred<Boolean>()
        val ended = CompletableDeferred<End>()
        // Before the first line is read, which attaches it.
        val listening = link.listen(lines::post)
        try {
            lines.read(said = { line ->
                if (line == CONNECTIONS) return@read connections()
                spoke.complete(true)
                link.say(line)
            }) {
                ended.complete(if (process.exitValue() == 0 && spoke.isCompleted) End.CLOSED else End.FAILED)
                spoke.complete(false)
            }
            if (withTimeoutOrNull(patience) { spoke.await() } == null) return End.FAILED
            return ended.await()
        } finally {
            listening.close()
            lines.close()
        }
    }

    companion object {
        const val CONNECTIONS = "connections"

        /** How to run [program], a .NET program, with the installed .NET. Null when one of the two is missing. */
        fun command(program: File, vararg options: String): List<String>? {
            val dotnet = System.getenv("ProgramFiles")?.let { File(it, "dotnet/dotnet.exe") }?.takeIf { it.isFile }
            return if (dotnet == null || !program.isFile) null else listOf(dotnet.path, program.path, *options)
        }

        private fun startWindow(command: List<String>): Process {
            // What it writes to the error output can hold a piece of a message, so nobody gets it.
            val builder = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
            // A window needs more of them than Node. Settings such as DOTNET_STARTUP_HOOKS are for other programs.
            builder.environment().keys.retainAll { it.uppercase() in KEPT }
            return Together.start(builder)
        }

        private val KEPT = setOf(
            "SYSTEMROOT", "SYSTEMDRIVE", "WINDIR", "PATH", "TEMP", "TMP", "USERPROFILE", "APPDATA", "LOCALAPPDATA",
            "PROGRAMDATA", "PROGRAMFILES", "NUMBER_OF_PROCESSORS", "PROCESSOR_ARCHITECTURE",
        )
    }
}
