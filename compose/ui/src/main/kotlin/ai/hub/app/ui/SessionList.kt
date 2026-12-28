package ai.hub.app.ui

import ai.hub.app.ui.AppState.Companion.SESSIONS
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
            if (onHide != null) Act(Icons.list, "Hide the list", onClick = onHide)
        }
        if (list == null || labels == null) return@Column Empty(if (state.connection?.state == "off") "Connect a computer to see its sessions." else "Loading")
        val options = list.view.options
        Search(options.text.orEmpty()) { view(options.copy(text = it.ifEmpty { null })) }
        val rows = remember(list) { list.view.rows.associateBy { it.id } }
        LazyColumn(Modifier.fillMaxSize(), look.listPlace, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    SessionRow(it, labels, it.id == selected) {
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip(text, Tone.of(connection.state))
            connection.host?.name?.let { Quiet(it) }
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
    OutlinedTextField(
        typed, ::change, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        label = { Text("Search sessions") }, leadingIcon = { Icon(Icons.search, null) }, singleLine = true,
        trailingIcon = if (typed.isEmpty()) null else { { Act(Icons.close, "Clear the search") { change("") } } },
    )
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
internal fun MenuTitle(text: String) = Section(text, Modifier.padding(horizontal = 12.dp))

@Composable
internal fun Option(label: String, chosen: Boolean, onClick: () -> Unit) = DropdownMenuItem(
    { Text(label) }, onClick, Modifier.semantics { stateDescription = if (chosen) "On" else "Off" }, trailingIcon = if (chosen) { { Icon(Icons.check, null) } } else null,
)

@Composable
private fun GroupHead(group: SessionList.Group, labels: Labels, onClick: () -> Unit) {
    val title = (if (group.kind == "state") labels.states[group.title] else group.title) ?: labels.groups[group.kind] ?: group.kind
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).semantics(mergeDescendants = true) {
            heading()
            stateDescription = if (group.folded) "Closed" else "Open"
        },
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(if (group.folded) Icons.open else Icons.down, null)
        Text("$title (${group.sessions.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (group.waiting > 0 && group.kind != "waiting") Chip("${group.waiting} waiting", Tone.YOU)
    }
}

@Composable
private fun SessionRow(row: Row, labels: Labels, selected: Boolean, onClick: () -> Unit) = Panel(onClick, selected) {
    Text(row.title, style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Chip(labels.states[row.state] ?: row.state, Tone.of(row.state))
        if (row.draft) Chip("Draft", Tone.WAIT)
        Quiet(listOfNotNull(time(row.activeAt), row.workspace?.name).joinToString("  ·  "))
    }
    val more = listOfNotNull(row.labels.joinToString(", ").ifEmpty { null }, row.children.size.takeIf { it > 0 }?.let { "$it started by it" })
    if (more.isNotEmpty()) Quiet(more.joinToString("  ·  "))
}
