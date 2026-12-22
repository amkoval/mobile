package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CommandsTest {
    private val base = mapOf("type" to "ai_hub_command", "id" to "c1", "tool" to "phone_media", "args" to "{\"command\":\"next\"}", "expires_at" to "2000")

    @Test fun parsesALiveCommand() {
        val run = assertIs<Received.Run>(Commands.parse(base, 1000))
        assertEquals("c1", run.command.id)
        assertEquals("\"next\"", run.command.args["command"].toString())
    }

    @Test fun anExpiredCommandIsNotRun() {
        assertEquals(Received.Expired("c1"), Commands.parse(base, 2001))
    }

    @Test fun ignoresOtherMessagesAndMalformedOnes() {
        assertEquals(Received.Ignore, Commands.parse(base + ("type" to "chat"), 1000))
        assertEquals(Received.Ignore, Commands.parse(base + ("args" to "[1]"), 1000))
        assertEquals(Received.Ignore, Commands.parse(base + ("args" to "{oops"), 1000))
        assertEquals(Received.Ignore, Commands.parse(base + ("tool" to "rm"), 1000))
        assertEquals(Received.Ignore, Commands.parse(base - "expires_at", 1000))
    }

    @Test fun parsesANotice() {
        assertEquals(Received.Notice("n1", "AI Hub", "Build done"), Commands.parse(mapOf("type" to "ai_hub_notice", "id" to "n1", "text" to "Build done"), 0))
        assertEquals(Received.Ignore, Commands.parse(mapOf("type" to "ai_hub_notice", "text" to ""), 0))
        assertEquals(Received.Notice("m1", "Message from release", "Ship it?", waiting = true), Commands.parse(mapOf("type" to "ai_hub_notice", "id" to "m1", "message_id" to "m1", "open" to "waiting", "title" to "Message from release", "text" to "Ship it?"), 0))
    }
}
