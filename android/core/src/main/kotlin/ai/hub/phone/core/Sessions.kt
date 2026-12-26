package ai.hub.phone.core

import kotlinx.serialization.json.JsonObject

/** A session the hub keeps: it works, waits for the user, or is persistent. [kept]: also marked "manual cleanup only". */
data class ActiveSession(val id: String, val title: String, val why: String, val kept: Boolean = false)

/**
 * A session that is not active, with its one line ([description]). In [SessionReview.staleSessions] it is idle for
 * longer than the limit and the user decides; in [SessionReview.keptSessions] it is marked "manual cleanup only":
 * never archived in bulk, only by its own Keep switch turned off first.
 */
data class IdleSession(val id: String, val title: String, val description: String, val idleDays: Double?)

/** The hub adds this to an active session's reason when it is marked "manual cleanup only". */
private const val MANUAL_SUFFIX = "; manual cleanup only"

/** The hub's sorting of the sessions it started (GET /phone/sessions). Dead ones are closed or failed, with nothing open. */
data class SessionReview(
    val idleDays: Int,
    val active: Int,
    val stale: Int,
    val dead: Int,
    val recent: Int,
    val activeSessions: List<ActiveSession>,
    val staleSessions: List<IdleSession>,
    val kept: Int = 0,
    val keptSessions: List<IdleSession> = emptyList(),
) {
    /** The first line of the card; short enough for one line on a small phone. The kept ones have a line of their own ([keptLine]). */
    fun summary(): String = "$active active · $stale stale · $dead dead"

    /** The second line of the card, or null when no session is marked keep. */
    fun keptLine(): String? = if (kept > 0) "$kept marked keep" else null

    companion object {
        fun parse(text: String): SessionReview {
            val o = jsonObject(text, "The hub's session review is not readable.")
            val counts = o["counts"] as? JsonObject ?: throw IllegalArgumentException("The hub's session review has no counts.")
            return SessionReview(
                idleDays = o.int("idle_days") ?: 3,
                active = counts.int("active") ?: 0,
                stale = counts.int("stale") ?: 0,
                dead = counts.int("dead") ?: 0,
                recent = counts.int("recent") ?: 0,
                activeSessions = o.objects("active").mapNotNull { a ->
                    val why = a.string("why") ?: ""
                    val kept = why.endsWith(MANUAL_SUFFIX)
                    ActiveSession(a.string("id") ?: return@mapNotNull null, a.string("title") ?: "Session", if (kept) why.removeSuffix(MANUAL_SUFFIX) else why, kept)
                },
                staleSessions = o.idle("stale"),
                kept = counts.int("kept") ?: 0,
                keptSessions = o.idle("kept"),
            )
        }
    }
}

/** A session the hub did not archive, and why. */
data class Refusal(val id: String, val title: String?, val reason: String)

/** What POST /phone/sessions/archive did. */
data class ArchiveResult(val archived: List<String>, val refused: List<Refusal>) {
    companion object {
        fun parse(text: String): ArchiveResult {
            val o = jsonObject(text, "The hub's answer is not readable.")
            return ArchiveResult(
                archived = o.objects("archived").mapNotNull { it.string("id") },
                refused = o.objects("refused").mapNotNull { r -> Refusal(r.string("id") ?: return@mapNotNull null, r.string("title"), r.string("reason") ?: "refused") },
            )
        }
    }
}

/** What POST /phone/sessions/keep did: the session is now marked "manual cleanup only" ([keep]) or not. */
data class KeepResult(val id: String, val title: String?, val keep: Boolean) {
    companion object {
        fun parse(text: String): KeepResult {
            val o = jsonObject(text, "The hub's answer is not readable.")
            return KeepResult(
                id = o.string("id") ?: throw IllegalArgumentException("The hub's answer names no session."),
                title = o.string("title"),
                keep = o.flag("keep") ?: throw IllegalArgumentException("The hub's answer does not say whether the session is kept."),
            )
        }
    }
}

private fun JsonObject.idle(name: String) = objects(name).mapNotNull { s ->
    IdleSession(s.string("id") ?: return@mapNotNull null, s.string("title") ?: "Session", s.string("description") ?: "", s.double("idle_days"))
}
