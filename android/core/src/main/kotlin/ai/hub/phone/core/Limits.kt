package ai.hub.phone.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** How much of one limit is used. */
data class Use(val used: Int, val limit: Int)

/** An agent that holds units or runs. [units] is 0 for one of an earlier day; [startedAtMs] is null when unreadable. */
data class LimitAgent(val id: String, val title: String, val project: String?, val workspace: String?, val model: String?, val units: Int, val startedAtMs: Long?, val state: String) {
    /** Only an agent known not to work is offered for archiving; the home computer checks again. */
    val archivable: Boolean get() = state in setOf("idle", "failed", "closed")
}

/** A project and the agents of it that hold units or run. */
data class LimitProject(val id: String?, val name: String, val units: Int, val running: Int)

/** A project that a limit refused and that started no agent since. It goes before lower ones until [firstUntilMs]. */
data class WaitingProject(val name: String, val sinceMs: Long?, val times: Int, val rule: String, val firstUntilMs: Long? = null)

/** Units and running agents, as one choice. */
data class Amounts(val units: Int, val running: Int)

/** A project the user can put in an order. */
data class RankedProject(val id: String, val name: String)

/** What the user may choose. [day] is the day at home, [normal] the limits without a raise, [most] the highest raise. */
data class Changeable(
    val day: String,
    val normal: Amounts,
    val most: Amounts,
    /** Every project, those of the order first; the first [ranked] are in the order. */
    val projects: List<RankedProject>,
    val ranked: Int,
    /** The raise chosen for this day, also when the home computer has not taken it over yet. */
    val raise: Amounts?,
    /** False while the home computer still uses an earlier order. */
    val orderTaken: Boolean,
)

/** A start that a limit refused today. */
data class RefusedStart(val atMs: Long?, val project: String?, val model: String?, val rule: String)

/** The agent limits and who holds them. */
data class Limits(
    val units: Use,
    val running: Use,
    val starts: Use,
    val unread: Int,
    val projects: List<LimitProject>,
    val agents: List<LimitAgent>,
    val leftOut: Int,
    val waiting: List<WaitingProject>,
    val refused: List<RefusedStart>,
    /** Null when the home computer takes no choices yet. */
    val change: Changeable? = null,
) {
    /** The same without the agents [ids], which were archived after these numbers were counted. */
    fun without(ids: Set<String>): Limits {
        val gone = agents.filter { it.id in ids }
        if (gone.isEmpty()) return this
        return copy(
            units = units.copy(used = units.used - gone.sumOf { it.units }),
            projects = projects.map { p -> p.copy(units = p.units - gone.filter { it.project == p.id }.sumOf { it.units }) },
            agents = agents - gone.toSet(),
        )
    }
}

/** GET /phone/limits: the numbers the home computer sent last, when, and whether that is too long ago ([stale]). */
data class LimitsAnswer(val atMs: Long?, val stale: Boolean, val limits: Limits?) {
    companion object {
        fun parse(text: String): LimitsAnswer {
            val unreadable = "The hub's agent limits are not readable."
            val o = jsonObject(text, unreadable)
            val l = o["limits"] as? JsonObject ?: return LimitsAnswer(o.time("at"), true, null)
            fun use(name: String, used: String): Use {
                val part = l[name] as? JsonObject ?: throw IllegalArgumentException(unreadable)
                return Use(part.int(used) ?: throw IllegalArgumentException(unreadable), part.int("limit") ?: throw IllegalArgumentException(unreadable))
            }
            return LimitsAnswer(
                atMs = o.time("at"),
                stale = o.flag("stale") ?: true,
                limits = Limits(
                    units = use("units", "held"),
                    running = use("running", "count"),
                    starts = use("starts", "last_hour"),
                    unread = l.int("unread") ?: 0,
                    projects = l.objects("projects").map { LimitProject(it.string("id"), it.string("name") ?: NO_PROJECT, it.int("units") ?: 0, it.int("running") ?: 0) },
                    agents = l.objects("agents").mapNotNull { a ->
                        LimitAgent(
                            id = a.string("id") ?: return@mapNotNull null,
                            title = a.string("title")?.takeIf { it.isNotBlank() } ?: "Agent without a title",
                            project = a.string("project"),
                            workspace = a.string("workspace"),
                            model = a.string("model") ?: a.string("provider"),
                            units = a.int("units") ?: 0,
                            startedAtMs = a.time("started_at"),
                            state = a.string("state") ?: "unknown",
                        )
                    },
                    leftOut = l.int("agents_left_out") ?: 0,
                    waiting = l.objects("waiting").map { WaitingProject(it.string("name") ?: NO_PROJECT, it.time("since"), it.int("times") ?: 1, it.string("rule") ?: "", it.time("first_until")) },
                    refused = l.objects("refused").map { RefusedStart(it.time("at"), it.string("name"), it.string("model") ?: it.string("provider"), it.string("rule") ?: "") },
                    change = changeable(l, o["choices"] as? JsonObject),
                ),
            )
        }

        private fun changeable(l: JsonObject, chosen: JsonObject?): Changeable? {
            fun amounts(o: JsonObject?): Amounts? = Amounts(o?.int("units") ?: return null, o.int("running") ?: return null)
            val day = l.string("day") ?: return null
            val sent = l.objects("order").mapNotNull { p -> p.string("id")?.let { RankedProject(it, p.string("name") ?: NO_PROJECT) to (p.flag("listed") ?: false) } }
            val used = sent.filter { it.second }.map { it.first.id }
            val order = ((chosen?.get("order") as? JsonObject)?.get("projects") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val names = sent.associate { it.first.id to it.first }
            val first = order.mapNotNull(names::get)
            return Changeable(
                day = day,
                normal = amounts(l["base"] as? JsonObject) ?: return null,
                most = amounts(l["raise_max"] as? JsonObject) ?: return null,
                projects = first + sent.map { it.first }.filter { it !in first }.sortedBy { it.name.lowercase() },
                ranked = first.size,
                raise = (chosen?.get("raise") as? JsonObject)?.takeIf { it.string("day") == day }?.let(::amounts),
                orderTaken = first.map { it.id } == used,
            )
        }

        private const val NO_PROJECT = "No project"
    }
}
