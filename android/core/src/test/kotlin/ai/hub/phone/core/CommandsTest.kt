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
}
