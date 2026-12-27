package ai.hub.phone.sessions

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The real core as a program, against the fake daemon of session-core: needs Node and `pnpm run bundle`. */
class RealCoreTest {
    private val program = NodeHost.program("session-core.cjs")

    @Test
    fun talksToAComputerAndOutlivesTheEndOfTheCore() = talks("offer")

    @Test
    fun talksToItDirectly() = talks("url")

    private fun talks(way: String) {
        NodeHost.need(program)
        val folder = Files.createTempDirectory("sessions").toFile()
        val worker = Executors.newSingleThreadExecutor()
        val host = NodeHost(program)
        val daemon = NodeHost.node("test/daemon.ts", direct = way == "url")
        try {
            val told = Json.parseToJsonElement(daemon.inputStream.bufferedReader().readLine()).jsonObject
            fun control(body: String) = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:${told["controls"]}")).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString(),
            ).body()
            control("""{"do":"agent","args":["a",{"title":"First"}]}""")
            control("""{"do":"say","args":["a",{"type":"assistant_message","text":"hello **you**"}]}""")

            val sessions = Sessions(host, MemoryVault(), FileSaved(folder), CoroutineScope(worker.asCoroutineDispatcher()))
            runBlocking {
                withTimeout(40.seconds) {
                    assertEquals(Configured.DONE, sessions.configure(told.getValue(way).jsonPrimitive.content, null))
                    sessions.enter()
                    assertEquals("First", sessions.list.first { it?.current == true }!!.view.rows.single().title)
                    sessions.open("a")
                    val shown = sessions.conversation.first { it?.state?.sync == ConversationState.Sync.LIVE && it.items.isNotEmpty() }!!
                    assertEquals(listOf(Span("hello "), Span("you", listOf(Span.Style.BOLD))), assertIs<Block.Text>(shown.items.single().blocks!!.single()).spans)
                    sessions.draft("a", "unfinished")
                    assertIs<Reply.Done<String>>(sessions.send("b", "to nobody"))

                    host.processes.single().destroyForcibly()
                    assertIs<Reply.Done<String>>(sessions.send("a", "grüezi"))
                    sessions.outbox.first { messages -> messages.none { it.session == "a" } }
                    sessions.conversation.first { it?.state?.sync == ConversationState.Sync.LIVE }
                    assertEquals(2, host.processes.size)
                }
            }
            val delivered = Json.parseToJsonElement(control("""{"get":"delivered"}""")).jsonArray
            assertEquals(1, delivered.count { it.jsonObject.getValue("text").jsonPrimitive.content == "grüezi" })
        } finally {
            host.processes.forEach { it.destroyForcibly() }
            daemon.destroyForcibly()
            worker.shutdownNow()
            folder.deleteRecursively()
        }
    }
}
