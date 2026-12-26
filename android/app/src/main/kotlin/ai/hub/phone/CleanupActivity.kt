package ai.hub.phone

import android.app.Activity
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ai.hub.phone.core.ArchiveResult
import ai.hub.phone.core.SessionReview
import ai.hub.phone.core.StaleSession
import kotlin.concurrent.thread

/**
 * The hub's sessions, sorted by the home machine: active ones are kept, dead ones (closed or failed,
 * nothing open) can go at once, stale ones (idle for days) each have one line and a checkbox. Archiving
 * keeps a session's history in Paseo. A refusal says why on the session's own card.
 */
class CleanupActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var said: TextView
    private var review: SessionReview? = null
    private var loadError: String? = null
    private val selected = mutableSetOf<String>()
    /** Why the hub did not archive a session, by id, shown on its card until the next try. */
    private val refusals = mutableMapOf<String, String>()
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = column()
        column.addView(titleBar("Clean up sessions"))
        column.gap(12)
        said = text("", 14f).apply { background = rounded(Palette.card, 16, Palette.line); setPadding(dp(16), dp(12), dp(16), dp(12)); visibility = View.GONE; setTextIsSelectable(true) }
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

    private fun load() = work("Reading the sessions from the home machine…") {
        val fresh = Hub.sessions(applicationContext)
        runOnUiThread {
            review = fresh
            loadError = null
            selected.retainAll(fresh.staleSessions.map { it.id }.toSet())
        }
        null
    }

    /** Runs [what] in the background, one at a time; a failure is shown, never swallowed. */
    private fun work(note: String?, what: () -> String?) {
        if (busy) return say("One moment…")
        busy = true
        note?.let(::say)
        thread {
            val result = runCatching(what)
            runOnUiThread {
                busy = false
                result.onSuccess { text -> if (text != null) say(text) else if (note != null) said.visibility = View.GONE }
                result.onFailure { error ->
                    val why = error.message ?: error.javaClass.simpleName
                    if (review == null) loadError = why
                    say(if (note?.startsWith("Reading") == true) "Hub not reached: $why" else "Not sent: $why")
                }
                draw()
            }
        }
    }

    private fun say(text: String) {
        said.text = text
        said.visibility = View.VISIBLE
        (said.parent?.parent as? ScrollView)?.let { scroll -> scroll.post { scroll.smoothScrollTo(0, 0) } }
    }

    private fun archive(ids: List<String>, dead: Boolean) {
        if (!dead && ids.isEmpty()) return say("Tick the stale sessions to archive first.")
        ids.forEach(refusals::remove)
        work(null) {
            val result = Hub.archiveSessions(applicationContext, ids, dead)
            val fresh = runCatching { Hub.sessions(applicationContext) }.getOrNull()
            runOnUiThread { applyResult(result, fresh) }
            outcome(result, fresh)
        }
    }

    private fun applyResult(result: ArchiveResult, fresh: SessionReview?) {
        selected.removeAll(result.archived.toSet())
        result.refused.forEach { refusals[it.id] = it.reason }
        if (fresh != null) review = fresh
    }

    /** The line at the top: what was archived, and the refusals that have no card of their own. */
    private fun outcome(result: ArchiveResult, fresh: SessionReview?): String {
        val onCards = (fresh ?: review)?.staleSessions?.map { it.id }?.toSet().orEmpty()
        val elsewhere = result.refused.filter { it.id !in onCards }
        val head = "Archived ${result.archived.size} session${if (result.archived.size == 1) "" else "s"}." +
            if (result.refused.isNotEmpty()) " ${result.refused.size} not archived." else ""
        return (listOf(head) + elsewhere.map { "Not archived: ${it.title ?: it.id}: ${it.reason}" }).joinToString("\n")
    }

    private fun box(): LinearLayout = card().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }

    private fun add(view: View) = content.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })

    private fun draw() {
        content.removeAllViews()
        if (Settings(this).pairing == null) {
            content.addView(text("Connect the app to the hub under Configuration first.", 15f, Palette.muted))
            return
        }
        val r = review ?: return loadError.let { error ->
            if (error != null) add(action("Try again") { load() })
        }
        summary(r)
        content.addView(section("STALE · IDLE OVER ${r.idleDays} DAYS"))
        if (r.staleSessions.isEmpty()) content.addView(text("No stale sessions.", 15f, Palette.muted).apply { setPadding(dp(4), 0, dp(4), 0) })
        r.staleSessions.forEach(::stale)
        if (r.stale > r.staleSessions.size) content.addView(text("${r.stale - r.staleSessions.size} more after these are archived.", 13f, Palette.muted).apply { setPadding(dp(4), dp(8), dp(4), 0) })
        if (r.staleSessions.isNotEmpty()) {
            content.gap(12)
            content.addView(action(if (selected.isEmpty()) "Archive selected" else "Archive selected (${selected.size})") { archive(selected.toList(), false) })
        }
        if (r.activeSessions.isNotEmpty()) {
            content.addView(section("ACTIVE · KEPT"))
            val card = card()
            r.activeSessions.take(ACTIVE_SHOWN).forEach { card.addView(row(it.title, text(it.why, 13f, Palette.muted), null)) }
            if (r.activeSessions.size > ACTIVE_SHOWN) card.addView(text("and ${r.activeSessions.size - ACTIVE_SHOWN} more", 13f, Palette.muted).apply { setPadding(0, dp(4), 0, dp(8)) })
            content.addView(card)
        }
    }

    private fun summary(r: SessionReview) {
        val card = box()
        card.addView(text("SESSIONS", 12f, Palette.muted, bold = true))
        card.gap(4)
        card.addView(text(r.summary(), 18f, bold = true))
        card.gap(6)
        card.addView(text("Active sessions are always kept. Dead ones are closed or failed with nothing open. Archiving keeps their history.", 14f, Palette.muted))
        card.gap(12)
        val buttons = LinearLayout(this)
        buttons.addView(action("Refresh", false) { load() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (r.dead > 0) buttons.addView(action("Archive dead (${r.dead})") { archive(emptyList(), true) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.4f).apply { marginStart = dp(10) })
        card.addView(buttons)
        add(card)
    }

    private fun stale(session: StaleSession) {
        val card = box()
        val check = CheckBox(this).apply {
            text = session.title
            textSize = 16f
            setTextColor(Palette.text)
            buttonTintList = ColorStateList.valueOf(Palette.accent)
            isChecked = session.id in selected
            contentDescription = "Archive ${session.title}"
            setOnCheckedChangeListener { _, on ->
                if (on) selected += session.id else selected -= session.id
                draw()
            }
        }
        card.addView(check)
        card.gap(4)
        card.addView(text(session.description, 14f, Palette.muted).apply { setTextIsSelectable(true) })
        refusals[session.id]?.let { card.addView(text("Not archived: $it", 14f, Palette.amber).apply { setPadding(0, dp(10), 0, 0); setTextIsSelectable(true) }) }
        add(card)
    }

    private companion object {
        const val ACTIVE_SHOWN = 8
    }
}
