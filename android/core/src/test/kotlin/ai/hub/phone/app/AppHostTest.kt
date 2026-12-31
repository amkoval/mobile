package ai.hub.phone.app

import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Pairing
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.CoreHost
import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.MemoryVault
import ai.hub.phone.sessions.Phase
import ai.hub.phone.sessions.offer
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalCoroutinesApi::class)
class AppHostTest {
    private class FakeCore(val address: String, private val listener: CoreHost.Listener) : CoreHost.Core {
        val got = ArrayList<JsonObject>()
        var ended = false

        override fun post(text: String) {
            got += Json.parseToJsonElement(text).jsonObject
        }

        override fun end() {
            ended = true
        }

        fun say(text: String) = listener.said(text)
        fun die() = listener.ended(CoreHost.End.DIED)
        fun ok(id: String) = say("""{"type":"result","id":"$id","ok":true}""")

        /** What it got, in short. */
        fun talk() = got.map {
            val message = it["message"] as? JsonObject ?: it
            listOfNotNull(it.text("do"), message.text("id").takeIf { _ -> message !== it }, "again".takeIf { _ -> "again" in it }).joinToString(" ")
        }
    }

    private class FakeHost : CoreHost {
        val cores = ArrayList<FakeCore>()
        override fun start(address: String, listener: CoreHost.Listener) = FakeCore(address, listener).also { cores += it }
    }

    private class FakeServices(override val hub: HubReading) : Services {
        val done = ArrayList<Any>()
        override suspend fun open(link: String) {
            done += link
        }

        override suspend fun review(about: About) {
            done += about
        }

        override suspend fun permission(permission: Permission) = throw IllegalStateException("private text")
        override var microphone: FakeMicrophone? = null
    }

    /** Its last piece comes while it closes. */
    private class FakeMicrophone(private val opens: CompletableDeferred<Unit> = CompletableDeferred(Unit)) : Microphone {
        var heard: (ByteArray) -> Unit = {}
        var ended: () -> Unit = {}
        var open = 0
        var low = false

        override suspend fun check() {
            if (low) throw Unanswered(AskProblem.LOW_MEMORY)
        }

        override suspend fun open(heard: (ByteArray) -> Unit, ended: () -> Unit): Microphone.Recording {
            opens.await()
            this.heard = heard
            this.ended = ended
            open++
            var closed = false
            return Microphone.Recording {
                if (closed) return@Recording
                closed = true
                heard(byteArrayOf(9))
                open--
            }
        }
    }

    /** What the sessions were told of the microphone. */
    private fun sounds() = core.got.filter { it.text("do") == "tell" }.map { it.getValue("command").jsonObject }.map { it.text("audio") ?: it.text("do") }

    private val folder: File = Files.createTempDirectory("app").toFile()
    private val saved = FileSaved(folder)
    private val vault = MemoryVault()
    private val cores = FakeHost()
    private val services = FakeServices(HubReading(Dispatchers.Unconfined) { null })
    private val choices = listOf(InterfaceChoice.Choice("one", "One"), InterfaceChoice.Choice("two", "Two"))
    private val heard = ArrayList<String>()
    private val core get() = cores.cores.last()

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private fun TestScope.app() =
        AppHost(cores, vault, saved, services, InterfaceSetting(saved, choices), Platform.WINDOWS, CoroutineScope(backgroundScope.coroutineContext)).also { runCurrent() }

    /** With a window in front and a core that has started. */
    private fun TestScope.running(): AppHost = app().also {
        it.listen(heard::add)
        it.say("""{"id":"a","do":"attach","contract":1}""")
        it.window(true)
        greet()
    }

    private fun TestScope.greet() {
        runCurrent()
        core.say("""{"type":"ready","contract":1,"sessions":1,"paseo":"0"}""")
        core.ok("host:start")
        runCurrent()
    }

    private fun TestScope.ask(ask: String): JsonObject {
        core.say("""{"type":"ask","id":"ask1","module":"m","ask":$ask}""")
        runCurrent()
        return core.got.last()
    }

