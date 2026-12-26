package ai.hub.phone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** A session the hub keeps: it works, waits for the user, or is persistent. [kept]: also marked "manual cleanup only". */
data class ActiveSession(val id: String, val title: String, val why: String, val kept: Boolean = false)

/** A session idle for longer than the limit; the user decides. `description` is its one line. */
data class StaleSession(val id: String, val title: String, val description: String, val idleDays: Double?)

/** A session marked "manual cleanup only" and not active: never archived in bulk, only by its own Keep switch turned off first. */
data class KeptSession(val id: String, val title: String, val description: String, val idleDays: Double?)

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
    val staleSessions: List<StaleSession>,
    val kept: Int = 0,
    val keptSessions: List<KeptSession> = emptyList(),
) {
    /** The first line of the card. */
    fun summary(): String = "$active active (kept) · $stale stale · $dead dead" + if (kept > 0) " · $kept marked keep" else ""

    companion object {
        fun parse(text: String): SessionReview {
            val o = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("The hub's session review is not readable.")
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
                staleSessions = o.objects("stale").mapNotNull { s ->
                    StaleSession(s.string("id") ?: return@mapNotNull null, s.string("title") ?: "Session", s.string("description") ?: "", (s["idle_days"] as? JsonPrimitive)?.doubleOrNull)
                },
                kept = counts.int("kept") ?: 0,
                keptSessions = o.objects("kept").mapNotNull { k ->
                    KeptSession(k.string("id") ?: return@mapNotNull null, k.string("title") ?: "Session", k.string("description") ?: "", (k["idle_days"] as? JsonPrimitive)?.doubleOrNull)
                },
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
            val o = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("The hub's answer is not readable.")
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
            val o = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("The hub's answer is not readable.")
            return KeepResult(
                id = o.string("id") ?: throw IllegalArgumentException("The hub's answer names no session."),
                title = o.string("title"),
                keep = (o["keep"] as? JsonPrimitive)?.booleanOrNull ?: throw IllegalArgumentException("The hub's answer does not say whether the session is kept."),
            )
        }
    }
}

private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(name: String) = (this[name] as? JsonPrimitive)?.intOrNull
private fun JsonObject.objects(name: String) = (this[name] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
