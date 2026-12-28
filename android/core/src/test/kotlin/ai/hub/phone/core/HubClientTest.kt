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

    @Test fun readsTheAgentLimitsAndTakesAnArchivedAgentOut() {
        answer = """{"at":"2026-12-28T09:00:00.000Z","stale":false,"limits":{"units":{"held":10,"limit":120},"running":{"count":1,"limit":8},"starts":{"last_hour":2,"limit":30},"unread":0,
            "projects":[{"id":"p1","name":"Game","units":10,"running":1}],
            "agents":[{"id":"a1","title":"Levels","project":"p1","workspace":null,"provider":"claude","model":null,"units":6,"started_at":"2026-12-28T08:00:00.000Z","state":"running"},
                      {"id":"a2","title":null,"project":"p1","workspace":"dev","provider":"claude","model":"m","units":4,"started_at":"2026-12-28T08:30:00.000Z","state":"idle"},
                      {"id":"a3","title":"New kind","project":"p1","units":0,"state":"something new"}],
            "agents_left_out":0,"waiting":[{"project":"p2","name":"Site","since":"2026-12-28T08:40:00.000Z","last_at":"2026-12-28T08:50:00.000Z","times":2,"rule":"dailyUnits"}],"refused":[]}}"""
        val found = HubClient(pairing).limits()
        assertEquals("/phone/limits", received.single().first)
        val limits = found.limits!!
        assertEquals(listOf(false, true, false), limits.agents.map { it.archivable })
        assertEquals("claude", limits.agents[0].model)
        assertEquals("Site", limits.waiting.single().name)
        val after = limits.without(setOf("a2"))
        assertEquals(Use(6, 120), after.units)
        assertEquals(6, after.projects.single().units)
        assertEquals(listOf("a1", "a3"), after.agents.map { it.id })
        answer = """{"at":null,"stale":true,"limits":null}"""
        assertEquals(LimitsAnswer(null, true, null), HubClient(pairing).limits())
        answer = """{"at":null,"stale":false,"limits":{}}"""
        assertFailsWith<IllegalArgumentException> { HubClient(pairing).limits() }
        status = 404
        assertEquals("The hub cannot show the agent limits yet. It needs an update.", assertFailsWith<HubClient.HubError> { HubClient(pairing).limits() }.message)
    }

    @Test fun readsWhatCanBeChosenAndSendsASignedChoice() {
        fun answer(choices: String, listed: String) = """{"at":"2026-12-28T09:00:00.000Z","stale":false,"limits":{"units":{"held":10,"limit":120},"running":{"count":1,"limit":8},"starts":{"last_hour":2,"limit":30},
            "waiting":[{"project":"p2","name":"Site","since":"2026-12-28T08:40:00.000Z","times":1,"rule":"dailyUnits","first_until":"2026-12-28T08:55:00.000Z"}],
            "day":"2026-12-28","base":{"units":120,"running":8},"raise_max":{"units":200,"running":10},"order":[$listed]},"choices":$choices}"""
        val listed = """{"id":"p1","name":"Game","listed":true},{"id":"p3","name":"Notes","listed":false},{"id":"p2","name":"Site","listed":false}"""
        answer = answer("""{"order":{"at":"x","projects":["p2","p1","gone"]},"raise":{"at":"x","day":"2026-12-28","units":160,"running":9}}""", listed)
        val limits = HubClient(pairing).limits().limits!!
        val change = limits.change!!
        assertEquals(listOf("p2", "p1", "p3"), change.projects.map { it.id })
        assertEquals(2, change.ranked)
        assertEquals(false, change.orderTaken)
        assertEquals(Amounts(160, 9), change.raise)
        assertEquals(java.time.Instant.parse("2026-12-28T08:55:00.000Z").toEpochMilli(), limits.waiting.single().firstUntilMs)
        answer = answer("""{"order":{"at":"x","projects":["p1"]},"raise":{"at":"x","day":"2026-12-27","units":160,"running":9}}""", listed)
        assertEquals(null to true, HubClient(pairing).limits().limits!!.change!!.let { it.raise to it.orderTaken })

        received.clear()
        val payload = Answers.limitsRaise("2026-12-28", Amounts(160, 9), 5)
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"limits_raise","day":"2026-12-28","units":160,"running":9}""", payload)
        assertEquals("""{"v":1,"at":5,"via":"tap","kind":"limits_order","projects":["p2","p1"]}""", Answers.limitsOrder(listOf("p2", "p1"), 5))
        answer = """{"ok":true,"text":"Raised."}"""
        assertEquals("Raised.", HubClient(pairing).chooseLimits(payload, "sig"))
        assertEquals("/phone/limits/choice", received.single().first)
        status = 409
        answer = """{"ok":false,"text":"A newer change was already made."}"""
        assertEquals("A newer change was already made.", assertFailsWith<HubClient.HubError> { HubClient(pairing).chooseLimits(payload, "sig") }.message)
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
