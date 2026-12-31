package ai.hub.phone.app

import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Pairing
import ai.hub.phone.link.AppLink
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.MemoryVault
import ai.hub.phone.sessions.NodeHost
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * All of it but the screens: the real app core as a program, the hub over HTTP and the fake daemon as the computer.
 * The test is the interface, and has only its link.
 */
class RealAppCoreTest {
    @Test
    fun goesFromAnObjectiveToItsSessionAndBack() {
        val program = NodeHost.program("app-core.cjs")
        NodeHost.need(program)
        val folder = Files.createTempDirectory("app").toFile()
        val worker = Executors.newSingleThreadExecutor()
        val node = NodeHost(program)
        val daemon = NodeHost.node("test/daemon.ts")
        val hub = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/phone/objectives") {
                val answer = OBJECTIVES.toByteArray()
                it.sendResponseHeaders(200, answer.size.toLong())
                it.responseBody.write(answer)
                it.close()
            }
            start()
        }
        val services = object : Services {
            override val hub = HubReading(Dispatchers.IO) { HubClient(Pairing("http://127.0.0.1:${hub.address.port}", "k".repeat(24))) }
            override suspend fun open(link: String) = throw Unanswered(AskProblem.UNAVAILABLE)
            override suspend fun review(about: About) = throw Unanswered(AskProblem.UNAVAILABLE)
            override suspend fun permission(permission: Permission) = false
        }
        try {
            val told = Json.parseToJsonElement(daemon.inputStream.bufferedReader().readLine()).jsonObject
            HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:${told["controls"]}")).POST(HttpRequest.BodyPublishers.ofString("""{"do":"agent","args":["a",{"title":"First"}]}""")).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            val saved = FileSaved(folder)
            val app = AppHost(
                node, MemoryVault(), saved, services, InterfaceSetting(saved, listOf(InterfaceChoice.Choice("test", "Test"))), Platform.WINDOWS,
                CoroutineScope(worker.asCoroutineDispatcher()),
            )
            val screen = Screen(app)
            runBlocking {
                withTimeout(40.seconds) {
                    assertEquals(Configured.DONE, app.configure(told.getValue("offer").jsonPrimitive.content, null))
                    app.window(true)
                    screen.say("""{"id":"1","do":"attach","contract":1}""")
                    val list = screen.part("list") { it["current"] == JsonPrimitive(true) }
                    val path = list.getValue("objectives").jsonArray.single().jsonObject.getValue("path").jsonPrimitive.content
                    screen.say("""{"id":"2","do":"go","path":"$path"}""")
                    val session = screen.part("objective") { true }.getValue("objective").jsonObject.getValue("sessions").jsonArray.single().jsonObject
                    screen.say("""{"id":"3","do":"go","path":${session["path"]}}""")
                    // The row comes with the list of the computer.
                    screen.part("session") { (it["row"] as? JsonObject)?.get("title") == JsonPrimitive("First") }

                    // The next core shows itself at the same place, and knows the way back.
                    node.processes.last().destroyForcibly()
                    screen.next { it["type"] == JsonPrimitive("shell") && it["path"] == JsonPrimitive("sessions/a") }
                    screen.say("""{"id":"4","do":"back"}""")
                    screen.next { it["path"] == JsonPrimitive(path) }

                    // This host has none of the calls for agents and schedules: the core says so and goes on.
                    screen.say("""{"id":"5","do":"go","path":"sessions/schedules"}""")
                    val schedules = screen.part("schedules") { it["loading"] == JsonPrimitive(false) }
                    assertEquals(listOf("unavailable", "unavailable"), schedules.getValue("sources").jsonArray.map { it.jsonObject.getValue("problem").jsonObject.getValue("code").jsonPrimitive.content })
                    screen.say("""{"id":"6","do":"go","path":"$path"}""")
                    screen.next { it["path"] == JsonPrimitive(path) }
                    assertEquals(1, node.processes.count { it.isAlive })
                    assertTrue(app.end())
                }
            }
        } finally {
            node.processes.forEach { it.destroyForcibly() }
            daemon.destroyForcibly()
            hub.stop(0)
            worker.shutdownNow()
            folder.deleteRecursively()
        }
    }

    private class Screen(private val link: AppLink) {
        private val heard = Channel<JsonObject>(Channel.UNLIMITED)

        init {
            link.listen { heard.trySend(Json.parseToJsonElement(it).jsonObject) }
        }

        fun say(text: String) = link.say(text)

        suspend fun next(fits: (JsonObject) -> Boolean): JsonObject {
            while (true) heard.receive().let { if (fits(it)) return it }
        }

        suspend fun part(type: String, fits: (JsonObject) -> Boolean): JsonObject =
            next { event -> (event["part"] as? JsonObject)?.let { it["type"] == JsonPrimitive(type) && fits(it) } == true }.getValue("part").jsonObject
    }

    private companion object {
        const val OBJECTIVES = """{"at":"2027-01-04T09:00:00.000Z","bridge_alive":true,"stale":false,"objectives_known":true,"objectives_from":null,"unlinked":[],"objectives":[{
            "path":"website","title":"Website","state":"active","state_label":"Active","next":null,"acting":{"code":"agent","label":"Agent working"},"items":[],"outside":[],
            "sessions":[{"id":"a","title":"First","state":"running","state_label":"Running","last_activity_at":null,"workspace":"w1","children":0,"children_running":0}],"main":null}]}"""
    }
}
