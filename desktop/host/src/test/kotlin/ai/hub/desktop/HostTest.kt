package ai.hub.desktop

import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.ConnectionStatus
import ai.hub.phone.sessions.CoreHost
import ai.hub.phone.sessions.Outgoing
import ai.hub.phone.sessions.Phase
import ai.hub.phone.sessions.Reply
import ai.hub.phone.sessions.Sessions
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

/** Needs Node and `pnpm run bundle` in session-core. */
@EnabledOnOs(OS.WINDOWS)
class HostTest {
    private val folder = Files.createTempDirectory("ai-hub").toFile()
    private val places = Places(File(folder, "app"))
    private val files = File("../../session-core").canonicalFile
    private val core = File(files, "dist/session-core.cjs")
    private val node = checkNotNull(installedNode()) { "no Node" }
    private val started = ArrayList<Process>()
    private val workers = ArrayList<ExecutorService>()

    private fun sessions(host: CoreHost) = sessions(places, host, Executors.newSingleThreadExecutor().also { workers += it })

    @AfterTest
    fun clean() {
        workers.forEach { it.shutdownNow() }
        started.forEach { it.destroyForcibly().waitFor() }
        children().forEach { it.destroyForcibly(); it.onExit().get() }
        workers.forEach { it.awaitTermination(5, TimeUnit.SECONDS) }
        places.release()
        assertTrue(folder.deleteRecursively(), "something still uses $folder")
    }

    /** The fake daemon as a program of its own, driven over its controls. */
    private inner class Computer(password: String? = null) {
        private val told = ProcessBuilder(node.path, "test/daemon.ts").directory(files).redirectError(ProcessBuilder.Redirect.INHERIT)
            .apply { password?.let { environment()["PASSWORD"] = it } }.start().also { started += it }
            .inputStream.bufferedReader().readLine().let { Json.parseToJsonElement(it).jsonObject }
        val link = told.getValue("offer").jsonPrimitive.content

        fun control(body: String): String = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:${told["controls"]}")).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString(),
        ).body()

        fun arrived(text: String) = Json.parseToJsonElement(control("""{"get":"delivered"}""")).jsonArray
            .count { it.jsonObject.getValue("text").jsonPrimitive.content == text }

