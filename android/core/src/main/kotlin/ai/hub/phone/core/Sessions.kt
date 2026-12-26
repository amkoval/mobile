package ai.hub.phone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** A session the hub keeps: it works, waits for the user, or is persistent. */
data class ActiveSession(val id: String, val title: String, val why: String)

/** A session idle for longer than the limit; the user decides. `description` is its one line. */
data class StaleSession(val id: String, val title: String, val description: String, val idleDays: Double?)

/** The hub's sorting of the sessions it started (GET /phone/sessions). Dead ones are closed or failed, with nothing open. */
data class SessionReview(
    val idleDays: Int,
    val active: Int,
    val stale: Int,
    val dead: Int,
    val recent: Int,
    val activeSessions: List<ActiveSession>,
    val staleSessions: List<StaleSession>,
) {
    /** The first line of the card. */
    fun summary(): String = "$active active (kept) · $stale stale · $dead dead"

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
                activeSessions = o.objects("active").mapNotNull { a -> ActiveSession(a.string("id") ?: return@mapNotNull null, a.string("title") ?: "Session", a.string("why") ?: "") },
                staleSessions = o.objects("stale").mapNotNull { s ->
                    StaleSession(s.string("id") ?: return@mapNotNull null, s.string("title") ?: "Session", s.string("description") ?: "", (s["idle_days"] as? JsonPrimitive)?.doubleOrNull)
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

private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(name: String) = (this[name] as? JsonPrimitive)?.intOrNull
private fun JsonObject.objects(name: String) = (this[name] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
