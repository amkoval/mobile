package ai.hub.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

/** How the sessions of a list are, for the page that is there before one is chosen. Each one counts once. */
internal class Overview(list: SessionList.View) {
    private val order = list.groups.find { it.kind == "waiting" }?.sessions.orEmpty()
    val waiting = list.rows.filter { it.waiting }.sortedBy { order.indexOf(it.id) }
    private val others = list.rows.filter { !it.waiting }.groupBy { it.state }
    val failed = others["failed"].orEmpty()
    val working = others["running"].orEmpty()

    /** What the groups do not show is told too, and "done" only of what is. */
    val rest: String
        get() {
            val unseen = others["attention"].orEmpty().size
            return listOfNotNull(
                when (working.size) {
                    0 -> "No session is working."
                    1 -> "1 session is working."
                    else -> "${working.size} sessions are working."
                },
                if (failed.isEmpty()) null else "${failed.size} failed.",
                if (unseen == 0) null else if (unseen == 1) "1 is finished and not seen yet." else "$unseen are finished and not seen yet.",
                "Everything else is done.".takeIf { "done" in others && (others.keys - setOf("failed", "running", "attention", "done")).isEmpty() },
            ).joinToString(" ")
        }
}

internal fun wait(count: Int) = when (count) {
    0 -> "Nothing waits for you"
    1 -> "1 thing waits for you"
    else -> "$count things wait for you"
}

/** Names what it counts, since the number at the dashboard counts more than sessions. */
private fun sessionsWait(count: Int) = when (count) {
    0 -> "No session waits for you"
    1 -> "1 session waits for you"
    else -> "$count sessions wait for you"
}

/** The rows are only a part of the sessions. */
internal val SessionList.Options.narrows get() = !text.isNullOrBlank() || !labels.isNullOrEmpty() || !states.isNullOrEmpty() || !workspaces.isNullOrEmpty()

/** Beside the list while no session is open. [onList]: opens the list, when that is closed. */
@Composable
internal fun StartScreen(state: AppState, look: Look, onList: (() -> Unit)?) {
    val list = state.sessions
    val labels = state.labels
    val button: (@Composable () -> Unit)? = onList?.let { show -> @Composable { ListButton(look, "Show the list", show) } }
    // The list says why there is nothing.
    if (list == null || labels == null || list.view.total == 0) return Page({ if (button != null) Head("Sessions", null, button) }, "No session to show yet.")
    val now = remember(list) { Overview(list.view) }
    Page({
        Head(sessionsWait(now.waiting.size), null, button, style = headline(), below = {
            Quiet(now.rest)
            if (list.view.options.narrows) Quiet("Counted are only the sessions that fit the search or the filter.")
            if (!list.current) Quiet("As last known.")
        })
    }) {
        fun group(title: String, rows: List<Row>) {
            if (rows.isEmpty()) return
            item(title) { Section(title) }
            items(rows, { "$title/${it.id}" }) { row ->
                val asked = row.requests.firstOrNull()
                val what = asked?.let { if (it.asks) it.questions.first().text else it.title }
                val about = row.about(labels)
                Tile(Tone.of(if (row.waiting) "waiting" else row.state), row.title, AnnotatedString(if (what != null) "$about: $what" else listOfNotNull(about, row.workspace?.name).joinToString(" · ")), MaterialTheme.colorScheme.surfaceContainer) { state.go(sessionPath(row.id)) }
            }
        }
        group("Waiting for you", now.waiting)
        group("Failed", now.failed)
        group("Working now", now.working)
    }
}

/** With large text it would take the page. */
@Composable
internal fun headline() = if (LocalDensity.current.fontScale < 1.5f) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge

/** A screen to read: its [head] and what scrolls under it stay in the middle, one above the other. [empty]: instead of the content. */
@Composable
internal fun Page(head: @Composable () -> Unit, empty: String? = null, content: LazyListScope.() -> Unit = {}) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val side = ((maxWidth - Size.reading) / 2 - Space.l).coerceAtLeast(0.dp)
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(start = side, end = side, top = if (side > 0.dp) Space.l else 0.dp)) { head() }
        if (empty != null) Empty(empty)
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side + Space.l, end = side + Space.l, bottom = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.s), content = content)
    }
}

/** One thing to open. What waits for the user stands out. [selected] null: it is not one of a choice. */
@Composable
internal fun Tile(tone: Tone, title: String, about: AnnotatedString, back: Color, selected: Boolean? = null, onClick: () -> Unit) {
    val colours = MaterialTheme.colorScheme
    val paint = tone.paint(colours)
    val chosen = selected == true
    val due = tone == Tone.YOU
    Surface(
        onClick, Modifier.fillMaxWidth().semantics {
            role = Role.Button
            if (selected != null) this.selected = selected
        },
        shape = Corner.card, color = if (chosen) colours.primaryContainer else if (due) paint.back else back, contentColor = if (chosen) colours.onPrimaryContainer else colours.onSurface,
        border = BorderStroke(1.dp, if (chosen) colours.primary else if (due) paint.mark else colours.outlineVariant),
    ) {
        Row(Modifier.padding(horizontal = Space.l, vertical = Space.m), Arrangement.spacedBy(Space.m)) {
            Dot(tone, MaterialTheme.typography.titleMedium)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(about, color = if (chosen) colours.onPrimaryContainer else if (due) paint.text else colours.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (due) Icon(Icons.open, null, Modifier.align(Alignment.CenterVertically))
        }
    }
}

/**
 * The core reads the dashboard only while it is in front, but its number is always in view: it is read again when a
 * request of a session came or was answered. What only the hub knows shows when the dashboard is opened.
 */
@Composable
internal fun FreshNumber(state: AppState) {
    val open = state.sessions?.takeIf { it.current && !it.view.options.narrows }?.view?.rows?.flatMap { row -> row.requests.map { row.id + "/" + it.id } }?.toSet()
    var known by remember(state) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(open) {
        val never = state.objectives == null
        if (open == null || open == known && !never) return@LaunchedEffect
        if ((never || known != null) && state.shell?.module != AppState.DASHBOARD) {
            // The hub hears of it a little later. The dashboard says what went wrong.
            delay(3.seconds)
            known = open
            state.ask(AppState.DASHBOARD, "reload")
        } else known = open
    }
}