        init {
            control("""{"do":"agent","args":["a",{"title":"First"}]}""")
            control("""{"do":"agent","args":["b",{"title":"Second"}]}""")
        }
    }

    private fun script(text: String) = File(folder, "core.cjs").apply { writeText(text) }

    /** The programs this test runs as an app, without the fake daemon. */
    private fun children(of: ProcessHandle = ProcessHandle.current()) =
        of.children().toList().filter { child -> started.none { it.pid() == child.pid() } && child.info().command().orElse("").endsWith("node.exe") }

    private fun check(work: suspend () -> Unit) = runBlocking { withTimeout(60.seconds) { work() } }

    private suspend fun Sessions.online() = connection.first { it.state == ConnectionStatus.State.ONLINE }

    @Test
    fun theVaultKeepsASecretForThisUserOnly() {
        val vault = DpapiVault(places.computer)
        assertNull(vault.read())
        vault.write("the link, ключ")
        assertEquals("the link, ключ", vault.read())
        assertFalse(places.computer.readBytes().toString(Charsets.ISO_8859_1).contains("the link"))
        places.computer.writeBytes(places.computer.readBytes().also { it[it.size / 2]++ })
        assertFailsWith<IllegalStateException> { vault.read() }
        vault.write(null)
        assertNull(vault.read())
    }

    @Test
    fun aCrashLosesNoDraftAndNoMessage() {
        val computer = Computer()
        val sessions = sessions(NodeHost(node, core))
        check {
            assertEquals(Configured.DONE, sessions.configure(computer.link, null))
            sessions.enter()
            sessions.online()
            computer.control("""{"do":"stop"}""")
            sessions.connection.first { it.state == ConnectionStatus.State.OFFLINE }
            val message = assertIs<Reply.Done<String>>(sessions.send("a", "while away")).value
            sessions.draft("b", "unfinished")

            val first = children().single()
            first.destroyForcibly()
            sessions.phase.first { it != Phase.Running }
            sessions.phase.first { it == Phase.Running }
            assertEquals(message, sessions.outbox.first { it.singleOrNull()?.state == Outgoing.State.WAITING }.single().id)
            assertTrue(children().single().pid() != first.pid())

            computer.control("""{"do":"start"}""")
            sessions.outbox.first { it.isEmpty() }
            assertEquals(1, computer.arrived("while away"))
            sessions.open("b")
            assertEquals("unfinished", sessions.conversation.first { (it?.entry?.version ?: 0) > 0 }!!.entry.text)
        }
    }

    @Test
    fun theSecretsStayInTheVault() {
        val computer = Computer("s3cret-word")
        val said = StringBuffer()
        val real = NodeHost(node, core)
        val sessions = sessions(object : CoreHost {
            override fun start(address: String, listener: CoreHost.Listener) = real.start(address, object : CoreHost.Listener by listener {
                override fun said(text: String) {
                    said.append(text)
                    listener.said(text)
                }
            })
        })
        check {
            sessions.configure(computer.link, "wrong-word")
            sessions.enter()
            sessions.connection.first { it.state == ConnectionStatus.State.REFUSED }
            sessions.configure(computer.link, "s3cret-word")
            sessions.online()
            sessions.list.first { it?.current == true }
        }
        val line = ProcessBuilder("powershell", "-NoProfile", "-Command", "(Get-CimInstance Win32_Process -Filter 'ProcessId=${children().single().pid()}').CommandLine")
            .start().inputStream.bufferedReader().readText()
        assertTrue("session-core.cjs" in line)
        val kept = folder.walk().filter { it.isFile }.joinToString { it.readBytes().toString(Charsets.ISO_8859_1) }
        for (secret in listOf(computer.link.substringAfter("#offer="), "s3cret-word", "wrong-word")) {
            assertFalse(secret in said, "in an event")
            assertFalse(secret in line, "on the command line")
            assertFalse(secret in kept, "in a file")
        }
    }

    @Test
    fun theCoreGetsNoSettingsOfOtherPrograms() {
        val process = startNode(node, script("console.log(Object.keys(process.env).join())"))
        val names = process.inputStream.bufferedReader().readLine().uppercase().split(",")
        assertEquals(emptyList(), names - listOf("SYSTEMROOT", "TEMP", "TMP"))
    }

    @Test
    fun anotherContractIsRefusedAndEnded() = check {
        val sessions = sessions(NodeHost(node, script("""console.log('{"type":"ready","contract":2,"paseo":"0"}'); setInterval(() => {}, 1000)""")))
        sessions.configure(Computer().link, null)
        sessions.enter()
        assertEquals(Phase.Failed(Phase.Why.WRONG_CONTRACT), sessions.phase.first { it is Phase.Failed })
        children().forEach { it.onExit().get(5, TimeUnit.SECONDS) }
    }

    @Test
    fun aMissingProgramIsSaidAtOnce() = check {
        val sessions = sessions(NodeHost(node, File(folder, "none.cjs")))
        sessions.configure(Computer().link, null)
        sessions.enter()
        assertEquals(Phase.Failed(Phase.Why.UNSUPPORTED), sessions.phase.first { it is Phase.Failed })
    }

    @Test
    fun aHangingCoreHoldsNobodyUp() {
        val running = NodeHost(node, script("for (;;) {}")).start("", object : CoreHost.Listener {
            override fun said(text: String) {}
            override fun ended(why: CoreHost.End) {}
        })
        val process = children().single()
        val before = System.nanoTime()
        repeat(100) { running.post("x".repeat(100_000)) }
        running.end()
        assertTrue(System.nanoTime() - before < 2_000_000_000)
        process.onExit().get(5, TimeUnit.SECONDS)
    }

    private fun app(program: File): Process = ProcessBuilder(
        "${System.getProperty("java.home")}\\bin\\java", "--enable-preview", "--enable-native-access=ALL-UNNAMED",
        "-cp", System.getProperty("java.class.path"), "ai.hub.desktop.HostProgramKt", places.folder.path, program.path,
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start().also { started += it }

    private fun Process.line(text: String) = outputStream.run {
        write("$text\n".toByteArray())
        flush()
    }

    private fun Process.until(word: String) = assertEquals(word, inputStream.bufferedReader(Charsets.UTF_8).let { readers.getOrPut(this) { it } }.readLine())
    private val readers = HashMap<Process, java.io.BufferedReader>()

    @Test
    fun theCoreEndsWithAKilledAppAndNothingIsLost() {
        val computer = Computer()
        val app = app(core)
        app.line(computer.link)
        app.until("listed")
        val program = children(app.toHandle()).single()
        computer.control("""{"do":"stop"}""")
        app.line("go on")
        app.until("up")
        assertFalse(places.take(), "two apps in one folder")
        app.destroyForcibly().waitFor()
        program.onExit().get(5, TimeUnit.SECONDS)

        assertTrue(places.take())
        computer.control("""{"do":"start"}""")
        val sessions = sessions(NodeHost(node, core))
        check {
            sessions.phase.first { it == Phase.Stopped }
            sessions.enter()
            sessions.online()
            sessions.open("b")
            assertEquals("unfinished", sessions.conversation.first { (it?.entry?.version ?: 0) > 0 }!!.entry.text)
            while (computer.arrived("while away") == 0) Thread.sleep(50)
            sessions.outbox.first { it.isEmpty() }
            assertEquals(1, computer.arrived("while away"))
        }
    }

    /** One that neither reads its input nor sees its end. */
    private val deaf get() = script("setInterval(() => {}, 1000)")

    @Test
    fun evenADeafCoreEndsWithAKilledApp() = endsWith { it.destroyForcibly() }

    @Test
    fun evenADeafCoreEndsWithAnAppThatQuits() = endsWith { it.line("quit") }

    private fun endsWith(end: (Process) -> Unit) {
        val app = app(deaf)
        app.line("")
        app.until("up")
        val program = children(app.toHandle()).single()
        assertTrue(program.isAlive)
        end(app)
        assertTrue(app.waitFor(10, TimeUnit.SECONDS))
        program.onExit().get(5, TimeUnit.SECONDS)
    }
}
