package ai.hub.app.ui

import ai.hub.app.ui.AppState.Companion.SESSIONS
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/** [onHide] null: it cannot be closed, because nothing else is there. [onChosen]: also for the session that is open already. */
@Composable
internal fun SessionsScreen(state: AppState, look: Look, selected: String?, onConnections: () -> Unit, onHide: (() -> Unit)?, onChosen: () -> Unit) {
    val list = state.sessions
    val labels = state.labels
    fun view(options: SessionList.Options) = state.act(SESSIONS, "view") { put("view", Wire.encodeToJsonElement(options)) }
    Column(Modifier.fillMaxSize()) {
        Head("Sessions", null, below = { ConnectionLine(state, onConnections) }) {
            if (list != null && labels != null) OptionsMenu(list.view.options, labels, ::view)
            if (onHide != null) ListButton(look, "Hide the list", onHide)
        }
        if (list == null || labels == null) return@Column Empty(if (state.connection?.state == "off") "Connect a computer to see its sessions." else "Loading")
        val options = list.view.options
        Search(options.text.orEmpty()) { view(options.copy(text = it.ifEmpty { null })) }
        val rows = remember(list) { list.view.rows.associateBy { it.id } }
        LazyColumn(Modifier.fillMaxSize(), look.listPlace, contentPadding = PaddingValues(start = Space.m, end = Space.m, bottom = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (!list.current && rows.isNotEmpty()) item("old") { Quiet("As last known.") }
            if (rows.isEmpty()) item("none") {
                Quiet(if (list.view.total > 0) "No session fits the search or the filter." else if (list.current) "There are no sessions." else "Nothing to show yet.")
            }
            for (group in list.view.groups) {
                item("group/" + group.key) {
                    val folded = options.folded.orEmpty()
                    GroupHead(group, labels) { view(options.copy(folded = if (group.folded) folded - group.key else folded + group.key)) }
                }
                // A session is in the group of each of its labels.
                if (!group.folded) items(group.sessions.mapNotNull(rows::get), { group.key + "/" + it.id }) {
                    SessionRow(it, labels, it.id == selected, withLabels = (options.groupBy ?: "label") != "label") {
                        state.go(sessionPath(it.id))
                        onChosen()
                    }
                }
            }
        }
    }
}

/** By the route `sessions/:session`. */
internal fun sessionPath(id: String) = "sessions/" + id.encodeToByteArray().joinToString("") {
    val letter = it.toInt().toChar()
    if (letter in 'a'..'z' || letter in 'A'..'Z' || letter in '0'..'9' || letter in "-_.~") letter.toString()
    else "%" + (it.toInt() and 0xff).toString(16).uppercase().padStart(2, '0')
}

@Composable
private fun ConnectionLine(state: AppState, onConnections: () -> Unit) {
    val connection = state.connection ?: return
    val labels = state.labels ?: return
    val text = labels.connection[connection.state] ?: connection.state
    if (connection.state == "online" || connection.state == "connecting") {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
            Dot(Tone.of(connection.state), MaterialTheme.typography.bodySmall)
            val name = connection.host?.name
            Quiet(if (name == null) text else if (connection.state == "online") "$text to $name" else "$text · $name")
        }
        return
    }
    // "Not connected" already says it.
    val problem = connection.problem?.takeIf { it != "not_connected" }?.let { labels.problems[it] }
    Note(sentences(text, problem), Tone.of(connection.state), "Connections", onConnections)
}

@Composable
private fun Search(text: String, onChange: (String) -> Unit) {
    var typed by rememberSaveable { mutableStateOf(text) }
    fun change(to: String) {
        typed = to
        onChange(to)
    }
    var focused by remember { mutableStateOf(false) }
    val colours = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    Framed(focused, Modifier.padding(start = Space.m, end = Space.m, bottom = Space.s)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.search, null, Modifier.padding(start = Space.m, end = Space.s), colours.onSurfaceVariant)
            BasicTextField(
                typed, ::change, Modifier.weight(1f).named("Search sessions").onFocusChanged { focused = it.isFocused },
                singleLine = true, textStyle = style.copy(color = colours.onSurface), cursorBrush = SolidColor(colours.primary),
                decorationBox = { field -> Inside("Search sessions", typed.isEmpty(), style, Modifier.padding(end = Space.m), field) },
            )
            if (typed.isNotEmpty()) Act(Icons.close, "Clear the search") { change("") }
        }
    }
}

