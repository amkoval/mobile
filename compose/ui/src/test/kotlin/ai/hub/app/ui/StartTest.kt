package ai.hub.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class StartTest {
    private fun objective(id: String, state: String, who: String, vararg waiting: Waiting) =
        Objective(id, id, "dashboard/$id", id, Label(state, state), null, Label(who, who), waiting.toList(), emptyList(), emptyList(), null, "sessions/coordinator")

    private val asks = Waiting("w", Label("question", "Question"), "Which one?")

    @Test
    fun keepsPlannedAndFinishedApartAndShowsEachObjectiveOnce() {
        val all = listOf(
            objective("due", "active", "you", asks), objective("due later", "planned", "you"), objective("works", "active", "agent"), objective("starts", "planned", "agent"),
            objective("waits", "active", "outside"), objective("idle", "active", "none"), objective("new state", "paused", "none"),
            objective("plan", "planned", "none"), objective("made", "implemented", "none"), objective("dropped", "cancelled", "none"),
        )
        val board = Board(all)
        fun ids(list: List<Objective>) = list.map { it.id }
        assertEquals(listOf("due", "due later"), ids(board.waiting))
        assertEquals(listOf("works", "starts", "waits", "idle", "new state"), ids(board.going))
        assertEquals(listOf("plan"), ids(board.planned))
        assertEquals(listOf("made", "dropped"), ids(board.over))
    }

    @Test
    fun countsWhatWaitsWhateverTheFilterShows() {
        fun list(at: String?) = ObjectiveList(
            current = false, stale = false, at = at, filter = ObjectiveList.Filter("agent"), choices = ObjectiveList.Choices(listOf(ObjectiveList.Choice("you", "Waiting for you", 2)), emptyList()),
            objectives = emptyList(), total = 5, unlinked = ObjectiveList.Unlinked("Not linked", listOf(asks)),
        )
        assertEquals(3, list("2027-01-04T08:00:00.000Z").waits)
        // Not read yet is not "nothing".
        assertEquals(null, list(null).waits)
    }

    @Test
    fun saysDoneOnlyOfWhatIsDone() {
        fun rest(vararg states: String) = Overview(SessionList.View(SessionList.Options(), states.mapIndexed { i, state ->
            Row("$i", "$i", "claude", null, state, false, emptyList(), state == "needs_input", emptyList(), null, false, emptyList(), null, "", emptyList(), false)
        }, emptyList(), states.size)).rest
        assertEquals("2 sessions are working. Everything else is done.", rest("running", "running", "done", "needs_input"))
        assertEquals("1 session is working.", rest("running", "needs_input"))
        assertEquals("No session is working. 1 failed. 2 are finished and not seen yet. Everything else is done.", rest("failed", "attention", "attention", "done"))
        assertEquals("No session is working.", rest("done", "a new state"))
    }
}