    @Test
    fun startsWithoutAComputerAndCarriesTheTalk() = runTest {
        val app = running()
        assertEquals(Phase.Running, app.phase.value)
        assertEquals(AppHost.NOWHERE, core.address)
        assertEquals(listOf("start", "window", "interface a"), core.talk())
        core.say("""{"type":"interface","message":{"type":"result","id":"a","ok":true}}""")
        core.say("""{"type":"save","key":"dashboard/filter","value":"x"}""")
        runCurrent()
        assertEquals(listOf("""{"type":"result","id":"a","ok":true}"""), heard)
        assertEquals("x", saved.all()["dashboard/filter"])
    }

    /** Whatever an interface says, it arrives as the word of an interface. */
    @Test
    fun anInterfaceCannotSpeakAsTheHost() = runTest {
        val app = running()
        for (text in listOf("""{"id":"b","do":"tell","module":"sessions","command":{"do":"answer","allow":true}}""", """{"do":"answer","ask":"ask1","ok":true}""", """x"},"do":"stop""")) {
            app.say(text)
            runCurrent()
            assertEquals(setOf("do", "message"), core.got.last().keys)
            assertEquals("interface", core.got.last().text("do"))
        }
    }

    @Test
    fun givesUnansweredMessagesToTheNextCoreAgain() = runTest {
        val app = running()
        core.say("""{"type":"interface","message":{"type":"result","id":"a","ok":true}}""")
        app.say("""{"id":"b","do":"act","module":"sessions","action":{"do":"send"}}""")
        runCurrent()
        core.die()
        runCurrent()
        app.say("""{"id":"c","do":"back"}""")
        greet()
        assertEquals(listOf("start", "interface host:attach", "window", "interface b again", "interface c"), core.talk())
        heard.clear()
        core.say("""{"type":"interface","message":{"type":"result","id":"host:attach","ok":true}}""")
        core.say("""{"type":"interface","message":{"type":"result","id":"b","ok":true}}""")
        runCurrent()
        assertEquals(listOf<String?>("b"), heard.map { Json.parseToJsonElement(it).jsonObject.text("id") })
    }

    @Test
    fun keepsAnActionThatNoCoreHadYet() = runTest {
        running()
        core.die()
        val app = app()
        app.listen(heard::add)
        app.window(true)
        app.say("""{"id":"b","do":"act","module":"sessions","action":{"do":"send"}}""")
        runCurrent()
        // The app ends here, and starts again.
        val key = saved.all().keys.single { it.startsWith("host:say:") }
        app().window(true)
        greet()
        assertEquals(listOf("start", "window", "interface $key again"), core.talk())
        assertTrue("host:" !in core.got.first().getValue("saved").toString())
        core.say("""{"type":"interface","message":{"type":"result","id":"$key","ok":true}}""")
        runCurrent()
        assertTrue(saved.all().isEmpty() && heard.isEmpty())
    }

    @Test
    fun answersEveryMessageWhenTheCoreCannotRun() = runTest {
        val app = running()
        app.say("""{"id":"b","do":"act","module":"sessions","action":{"do":"stop"}}""")
        runCurrent()
        repeat(5) {
            core.die()
            advanceTimeBy(1.minutes)
        }
        assertEquals(Phase.Failed(Phase.Why.CRASHED), app.phase.value)
        app.say("""{"id":"c","do":"back"}""")
        runCurrent()
        val problems = heard.map { Json.parseToJsonElement(it).jsonObject }.associate { it.text("id") to it.getValue("problem").jsonObject.text("code") }
        assertEquals(mapOf<String?, String?>("a" to "interrupted", "b" to "interrupted", "c" to "failed"), problems)
        app.retry()
        greet()
        assertEquals(listOf("start", "interface host:attach", "window"), core.talk())
    }

    @Test
    fun endsSomeTimeAfterTheWindowLeft() = runTest {
        val app = running()
        app.window(false)
        advanceTimeBy(4.minutes)
        app.window(true)
        advanceTimeBy(10.minutes)
        assertEquals(false, core.ended)
        app.window(false)
        advanceTimeBy(5.minutes)
        runCurrent()
        assertEquals("stop", core.got.last().text("do"))
        // What the core still saves counts, and a window that comes back now gets a new core.
        core.say("""{"type":"save","key":"sessions/draft:a","value":"half"}""")
        app.window(true)
        runCurrent()
        core.ok("host:stop")
        runCurrent()
        assertEquals(listOf(true, false), cores.cores.map { it.ended })
        greet()
        assertEquals("half", core.got.first().getValue("saved").jsonObject.text("sessions/draft:a"))
    }

