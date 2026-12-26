package ai.hub.phone.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class HubClientTest {
    private val key = "phone-key-0123456789abcdef-xyz"
    private val received = mutableListOf<Triple<String, String?, String>>()
    private var status = 200
    private var answer = ""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            received += Triple(ex.requestURI.path, ex.requestHeaders.getFirst("Authorization"), ex.requestBody.readBytes().decodeToString())
            val body = answer.toByteArray()
            ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.write(body)
            ex.close()
        }
        start()
    }
    private val pairing = Pairing("http://127.0.0.1:${server.address.port}/mcp", key)

    @AfterTest fun stop() = server.stop(0)

    @Test fun registersWithTheKey() {
        HubClient(pairing).register("fcm-token", "OnePlus 13R", "0.1.0")
        val (path, auth, body) = received.single()
        assertEquals("/phone/register", path)
        assertEquals("Bearer $key", auth)
        assertEquals("""{"token":"fcm-token","device":"OnePlus 13R","app_version":"0.1.0"}""", body)
    }

    @Test fun postsAResultAndAcceptsALateRefusal() {
        val outcome = Outcome(true, "Calling Anna.", buildJsonObject { put("number", "+380") })
        assertEquals(200, HubClient(pairing).postResult("c1", outcome))
        assertEquals("""{"id":"c1","ok":true,"text":"Calling Anna.","data":{"number":"+380"}}""", received.single().third)
        status = 409
        assertEquals(409, HubClient(pairing).postResult("c1", outcome))
    }

    @Test fun readsTheHubsVersion() {
        answer = """{"ok":true,"version":"0.2.0"}"""
        assertEquals("0.2.0", HubClient(pairing).version())
        answer = """{"ok":true}"""
        assertEquals(null, HubClient(pairing).version())
        assertEquals("/healthz", received.first().first)
    }

    @Test fun aWrongKeyIsAClearError() {
        status = 401
        val error = assertFailsWith<HubClient.HubError> { HubClient(pairing).register("t", "d", "v") }
        assertEquals("The hub refused the phone key.", error.message)
    }

    @Test fun reviewsAndArchivesSessions() {
        answer = """{"ok":true,"idle_days":7,"counts":{"active":2,"stale":1,"dead":4,"recent":0},"active":[{"id":"a1","title":"Busy","why":"working now"}],"stale":[{"id":"s1","title":"Old work","description":"Old work; objective bind; idle 9 d","idle_days":9.2}],"dead":[]}"""
        val review = HubClient(pairing).sessions(7)
        assertEquals("/phone/sessions", received.single().first)
        assertEquals("2 active · 1 stale · 4 dead", review.summary())
        assertEquals(null, review.keptLine())
        assertEquals(IdleSession("s1", "Old work", "Old work; objective bind; idle 9 d", 9.2), review.staleSessions.single())
        assertEquals(ActiveSession("a1", "Busy", "working now"), review.activeSessions.single())

        answer = """{"ok":true,"archived":[{"id":"s1","title":"Old work"}],"refused":[{"id":"a1","title":"Busy","reason":"active: working now"}]}"""
        val result = HubClient(pairing).archiveSessions(listOf("s1", "a1"))
        assertEquals("""{"ids":["s1","a1"]}""", received.last().third)
        assertEquals(ArchiveResult(listOf("s1"), listOf(Refusal("a1", "Busy", "active: working now"))), result)
        HubClient(pairing).archiveSessions(emptyList(), dead = true)
        assertEquals("""{"dead":true}""", received.last().third)

        status = 504
        answer = """{"ok":false,"error":"the home machine has not answered in 45 s"}"""
        assertEquals("the home machine has not answered in 45 s", assertFailsWith<HubClient.HubError> { HubClient(pairing).sessions() }.message)
    }

    @Test fun readsKeptSessionsAndSetsTheKeepMark() {
        answer = """{"ok":true,"idle_days":3,"counts":{"active":1,"stale":0,"dead":0,"recent":0,"kept":1},"active":[{"id":"a1","title":"Busy","why":"working now; manual cleanup only"}],"stale":[],"dead":[],"kept":[{"id":"k1","title":"Old work","idle_days":9.2,"description":"Old work; no objective; idle 9.2 d; manual cleanup only"}]}"""
        val review = HubClient(pairing).sessions()
        assertEquals("1 active · 0 stale · 0 dead", review.summary())
        assertEquals("1 marked keep", review.keptLine())
        assertEquals(IdleSession("k1", "Old work", "Old work; no objective; idle 9.2 d; manual cleanup only", 9.2), review.keptSessions.single())
        assertEquals(ActiveSession("a1", "Busy", "working now", kept = true), review.activeSessions.single())

        answer = """{"ok":true,"id":"k1","title":"Old work","keep":false,"task_id":"t3"}"""
        assertEquals(KeepResult("k1", "Old work", false), HubClient(pairing).keepSession("k1", false))
        assertEquals("/phone/sessions/keep" to """{"id":"k1","keep":false}""", received.last().first to received.last().third)

        status = 409
        answer = """{"ok":false,"id":"mine","title":null,"keep":true,"error":"not one of your hub sessions","task_id":"t4"}"""
        assertEquals("not one of your hub sessions", assertFailsWith<HubClient.HubError> { HubClient(pairing).keepSession("mine", true) }.message)
    }

    @Test fun pairingLinksAndChecks() {
        val p = Pairing.fromLink("aihub://pair?url=https%3A%2F%2Fai-hub.vercel.app%2Fmcp&key=$key")
        assertEquals(Pairing("https://ai-hub.vercel.app", key), p)
        assertFailsWith<IllegalArgumentException> { Pairing("http://example.com", key) }
        assertFailsWith<IllegalArgumentException> { Pairing("https://example.com", "short") }
        assertTrue(runCatching { Pairing.fromLink("https://pair?url=x") }.isFailure)
    }
}
