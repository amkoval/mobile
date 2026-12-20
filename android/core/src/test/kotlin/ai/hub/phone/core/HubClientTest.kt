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

    @Test fun pairingLinksAndChecks() {
        val p = Pairing.fromLink("aihub://pair?url=https%3A%2F%2Fai-hub.vercel.app%2Fmcp&key=$key")
        assertEquals(Pairing("https://ai-hub.vercel.app", key), p)
        assertFailsWith<IllegalArgumentException> { Pairing("http://example.com", key) }
        assertFailsWith<IllegalArgumentException> { Pairing("https://example.com", "short") }
        assertTrue(runCatching { Pairing.fromLink("https://pair?url=x") }.isFailure)
    }
}
