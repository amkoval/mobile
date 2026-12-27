package ai.hub.phone.sessions

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

fun offer(computer: String = "srv", endpoint: String = "relay.example:443", tls: Boolean = true): String {
    val json = """{"v":2,"serverId":"$computer","daemonPublicKeyB64":"key","relay":{"endpoint":"$endpoint","useTls":$tls}}"""
    return "https://app.paseo.sh/#offer=" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
}

class MemoryVault(var secret: String? = null, var broken: Boolean = false) : Vault {
    override fun read(): String? = if (broken) throw IOException("key lost") else secret
    override fun write(secret: String?) {
        this.secret = secret
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SessionsTest {
    /** A core whose side of the talk the test plays. */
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
        fun die(why: CoreHost.End = CoreHost.End.DIED) = listener.ended(why)
        fun names() = got.map { it.text("do") }
        fun last(name: String) = got.last { it.text("do") == name }
        fun ok(command: JsonObject) = say("""{"type":"result","id":"${command.text("id")}","ok":true}""")
        fun ready() {
            say("""{"type":"ready","contract":1,"paseo":"0"}""")
        }
    }

    private class FakeHost : CoreHost {
        val cores = ArrayList<FakeCore>()
        override var direct = true
        override fun start(address: String, listener: CoreHost.Listener) = FakeCore(address, listener).also { cores += it }
    }

    private val folder: File = Files.createTempDirectory("sessions").toFile()
    private val saved = FileSaved(File(folder, "saved"))
    private val vault = MemoryVault()
    private val host = FakeHost()
    private val core get() = host.cores.last()

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private fun TestScope.sessions(idleTime: Duration = 5.minutes) =
        Sessions(host, vault, saved, CoroutineScope(backgroundScope.coroutineContext), idleTime = idleTime).also { runCurrent() }

    /** With a computer, a screen in front and a core that has started. */
    private suspend fun TestScope.running(): Sessions = sessions().also {
        assertEquals(Configured.DONE, it.configure(offer(), "secret"))
        it.enter()
        begin()
        assertEquals(Phase.Running, it.phase.value)
    }

    private fun TestScope.begin() {
        runCurrent()
        core.ready()
        runCurrent()
        core.ok(core.last("start"))
        runCurrent()
    }

    @Test
    fun doesNothingWithoutAComputer() = runTest {
        val sessions = sessions()
        sessions.enter()
        sessions.draft("a", "text")
        sessions.reconnect()
        assertEquals(Reply.Refused(ProblemCode.NOT_CONNECTED, "The session core does not run."), sessions.send("a", "text"))
        advanceTimeBy(1.minutes)
        assertEquals(Phase.NotConfigured, sessions.phase.value)
        assertTrue(host.cores.isEmpty() && saved.all().isEmpty())
    }

    @Test
    fun startsWithWhatWasSavedAndConnects() = runTest {
        val sessions = running()
        assertEquals("wss://relay.example:443", core.address)
        assertEquals(listOf("start", "connect"), core.names())
        assertEquals("secret", core.last("connect").text("password"))
        core.say("""{"type":"save","key":"draft:a/b","value":"grüezi"}""")
        core.say("""{"type":"save","key":"gone","value":"x"}""")
        core.say("""{"type":"save","key":"gone","value":null}""")
        core.say("""{"type":"news","from":"a newer core"}""")
        core.say("""{"type":"connection","status":{"state":"online","host":{"name":"pc","version":null},"extra":1}}""")
        runCurrent()
        assertEquals(ConnectionStatus.State.ONLINE, sessions.connection.value.state)

        val next = sessions()
        next.enter()
        begin()
        assertEquals("""{"draft:a/b":"grüezi"}""", core.last("start")["saved"].toString())
        assertEquals(Phase.Running, next.phase.value)
    }

    @Test
    fun refusesLinksThatAreNoneOrNotEncrypted() = runTest {
        val sessions = sessions()
        assertEquals(Configured.BAD_LINK, sessions.configure("https://app.paseo.sh/", null))
        assertEquals(Configured.BAD_LINK, sessions.configure(offer(endpoint = "relay.example:443; script-src *"), null))
        assertEquals(Configured.INSECURE, sessions.configure(offer(tls = false), null))
        assertEquals(Configured.DONE, sessions.configure(offer(endpoint = "127.0.0.1:9", tls = false), null))
    }

    @Test
    fun takesADirectAddress() = runTest {
        val sessions = sessions()
        assertEquals(Configured.INSECURE, sessions.configure("ws://pc.example:6767", null))
        for (wrong in listOf("ws://127.0.0.1:6767/other", "ws://127.0.0.1:6767/ws?a=1", "ws://user@127.0.0.1:6767", "wss://", "http://127.0.0.1:6767")) {
            assertEquals(Configured.BAD_LINK, sessions.configure(wrong, null), wrong)
        }
        for (right in listOf("wss://pc.example", "ws://localhost:6767", "ws://[::1]:6767/")) {
            assertEquals(Configured.DONE, sessions.configure(right, null), right)
        }
        assertEquals(Configured.DONE, sessions.configure(" ws://127.0.0.1:6767 ", null))
        sessions.enter()
        begin()
        val connect = core.last("connect")
        assertEquals("ws://127.0.0.1:6767", core.address)
        assertEquals("ws://127.0.0.1:6767/ws", connect.text("url"))
        assertFalse("offer" in connect || "password" in connect)

        saved.write("draft:a", "text")
        sessions.configure("ws://127.0.0.1:6767/ws", "secret")
        assertEquals("text", saved.all()["draft:a"])
        host.direct = false
        assertEquals(Configured.BAD_LINK, sessions.configure("ws://127.0.0.1:6767", null))
    }

    @Test
    fun keepsWhatBelongsToTheSameComputerOnly() = runTest {
        val sessions = running()
        val client = core.last("connect").text("clientId")
        core.say("""{"type":"save","key":"draft:a","value":"text"}""")
        runCurrent()
        val first = core
        sessions.configure(offer(), "changed")
        begin()
        assertTrue(first.ended)
        assertEquals("changed", core.last("connect").text("password"))
        assertEquals(client, core.last("connect").text("clientId"))
        assertEquals("text", saved.all()["draft:a"])

        sessions.configure(offer("other"), null)
        begin()
        assertEquals("{}", core.last("start")["saved"].toString())
        assertTrue(client != core.last("connect").text("clientId"))

        sessions.forget()
        assertEquals(Phase.NotConfigured, sessions.phase.value)
        assertTrue(saved.all().isEmpty() && vault.secret == null && core.ended)
    }

    @Test
    fun givesAMessageAgainWhenTheCoreEndsBeforeItsAnswer() = runTest {
        val sessions = running()
        sessions.draft("a", "old")
        val reply = async { sessions.send("a", "hello") }
        runCurrent()
        val first = core.last("send")
        assertNull(first["again"])
        core.die()
        runCurrent()
        begin()
        val second = core.last("send")
        assertEquals("true", second["again"].toString())
        assertEquals(first.text("message"), second.text("message"))
        assertFalse("draft" in core.names(), "the draft that became the message must not come back")
        assertFalse(reply.isCompleted)
        core.ok(second)
        assertEquals(Reply.Done(first.text("message")), reply.await())
        assertTrue(saved.all().keys.none { "send" in it })
    }

    @Test
    fun keepsMessagesAndDraftsOverTheEndOfTheApp() = runTest {
        val sessions = running()
        val reply = async { sessions.send("a", "hello") }
        runCurrent()
        core.die()
        runCurrent()
        sessions.draft("b", "typed meanwhile")
        runCurrent()
        assertFalse(reply.isCompleted)

        val next = sessions()
        next.enter()
        begin()
        assertEquals("hello true", core.last("send").let { "${it.text("text")} ${it["again"]}" })
        assertEquals("typed meanwhile", core.last("draft").text("text"))
        assertFalse(core.last("start")["saved"].toString().contains("host:"))
        core.ok(core.last("send"))
        core.ok(core.last("draft"))
        runCurrent()
        assertEquals(setOf("host:computer"), saved.all().keys)
        reply.cancel()
    }

    @Test
    fun aRefusedMessageStaysInTheEntryField() = runTest {
        val sessions = running()
        sessions.open("a")
        core.say("""{"type":"draft","session":"a","text":""}""")
        sessions.draft("a", "hello")
        val reply = async { sessions.send("a", "hello") }
        runCurrent()
        core.say("""{"type":"result","id":"${core.last("send").text("id")}","ok":false,"problem":"bad_command","message":"no"}""")
        assertEquals(Reply.Refused(ProblemCode.BAD_COMMAND, "no"), reply.await())
        runCurrent()
        assertEquals("hello", core.last("draft").text("text"))
        assertEquals(Entry("hello", 1), sessions.conversation.value!!.entry)
    }

    @Test
    fun theEntryFieldChangesOnlyOnOpenAndSend() = runTest {
        val sessions = running()
        sessions.open("a")
        runCurrent()
        assertEquals(Entry("", 0), sessions.conversation.value!!.entry)
        core.say("""{"type":"draft","session":"a","text":"from before"}""")
        runCurrent()
        assertEquals(Entry("from before", 1), sessions.conversation.value!!.entry)
        sessions.draft("a", "more")
        runCurrent()
        core.die()
        runCurrent()
        begin()
        core.say("""{"type":"draft","session":"a","text":"from before"}""")
        runCurrent()
        assertEquals(Entry("more", 1), sessions.conversation.value!!.entry)

        val sent = async { sessions.send("a", "more") }
        runCurrent()
        core.ok(core.last("send"))
        sent.await()
        assertEquals(Entry("", 2), sessions.conversation.value!!.entry)

        val other = async { sessions.send("a", "again") }
        runCurrent()
        sessions.draft("a", "the next one")
        runCurrent()
        core.ok(core.last("send"))
        other.await()
        assertEquals(Entry("the next one", 2), sessions.conversation.value!!.entry)
    }

    @Test
    fun putsTheConversationTogether() = runTest {
        val sessions = running()
        fun item(seq: Int, text: String) = """{"seq":$seq,"at":"2026-01-01T00:00:00Z","turn":null,"kind":"agent","text":"$text","blocks":[{"type":"text","spans":[{"text":"$text"}]},{"type":"rule"}]}"""
        fun talk(reset: Boolean, items: String, removed: String = "") =
            core.say("""{"type":"conversation","session":"a","state":{"sync":"live","older":true},"reset":$reset,"items":[$items],"removed":[$removed]}""")
        sessions.open("a")
        talk(true, item(5, "five") + "," + item(7, "seven"))
        talk(false, item(2, "two") + "," + item(7, "seven!"), "5")
        core.say("""{"type":"conversation","session":"b","state":{"sync":"live","older":false},"reset":true,"items":[],"removed":[]}""")
        runCurrent()
        val shown = sessions.conversation.value!!
        assertEquals(listOf("two", "seven!"), shown.items.map { it.text })
        assertEquals(listOf(Block.Text(listOf(Span("two"))), Block.Rule), shown.items[0].blocks)
        assertEquals(ConversationState(ConversationState.Sync.LIVE, older = true), shown.state)

        core.die()
        runCurrent()
        assertEquals(ConversationState.Sync.BEHIND, sessions.conversation.value!!.state.sync)
        assertEquals(2, sessions.conversation.value!!.items.size)
        begin()
        assertEquals(listOf("start", "connect", "open"), core.names())
        talk(true, item(9, "nine"))
        runCurrent()
        assertEquals(listOf("nine"), sessions.conversation.value!!.items.map { it.text })
    }

    @Test
    fun endsSomeTimeAfterTheLastScreenLeft() = runTest {
        val sessions = running()
        sessions.enter()
        sessions.leave()
        advanceTimeBy(10.minutes)
        assertFalse(core.ended)
        sessions.leave()
        advanceTimeBy(4.minutes)
        assertEquals("background", core.names().last())
        sessions.enter()
        advanceTimeBy(10.minutes)
        assertEquals("wake", core.names().last())
        assertFalse(core.ended)
        sessions.leave()
        advanceTimeBy(6.minutes)
        assertTrue(core.ended)
        assertEquals(Phase.Stopped, sessions.phase.value)
        sessions.enter()
        begin()
        assertEquals(2, host.cores.size)
    }

    @Test
    fun aMessageStartsTheCoreWithoutAScreen() = runTest {
        val sessions = sessions()
        sessions.configure(offer(), null)
        val reply = async { sessions.send("a", "from the notification") }
        begin()
        core.ok(core.last("send"))
        assertIs<Reply.Done<String>>(reply.await())
        assertEquals("background", core.names().last())
        advanceTimeBy(6.minutes)
        assertTrue(core.ended)
    }

    @Test
    fun startsAgainAFewTimesAndThenSaysSo() = runTest {
        val sessions = running()
        val asked = async { sessions.older() }
        runCurrent()
        repeat(5) {
            core.die()
            runCurrent()
            advanceTimeBy(31.seconds)
        }
        assertEquals(Reply.Interrupted, asked.await())
        assertEquals(5, host.cores.size)
        assertEquals(Phase.Failed(Phase.Why.CRASHED), sessions.phase.value)
        sessions.reconnect()
        begin()
        assertEquals(Phase.Running, sessions.phase.value)
    }

    @Test
    fun aDeathInTheBackgroundWaitsForTheNextScreen() = runTest {
        val sessions = running()
        sessions.leave()
        runCurrent()
        core.die()
        advanceTimeBy(10.minutes)
        assertEquals(1, host.cores.size)
        assertEquals(Phase.Stopped, sessions.phase.value)
    }

    @Test
    fun keepsRunningWithoutAScreenWhenAsked() = runTest {
        val sessions = sessions(Duration.INFINITE)
        sessions.configure(offer(), null)
        begin()
        assertEquals("background", core.names().last())
        sessions.enter()
        sessions.leave()
        advanceTimeBy(600.minutes)
        assertFalse(core.ended)
        core.die()
        runCurrent()
        begin()
        assertEquals(2, host.cores.size)
        assertEquals(Phase.Running, sessions.phase.value)
    }

    @Test
    fun savesWhatTheCoreDidNotAnswerWhenTheAppQuits() = runTest {
        val sessions = running()
        sessions.draft("a", "answered")
        runCurrent()
        core.ok(core.last("draft"))
        sessions.draft("b", "just typed")
        assertTrue(sessions.end())
        assertTrue(core.ended)
        assertEquals(Phase.Stopped, sessions.phase.value)
        assertEquals(mapOf("host:computer" to "srv", "host:draft:b" to "just typed"), saved.all())

        val next = sessions()
        next.enter()
        begin()
        assertEquals("just typed", core.last("draft").text("text"))
    }

    @Test
    fun endingWithoutAComputerChangesNothing() = runTest {
        val sessions = sessions()
        assertTrue(sessions.end())
        assertEquals(Phase.NotConfigured, sessions.phase.value)
    }

    /** Only Windows refuses here, so elsewhere this passes in any case. */
    @Test
    fun waitsForAFileThatAnotherProgramHasOpen() {
        fun held(work: () -> Unit) {
            val open = File(folder, "saved").listFiles()!!.single().inputStream()
            val other = thread { Thread.sleep(50); open.close() }
            work()
            other.join()
        }
        saved.write("a", "old")
        held { saved.write("a", "new") }
        assertEquals("new", saved.all()["a"])
        held { saved.write("a", null) }
        assertTrue(saved.all().isEmpty())
        saved.write("a", "again")
        held { saved.clear() }
        assertTrue(saved.all().isEmpty())
    }

    @Test
    fun aCoreThatNeverStartsCountsAsEnded() = runTest {
        val sessions = sessions()
        sessions.configure(offer(), null)
        sessions.enter()
        runCurrent()
        val silent = core
        advanceTimeBy(31.seconds)
        assertTrue(silent.ended)
        assertEquals(2, host.cores.size)
        silent.ready()
        runCurrent()
        assertTrue(core.got.isEmpty(), "an ended core is not heard")
    }

    @Test
    fun anotherContractIsAnErrorAtOnce() = runTest {
        val sessions = sessions()
        sessions.configure(offer(), null)
        sessions.enter()
        val reply = async { sessions.send("a", "hello") }
        runCurrent()
        core.say("""{"type":"ready","contract":2,"paseo":"0","more":[]}""")
        advanceTimeBy(5.minutes)
        assertEquals(Phase.Failed(Phase.Why.WRONG_CONTRACT), sessions.phase.value)
        assertEquals(1, host.cores.size)
        assertIs<Reply.Refused>(reply.await())
        assertEquals("hello", saved.all()["host:draft:a"])
    }

    @Test
    fun saysWhenSavedTextsCannotBeReadOnceTheCoreIsThere() = runTest {
        val sessions = sessions()
        sessions.configure(offer(), null)
        sessions.enter()
        runCurrent()
        // Like a file that cannot be read.
        File(folder, "saved/broken.txt").mkdirs()
        core.ready()
        runCurrent()
        assertEquals(Phase.Failed(Phase.Why.STORAGE), sessions.phase.value)
        assertTrue(core.ended && core.got.isEmpty())
    }

    @Test
    fun saysWhenTheDeviceCannotRunItOrLostTheKey() = runTest {
        val sessions = sessions()
        sessions.configure(offer(), null)
        sessions.enter()
        runCurrent()
        core.die(CoreHost.End.UNSUPPORTED)
        advanceTimeBy(5.minutes)
        assertEquals(Phase.Failed(Phase.Why.UNSUPPORTED), sessions.phase.value)
        assertEquals(1, host.cores.size)

        vault.broken = true
        val next = sessions()
        next.enter()
        runCurrent()
        assertEquals(Phase.Failed(Phase.Why.CREDENTIAL_LOST), next.phase.value)
        assertEquals(Configured.DONE, next.configure(offer(), null))
        runCurrent()
        assertEquals(Phase.Starting, next.phase.value)
    }

    @Test
    fun neverPrintsTheLinkOrThePassword() = runTest {
        running()
        val access = Wire.decodeFromString(Access.serializer(), vault.secret!!)
        assertEquals("secret", access.password)
        assertFalse(access.toString().contains("secret"))
        assertFalse(Command.Connect("1", access.link, null, access.password, "c").toString().contains("secret"))
    }
}

private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
