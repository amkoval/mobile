package ai.hub.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import ai.hub.phone.core.Amounts
import ai.hub.phone.core.Answers
import ai.hub.phone.core.Changeable
import ai.hub.phone.core.LimitAgent
import ai.hub.phone.core.LimitProject
import ai.hub.phone.core.Limits
import ai.hub.phone.core.LimitsAnswer
import ai.hub.phone.core.Use
import java.util.Date

/**
 * The limits for starting agents and who holds them: the totals, the projects that wait because of a limit, and the
 * agents of each project. An agent that does not work can be archived to free its units, one at a time and only after
 * a question that names it. The home computer checks again and refuses an active one; that reason is shown on its row.
 * The user also puts the projects in an order and raises the limits for today, each signed with this phone's key.
 */
class LimitsActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var said: TextView
    private var answer: LimitsAnswer? = null
    private var loadError: String? = null
    private val jobs = OneAtATime(this)
    private val refusals = mutableMapOf<String, String>()
    /** Agents archived here, by id, with the time of the numbers shown then: those numbers still count them. */
    private val archived = mutableMapOf<String, Long?>()
    /** The order as changed here and not saved yet, by project id. */
    private var draft: List<String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = column()
        column.addView(titleBar("Agent limits"))
        column.gap(12)
        said = banner(selectable = true)
        column.addView(said)
        content = column()
        column.addView(content)
        show(column)
    }

    override fun onResume() {
        super.onResume()
        draw()
        load()
    }

    private fun load() {
        if (Settings(this).pairing == null) return
        work("Reading the agent limits…", "Hub not reached") {
            val fresh = Hub.limits(applicationContext)
            runOnUiThread { take(fresh) }
            null
        }
    }

    private fun take(fresh: LimitsAnswer) {
        answer = fresh
        loadError = null
        archived.entries.removeAll { it.value != fresh.atMs }
    }

    /** Runs [what] in the background, one at a time, with [note] meanwhile; a failure is shown after [failure]. */
    private fun work(note: String, failure: String, what: () -> String?) {
        if (jobs.busy) return said.say("One moment…", toTop = true)
        said.say(note)
        jobs.start(what) { result ->
            result.onSuccess { text -> if (text != null) said.say(text) else said.visibility = View.GONE }
            result.onFailure { error ->
                val why = error.message ?: error.javaClass.simpleName
                if (answer == null) loadError = why
                said.say("$failure: $why", toTop = true)
            }
            draw()
        }
    }

    private fun confirm(agent: LimitAgent) {
        val frees = if (agent.units > 0) "This frees ${units(agent.units)}." else "It holds no units today, so this frees none."
        AlertDialog.Builder(this).setTitle("Archive \"${agent.title}\"?")
            .setMessage("$frees The agent stops being available; its history stays in Paseo.")
            .setPositiveButton("Archive") { _, _ -> archive(agent) }
            .setNegativeButton("Cancel", null).show()
            .getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun archive(agent: LimitAgent) {
        val shownAt = answer?.atMs
        work("Archiving ${agent.title}…", "Not archived") {
            val result = Hub.archiveSessions(applicationContext, listOf(agent.id), false)
            val fresh = runCatching { Hub.limits(applicationContext) }.getOrNull()
            val done = agent.id in result.archived
            runOnUiThread {
                refusals.remove(agent.id)
                if (done) archived[agent.id] = shownAt
                else refusals[agent.id] = "Not archived: ${result.refused.firstOrNull { it.id == agent.id }?.reason ?: "the home computer gave no reason"}"
                fresh?.let(::take)
            }
            if (done) "Archived ${agent.title}." + if (agent.units > 0) " ${units(agent.units)} freed." else "" else "${agent.title} was not archived. The reason is on its card."
        }
    }

    private fun draw() {
        content.removeAllViews()
        if (Settings(this).pairing == null) return muted("Connect the app to the hub under Configuration first.")
        val a = answer ?: return Unit.also { if (loadError != null) content.addSpaced(action("Try again") { load() }) }
        val limits = a.limits?.without(archived.keys)
        if (limits == null) {
            muted("The home computer has not sent the agent limits yet. It sends them after the next agent starts or works.")
            return content.addSpaced(action("Refresh", false) { load() })
        }
        if (a.stale) content.addView(warning("These numbers are from ${clock(a.atMs)}. The home computer has sent nothing since, so they may be wrong.").apply { setPadding(dp(4), 0, dp(4), 0) })
        totals(limits, a.stale)
        waiting(limits)
        limits.change?.let(::order)
        limits.projects.forEach { p -> project(p, limits.agents.filter { it.project == p.id }) }
        if (limits.agents.isEmpty()) muted("No agent holds units now.")
        if (limits.leftOut > 0) muted("and ${if (limits.leftOut == 1) "1 more agent" else "${limits.leftOut} more agents"}")
        refused(limits)
    }

    private fun muted(value: String) = content.addView(text(value, 14f, Palette.muted).apply { setPadding(dp(4), dp(8), dp(4), 0) })

    private fun totals(l: Limits, stale: Boolean) {
        val card = box()
        meter(card, l.units, "${l.units.used} of ${units(l.units.limit)} held")
        meter(card, l.running, "${l.running.used} of ${l.running.limit} agents running")
        meter(card, l.starts, "${l.starts.used} of ${l.starts.limit} starts in the last hour")
        card.addView(text("A bigger model costs more units. An agent holds its units until it is archived or the day ends.", 14f, Palette.muted))
        if (l.unread > 0) card.addView(warning("Paseo gave no answer about ${if (l.unread == 1) "1 agent, so it is" else "${l.unread} agents, so they are"} counted as well.").apply { setPadding(0, dp(8), 0, 0) })
        card.gap(12)
        l.change?.let { raise(card, l, it, stale) }
        card.addView(action("Refresh", false) { load() })
        content.addSpaced(card)
    }

    private fun raise(card: LinearLayout, l: Limits, c: Changeable, stale: Boolean) {
        val now = Amounts(l.units.limit, l.running.limit)
        val chosen = c.raise ?: c.normal
        val note = when {
            now != chosen && c.raise != null -> "You raised today's limits to ${words(chosen)}. The home computer has not taken that over yet."
            now != chosen -> "The raise is ended. The home computer has not taken that over yet."
            c.raise != null -> "Raised until the end of today. The normal limits are ${words(c.normal)}."
            else -> null
        }
        note?.let {
            card.addView(text(it, 14f, Palette.amber))
            card.gap(12)
        }
        if (stale || !mayChoose()) return
        card.addView(action(if (c.raise == null) "Raise for today" else "Change the raise", false) { askRaise(c, chosen) })
        card.gap(10)
        if (c.raise != null) {
            card.addView(action("Back to the normal limits", false) { choose("Ending the raise…") { Answers.limitsRaiseEnd(it) } })
            card.gap(10)
        }
    }

    private fun askRaise(c: Changeable, from: Amounts) {
        var to = from
        val column = column().apply { setPadding(dp(24), dp(12), dp(24), 0) }
        val redraw = mutableListOf<() -> Unit>()
        fun stepper(name: String, step: Int, range: IntRange, read: (Amounts) -> Int, write: (Int) -> Amounts) {
            val value = text("", 16f, bold = true)
            fun button(sign: String, label: String, by: Int) = action(sign, false) {
                to = write((read(to) + by).coerceIn(range))
                redraw.forEach { it() }
            }.apply {
                contentDescription = label
                minWidth = dp(52)
            }
            val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(value, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            line.addView(button("−", "Fewer $name", -step))
            line.addView(button("+", "More $name", step), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
            column.addView(line)
            column.gap(10)
            redraw += { value.text = if (read(to) == read(from)) "${read(from)} $name" else "${read(from)} → ${read(to)} $name" }
        }
        stepper("units", 10, c.normal.units..c.most.units, { it.units }) { to.copy(units = it) }
        stepper("agents at once", 1, c.normal.running..c.most.running, { it.running }) { to.copy(running = it) }
        column.addView(text("At most ${words(c.most)}. It ends by itself at the end of today.", 14f, Palette.muted))
        val dialog = AlertDialog.Builder(this).setTitle("Raise the limits for today").setView(ScrollView(this).apply { addView(column) })
            .setPositiveButton("Save") { _, _ ->
                choose("Changing today's limits…") { at -> if (to == c.normal) Answers.limitsRaiseEnd(at) else Answers.limitsRaise(c.day, to, at) }
            }
            .setNegativeButton("Cancel", null).show()
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply { filterTouchesWhenObscured = true }
        redraw += { save.isEnabled = to != from }
        redraw.forEach { it() }
    }

    /** Signs what [payload] makes for the time of this tap, sends it and reads the limits again. */
    private fun choose(note: String, done: () -> Unit = {}, payload: (Long) -> String) {
        val signed = payload(System.currentTimeMillis())
        work(note, "Not changed") {
            val said = Hub.chooseLimits(applicationContext, signed)
            val fresh = runCatching { Hub.limits(applicationContext) }.getOrNull()
            runOnUiThread {
                done()
                if (fresh != null) take(fresh) else draw()
            }
            said
        }
    }

    private fun mayChoose() = Settings(this).keyApproved

    private fun words(a: Amounts) = "${units(a.units)} and ${if (a.running == 1) "1 agent" else "${a.running} agents"} at once"

    private fun order(c: Changeable) {
        if (c.projects.isEmpty()) return
        content.addView(section("WHO GOES FIRST"))
        val saved = c.projects.take(c.ranked).map { it.id }
        val ids = draft ?: saved
        val card = card()
        card.addView(text("When there is no room for all, a refused project in this order goes before the ones below it, for up to 15 minutes. Nothing is stopped.", 14f, Palette.muted).apply { setPadding(0, dp(8), 0, dp(4)) })
        if (!mayChoose()) card.addView(warning("To change the order or the limits, this phone's key must be approved. The inbox shows how.").apply { setPadding(0, dp(4), 0, dp(4)) })
        else if (draft == null && !c.orderTaken) card.addView(text("The home computer has not taken this order over yet.", 14f, Palette.amber).apply { setPadding(0, dp(4), 0, dp(4)) })
        fun change(next: List<String>) {
            draft = next.takeIf { it != saved }
            draw()
        }
        val byId = c.projects.associateBy { it.id }
        ids.mapNotNull(byId::get).forEachIndexed { i, p ->
            val buttons = LinearLayout(this)
            if (i > 0) buttons.addView(small("Up", "Move ${p.name} up") { change(ids.toMutableList().apply { add(i - 1, removeAt(i)) }) })
            buttons.addView(small("Remove", "Take ${p.name} out of the order") { change(ids - p.id) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { if (i > 0) marginStart = dp(8) })
            card.addView(entry("${i + 1}. ${p.name}", null, buttons.takeIf { mayChoose() }))
        }
        c.projects.filter { it.id !in ids }.forEach { p ->
            card.addView(entry(p.name, text("no place in the order", 13f, Palette.muted), if (mayChoose()) small("Add", "Add ${p.name} to the order") { change(ids + p.id) } else null))
        }
        if (draft != null) {
            card.gap(8)
            card.addView(action("Save order") { choose("Saving the order…", { draft = null }) { Answers.limitsOrder(ids, it) } }.apply { filterTouchesWhenObscured = true })
            card.gap(10)
            card.addView(action("Undo changes", false) { change(saved) })
            card.gap(8)
        }
        content.addView(card)
    }

    /** A row whose buttons go below its words when a narrow screen or large text leaves no room beside them. */
    private fun entry(title: String, detail: TextView?, buttons: View?): View {
        val roomy = resources.configuration.run { screenWidthDp / fontScale } >= 340
        if (buttons == null || roomy) return row(title, detail, buttons)
        return column().apply {
            addView(row(title, detail, null))
            addView(buttons, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            gap(8)
        }
    }

    private fun small(label: String, description: String, onClick: () -> Unit) = action(label, false, onClick).apply {
        textSize = 14f
        minHeight = dp(48)
        setPadding(dp(14), 0, dp(14), 0)
        contentDescription = description
    }

    private fun meter(card: LinearLayout, use: Use, label: String) {
        val full = use.used >= use.limit
        card.addView(text(label, 16f, if (full) Palette.amber else Palette.text, bold = true))
        card.gap(6)
        card.addView(
            ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = use.limit.coerceAtLeast(1)
                progress = use.used.coerceIn(0, max)
                progressTintList = ColorStateList.valueOf(if (full) Palette.amber else Palette.accent)
                progressBackgroundTintList = ColorStateList.valueOf(Palette.line)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(8)),
        )
        card.gap(14)
    }

    private fun waiting(l: Limits) {
        if (l.waiting.isEmpty()) return
        content.addView(section("WAITING"))
        val card = card()
        l.waiting.forEach { w ->
            val tried = if (w.times == 1) "refused once" else "refused ${w.times} times"
            card.addView(row(w.name, text("Waits since ${clock(w.sinceMs)}, $tried: ${reason(w.rule)}${w.firstUntilMs?.let { ". Goes first until ${clock(it)}" } ?: ""}", 14f, Palette.amber), null))
        }
        content.addView(card)
    }

    private fun project(p: LimitProject, agents: List<LimitAgent>) {
        if (agents.isEmpty()) return
        content.addView(section("${p.name} · ${units(p.units)}"))
        val card = card()
        agents.forEach { a ->
            val facts = listOfNotNull(state(a.state), if (a.units > 0) units(a.units) else "no units today", age(a.startedAtMs), a.model, a.workspace)
            val button = if (!a.archivable) null else small("Archive", "Archive ${a.title}") { confirm(a) }
            card.addView(entry(a.title, text(facts.joinToString(" · "), 13f, Palette.muted), button))
            refusals[a.id]?.let { card.addView(warning(it, 13f).apply { setPadding(0, 0, 0, dp(8)) }) }
        }
        content.addView(card)
    }

    private fun refused(l: Limits) {
        if (l.refused.isEmpty()) return
        content.addView(section("REFUSED TODAY"))
        val card = card()
        l.refused.forEach { r ->
            card.addView(row(r.project ?: "Unknown project", text(listOfNotNull(clock(r.atMs), r.model, reason(r.rule)).joinToString(" · "), 13f, Palette.muted), null))
        }
        content.addView(card)
    }

    private fun units(n: Int) = if (n == 1) "1 unit" else "$n units"

    private fun clock(ms: Long?): String = ms?.let { DateFormat.getTimeFormat(this).format(Date(it)) } ?: "an unknown time"

    private fun state(state: String) = when (state) {
        "running" -> "working"
        "idle" -> "idle"
        "failed" -> "failed"
        "closed" -> "closed"
        else -> "state unknown"
    }

    private fun reason(rule: String) = when (rule) {
        "dailyUnits" -> "not enough units left"
        "maxRunning" -> "too many agents running"
        "maxStartsPerHour" -> "too many starts in one hour"
        "priority" -> "another project goes first"
        else -> "a limit"
    }

    private fun age(startedAtMs: Long?): String? {
        val minutes = ((System.currentTimeMillis() - (startedAtMs ?: return null)) / 60_000).coerceAtLeast(0)
        return when {
            minutes < 60 -> "$minutes min old"
            minutes < 48 * 60 -> "${minutes / 60} h old"
            else -> "${minutes / (24 * 60)} days old"
        }
    }
}
