package ai.hub.phone.core

/** The commands the hub logged, split into what belongs on "Waiting for you" and what is only history. */
data class CommandView(val recent: List<CommandRun>, val past: List<CommandRun>)

object RecentCommands {
    /** How long an ended command stays on the screen, so that the user sees the result of what was just allowed. */
    const val RECENT_MS = 10 * 60 * 1000L

    private val ended = setOf("done", "failed", "refused")

    /**
     * A command that has not ended (waiting, allowed, running, or a state this version does not know) stays.
     * An ended one stays for [RECENT_MS] after its time. The hub's record has no end time, so the time of the
     * request stands for it. A time in the future (a wrong clock) counts as just now; one without a time is old.
     */
    fun recent(run: CommandRun, nowMs: Long): Boolean {
        if (run.state !in ended) return true
        val at = run.requestedAtMs ?: return false
        return nowMs - at <= RECENT_MS
    }

    fun split(runs: List<CommandRun>, nowMs: Long): CommandView {
        val (recent, past) = runs.partition { recent(it, nowMs) }
        return CommandView(recent, past)
    }
}