    @Test
    fun servesOnlyWhatIsInTheContract() = runTest {
        running()
        assertEquals("""{"do":"answer","ask":"ask1","ok":true}""", ask("""{"service":"link","url":"https://example.org"}""").toString())
        assertEquals("refused", ask("""{"service":"link","url":"file:///x"}""").text("problem"))
        assertEquals("""{"do":"answer","ask":"ask1","ok":true}""", ask("""{"service":"review","about":{"where":"item","id":"q1"}}""").toString())
        ask("""{"service":"review","about":{"where":"inbox","id":"q1","requestId":"r1"}}""")
        assertEquals("unavailable", ask("""{"service":"review","about":{"where":"elsewhere","id":"q1"}}""").text("problem"))
        assertEquals<List<Any>>(listOf("https://example.org", About.Item("q1"), About.Inbox("q1", "r1")), services.done)
        assertEquals("""{"do":"answer","ask":"ask1","ok":false,"problem":"failed"}""", ask("""{"service":"permission","permission":"microphone"}""").toString())
        assertEquals("no_hub", ask("""{"service":"objectives"}""").text("problem"))
        for (service in listOf("inbox", "allow", "key", "run")) assertEquals("unavailable", ask("""{"service":"$service"}""").text("problem"), service)
        for (call in listOf("""{"do":"agent_schedules"}""", """{"do":"schedule_act","schedule":"s","body":{"action":"run"}}""", """{"do":"permission_deny","permission":"t","body":{}}""", """{"do":"of_a_newer_core"}""")) {
            assertEquals("unavailable", ask("""{"service":"hub","call":$call}""").text("problem"), call)
        }
        assertEquals("unavailable", ask("""{"service":"source","call":{"do":"list"}}""").text("problem"))
    }

    @Test
    fun givesTheSoundOfTheMicrophoneOnlyWhileItIsOpen() = runTest {
        val app = running()
        assertEquals("unavailable", ask(OPEN).text("problem"))
        assertEquals("unavailable", ask(DICTATION).text("problem"))
        val microphone = FakeMicrophone().also { services.microphone = it }
        microphone.low = true
        assertEquals("low_memory", ask(DICTATION).text("problem"))
        microphone.low = false
        assertEquals("true", ask(DICTATION).text("ok"))
        assertEquals("true", ask(OPEN).text("ok"))
        microphone.heard(byteArrayOf(1, 2))
        runCurrent()
        assertEquals("refused", ask(OPEN).text("problem"))
        ask(CLOSE)
        // The last piece comes before the answer.
        assertEquals(listOf("tell", "answer"), core.got.takeLast(2).map { it.text("do") })
        microphone.heard(byteArrayOf(3))
        runCurrent()
        assertEquals(listOf<String?>("AQI=", "CQ=="), sounds())
        assertEquals(0, microphone.open)
        assertTrue(saved.all().isEmpty())

        ask(OPEN)
        microphone.ended()
        runCurrent()
        assertEquals("silent", sounds().last())

        ask(OPEN)
        app.window(false)
        runCurrent()
        assertEquals(listOf<String?>("silent", "CQ==", "silent"), sounds().takeLast(3))
        // Without a window it stays closed.
        assertEquals("refused", ask(OPEN).text("problem"))
    }

    @Test
    fun closesTheMicrophoneWithTheCoreAndTheWindow() = runTest {
        val app = running()
        val microphone = FakeMicrophone().also { services.microphone = it }
        ask(OPEN)
        core.die()
        runCurrent()
        assertEquals(0, microphone.open)

        greet()
        val opens = CompletableDeferred<Unit>()
        val slow = FakeMicrophone(opens).also { services.microphone = it }
        core.say("""{"type":"ask","id":"ask2","module":"m","ask":$OPEN}""")
        runCurrent()
        app.window(false)
        runCurrent()
        opens.complete(Unit)
        runCurrent()
        assertEquals(0, slow.open)
        assertEquals("refused", core.got.last { it.text("do") == "answer" }.text("problem"))
    }

