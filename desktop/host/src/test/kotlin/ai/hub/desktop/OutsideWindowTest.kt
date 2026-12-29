package ai.hub.desktop

import ai.hub.phone.link.AppLink
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

/** Node programs stand in for the one with the window. */
@EnabledOnOs(OS.WINDOWS)
class OutsideWindowTest {
    private val folder = Files.createTempDirectory("ai-hub").toFile()
    private val node = checkNotNull(installedNode()) { "no Node" }.path
    private val link = Link()
    private var asked = 0

    private class Link : AppLink {
        val said = ConcurrentLinkedQueue<String>()

        @Volatile
        var ear: ((String) -> Unit)? = null

        override fun say(text: String) {
            said += text
            if ("attach" in text) ear?.invoke("""{"type":"shell","title":"Подорож"}""")
        }

        override fun listen(ear: (String) -> Unit): AutoCloseable {
            this.ear = ear
            return AutoCloseable { this.ear = null }
        }
    }

    @AfterTest
    fun clean() {
        assertNull(link.ear)
        assertTrue(folder.deleteRecursively(), "something still uses $folder")
    }

    private fun window(script: String, patience: Duration = 20.seconds) =
        OutsideWindow(listOf(node, File(folder, "window.cjs").apply { writeText(script) }.path), link, patience) { asked++ }

    private fun check(work: suspend () -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(40.seconds) { work() } }

    @Test
    fun passesTheLinesAndKeepsTheRequestForTheConnections() = check {
        val end = window("""
            console.log('{"do":"attach","id":"1"}');
            require("node:readline").createInterface({ input: process.stdin }).on("line", (line) => {
                console.log("connections");
                console.log(JSON.stringify({ do: "heard", line }) + " connections");
                process.exitCode = 0;
                process.stdin.destroy();
            });
        """).run()
        assertEquals(OutsideWindow.End.CLOSED, end)
        assertEquals(1, asked)
        assertEquals(2, link.said.size)
        assertTrue("Подорож" in link.said.last(), link.said.last())
    }

    @Test
    fun saysWhenItDidNotOpen() = check {
        // Blocked by Windows, ended at once, broken later, and hanging before its first word.
        assertEquals(OutsideWindow.End.FAILED, OutsideWindow(listOf(File(folder, "missing.exe").path), link) {}.run())
        assertEquals(OutsideWindow.End.FAILED, window("process.exit(0)").run())
        assertEquals(OutsideWindow.End.FAILED, window("console.log('attach'); setTimeout(() => process.exit(3), 200)").run())
        assertEquals(OutsideWindow.End.FAILED, window("setInterval(() => {}, 1000)", patience = 2.seconds).run())
        // The one that hangs is ended by force.
        delay(3.seconds)
        assertTrue(ProcessHandle.current().children().noneMatch { it.info().command().orElse("").endsWith("node.exe") })
    }

    @Test
    fun closesTheWindowWhenAnotherOneOpens() = check {
        val marked = File(folder, "closed")
        val window = window("""
            console.log("attach");
            process.stdin.resume().on("end", () => { require("node:fs").writeFileSync("${marked.path.replace('\\', '/')}", "by itself"); });
        """)
        val running = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch { window.run() }
        while (link.said.isEmpty()) delay(20)
        running.cancelAndJoin()
        while (marked.length() == 0L) delay(20)
        delay(500)
    }
}