@Composable
private fun OptionsMenu(options: SessionList.Options, labels: Labels, onChange: (SessionList.Options) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    Act(Icons.options, "Group, sort and filter") { open = true }
    DropdownMenu(open, { open = false }) {
        MenuTitle("Group by")
        for ((code, label) in labels.groupBy) Option(label, code == (options.groupBy ?: "label")) { onChange(options.copy(groupBy = code)) }
        MenuTitle("Sort by")
        for ((code, label) in labels.sort) Option(label, code == (options.sort ?: "activity")) { onChange(options.copy(sort = code)) }
        MenuTitle("Show only")
        val states = options.states.orEmpty()
        for ((code, label) in labels.states) Option(label, code in states) { onChange(options.copy(states = (if (code in states) states - code else states + code).ifEmpty { null })) }
    }
}

@Composable
internal fun MenuTitle(text: String) = Section(text, Modifier.padding(horizontal = Space.m))

@Composable
internal fun Option(label: String, chosen: Boolean, onClick: () -> Unit) = DropdownMenuItem(
    { Text(label) }, onClick, Modifier.semantics { stateDescription = if (chosen) "On" else "Off" }, trailingIcon = if (chosen) { { Icon(Icons.check, null) } } else null,
)

@Composable
private fun GroupHead(group: SessionList.Group, labels: Labels, onClick: () -> Unit) {
    val title = (if (group.kind == "state") labels.states[group.title] else group.title) ?: labels.groups[group.kind] ?: group.kind
    Row(
        Modifier.fillMaxWidth().clip(Corner.row).clickable(role = Role.Button, onClick = onClick).heightIn(min = Size.target).padding(horizontal = Space.s).semantics(mergeDescendants = true) {
            heading()
            stateDescription = if (group.folded) "Closed" else "Open"
        },
        Arrangement.spacedBy(Space.s), Alignment.CenterVertically,
    ) {
        val quiet = MaterialTheme.colorScheme.onSurfaceVariant
        val style = MaterialTheme.typography.titleSmall
        Icon(if (group.folded) Icons.open else Icons.down, null, Modifier.size(18.dp), quiet)
        Text(title, Modifier.weight(1f), quiet, style = style)
        // Open, its rows tell it.
        if (group.folded && group.waiting > 0 && group.kind != "waiting") Chip("${group.waiting} waiting", Tone.YOU)
        val size = group.sessions.size
        Text("$size", Modifier.clearAndSetSemantics { text = AnnotatedString(if (size == 1) "1 session" else "$size sessions") }, quiet, style = style)
    }
}

/** What it waits for says more than that it waits. */
internal fun Row.about(labels: Labels) = when (requests.firstOrNull()?.asks.takeIf { state == "needs_input" }) {
    null -> labels.states[state] ?: state
    true -> "Question"
    false -> "Permission"
}

/** [withLabels]: no heading above it tells them. */
@Composable
private fun SessionRow(row: Row, labels: Labels, selected: Boolean, withLabels: Boolean, onClick: () -> Unit) {
    val colours = MaterialTheme.colorScheme
    val tone = Tone.of(row.state)
    val back = if (selected) colours.primaryContainer else if (row.waiting) Tone.YOU.paint(colours).back else Color.Transparent
    val title = MaterialTheme.typography.titleMedium
    Row(
        Modifier.fillMaxWidth().clip(Corner.row).background(back).clickable(role = Role.Button, onClick = onClick).semantics { this.selected = selected }
            .heightIn(min = Size.target).padding(horizontal = Space.m, vertical = Space.s),
        Arrangement.spacedBy(Space.s),
    ) {
        Dot(tone, title)
        Column(Modifier.weight(1f)) {
            Text(row.title, color = if (selected) colours.onPrimaryContainer else colours.onSurface, style = title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val about = buildAnnotatedString {
                fun strong(text: String, by: Tone) = withStyle(SpanStyle(by.paint(colours).text, fontWeight = FontWeight.SemiBold)) { append(text) }
                if (tone == Tone.WRONG) strong(row.about(labels), tone) else append(row.about(labels))
                if (row.draft) {
                    append(" · ")
                    strong("Draft", Tone.WAIT)
                }
                for (part in listOfNotNull(row.workspace?.name, time(row.activeAt), row.labels.joinToString(", ").takeIf { withLabels && it.isNotEmpty() }, row.children.size.takeIf { it > 0 }?.let { "$it started by it" })) append(" · $part")
            }
            Text(about, color = if (selected) colours.onPrimaryContainer else colours.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