    @Test
    fun aChosenInterfaceWaitsForTheNextWindow() = runTest {
        running()
        assertEquals("one", ask("""{"service":"interface"}""").getValue("value").jsonObject.text("next"))
        assertEquals("""{"choices":[{"id":"one","title":"One"},{"id":"two","title":"Two"}],"now":"one","next":"two"}""", ask("""{"service":"interface","next":"two"}""").getValue("value").toString())
        assertEquals("refused", ask("""{"service":"interface","next":"three"}""").text("problem"))
        val next = InterfaceSetting(saved, choices)
        assertEquals("two", next.opening())
        next.choose("one")
        assertEquals(InterfaceChoice(choices, now = "two", next = "one"), next.state())
        assertEquals("one", next.opening())
        // A build that has only the other one.
        next.choose("two")
        assertEquals("one", InterfaceSetting(saved, choices.take(1)).opening())
    }

    @Test
    fun connectsToTheComputerAndCleansUpAfterIt() = runTest {
        val app = running()
        saved.write("sessions/draft:a", "old")
        saved.write("dashboard/filter", "x")
        assertEquals(Configured.INSECURE, app.configure("ws://example.org", null))
        assertEquals(Configured.DONE, app.configure(offer(), "secret"))
        assertEquals(setOf("host:computer", "dashboard/filter"), saved.all().keys)
        greet()
        assertEquals("wss://relay.example:443", core.address)
        val connect = core.got.single { it.text("do") == "tell" }
        assertEquals("secret", connect.getValue("command").jsonObject.text("password"))
        core.say("""{"type":"result","id":"host:connect","ok":false,"problem":{"code":"bad_pairing","label":"x"}}""")
        runCurrent()
        assertEquals(Computer.REFUSED, app.computer.value)
        assertTrue(heard.none { "secret" in it } && saved.all().values.none { "secret" in it })

        saved.write("sessions/draft:a", "text")
        app.forget()
        assertEquals(setOf("dashboard/filter"), saved.all().keys)
        assertNull(vault.secret)
    }

    @Test
    fun theHostsOwnWindowDecides() = runTest {
        val app = running()
        val answer = async { app.decide("a", "r", allow = true) }
        runCurrent()
        val told = core.got.last()
        assertEquals("""{"do":"answer","session":"a","request":"r","allow":true}""", told.getValue("command").toString())
        core.say("""{"type":"result","id":"${told.text("id")}","ok":false,"problem":{"code":"refused","label":"It was refused."}}""")
        assertEquals("It was refused.", answer.await())
    }

    @Test
    fun readsTheObjectivesOfTheHub() {
        var status = 200
        val asked = ArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") {
                asked += "${it.requestMethod} ${it.requestURI}"
                it.sendResponseHeaders(status, 2)
                it.responseBody.write("{}".toByteArray())
                it.close()
            }
            start()
        }
        val reading = HubReading { HubClient(Pairing("http://127.0.0.1:${server.address.port}", "k".repeat(24))) }
        try {
            runBlocking {
                assertEquals("{}", reading.objectives())
                assertEquals(listOf("GET /phone/objectives"), asked)
                for ((code, problem) in mapOf(404 to AskProblem.UNAVAILABLE, 401 to AskProblem.REFUSED, 503 to AskProblem.NOT_KNOWN, 502 to AskProblem.UNREACHABLE)) {
                    status = code
                    assertEquals(problem, assertFailsWith<Unanswered> { reading.objectives() }.problem)
                }
                server.stop(0)
                assertFailsWith<IOException> { reading.objectives() }
            }
        } finally {
            server.stop(0)
        }
    }

    private companion object {
        const val OPEN = """{"service":"microphone","open":true}"""
        const val DICTATION = """{"service":"dictation"}"""
        const val CLOSE = """{"service":"microphone","open":false}"""

        fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.content
    }
}
