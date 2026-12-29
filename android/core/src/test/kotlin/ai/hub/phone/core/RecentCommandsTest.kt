package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals

class RecentCommandsTest {
    private val now = 1_000_000_000L

    private fun run(id: String, state: String, at: Long?) = CommandRun(id, "Task $id", "echo $id", state, "claude", at, null, null)

    private fun ids(runs: List<CommandRun>) = runs.map { it.id }

    @Test fun commandsThatHaveNotEndedStayHoweverOldTheyAre() {
        val old = now - 5 * 60 * 60 * 1000
        val view = RecentCommands.split(listOf(run("a", "waiting", old), run("b", "allowed", old), run("c", "running", old), run("d", "something_new", old)), now)
        assertEquals(listOf("a", "b", "c", "d"), ids(view.recent))
        assertEquals(emptyList(), ids(view.past))
    }

    @Test fun anEndedCommandStaysForTenMinutes() {
        val view = RecentCommands.split(listOf(run("done", "done", now - 1000), run("refused", "refused", now - 9 * 60_000), run("failed", "failed", now)), now)
        assertEquals(listOf("done", "refused", "failed"), ids(view.recent))
    }

    @Test fun theLimitItselfStaysAndOneMillisecondMoreGoes() {
        val view = RecentCommands.split(listOf(run("edge", "done", now - RecentCommands.RECENT_MS), run("over", "done", now - RecentCommands.RECENT_MS - 1)), now)
        assertEquals(listOf("edge"), ids(view.recent))
        assertEquals(listOf("over"), ids(view.past))
    }

    @Test fun anOldEndedCommandAndOneWithoutATimeAreHistory() {
        val view = RecentCommands.split(listOf(run("old", "done", now - 5 * 60 * 60 * 1000), run("none", "refused", null), run("new", "failed", now - 60_000)), now)
        assertEquals(listOf("new"), ids(view.recent))
        assertEquals(listOf("old", "none"), ids(view.past))
    }

    @Test fun aTimeInTheFutureBecauseOfAWrongClockCountsAsJustNow() {
        val view = RecentCommands.split(listOf(run("ahead", "done", now + 3 * 60 * 60 * 1000)), now)
        assertEquals(listOf("ahead"), ids(view.recent))
    }

    @Test fun theOrderOfTheHubIsKept() {
        val view = RecentCommands.split(listOf(run("1", "done", now - 20 * 60_000), run("2", "done", now - 1000), run("3", "done", now - 30 * 60_000), run("4", "running", now - 40 * 60_000)), now)
        assertEquals(listOf("2", "4"), ids(view.recent))
        assertEquals(listOf("1", "3"), ids(view.past))
    }
}
