package ai.hub.app.ui

import ai.hub.app.ui.AppState.Companion.DASHBOARD
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

@Composable
internal fun ObjectivesScreen(state: AppState, selected: String?) {
    val list = state.objectives
    Column(Modifier.fillMaxSize()) {
        Head("Dashboard", null) { Reload(state) }
        if (list == null) return@Column Empty("Loading")
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.l, end = Space.l, bottom = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            item("fresh") { Freshness(list) }
            item("filter") { Filters(state, list) }
            if (list.objectives.isEmpty()) item("none") {
                Quiet(
                    when {
                        list.total > 0 -> "No objective fits the filter."
                        list.current -> "There are no objectives."
                        list.problem == null -> "Loading"
                        else -> "Nothing to show yet."
                    },
                )
            }
            items(list.objectives, { "objective/" + it.id }) { ObjectiveCard(it, it.id == selected) { state.go(it.path) } }
            if (list.unlinked.waiting.isNotEmpty()) item("unlinked") { Section(list.unlinked.label) }
            items(list.unlinked.waiting, { "waiting/" + it.id }) { WaitingCard(state, it) }
        }
    }
}

@Composable
private fun Reload(state: AppState) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    if (busy) CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading" }, strokeWidth = 2.dp)
    else Act(Icons.reload, "Read again") {
        busy = true
        // The list says what went wrong.
        scope.launch { state.ask(DASHBOARD, "reload") }.invokeOnCompletion { busy = false }
    }
}

/** What the user has to know before trusting what is below. */
@Composable
internal fun Freshness(fresh: Fresh) {
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s)) {
        val at = fresh.at
        fresh.problem?.let { Note(it.label + if (at != null) " Shown as last known." else "", Tone.WRONG) }
        if (fresh.problem == null && fresh.stale) Note("The home computer has not been heard from lately. What runs may be old.", Tone.WAIT)
        val times = listOfNotNull(at?.let { "As of ${time(it)}" }, fresh.committedAt?.let { "objectives written ${time(it)}" })
        if (times.isNotEmpty()) Quiet(times.joinToString("  ·  "))
    }
}

/** What waits on the user is one tap away, the rest is in a menu. */
@Composable
private fun Filters(state: AppState, list: ObjectiveList) {
    fun filter(who: String?, about: String?) = state.act(DASHBOARD, "filter") {
        put("who", who)
        put("state", about)
    }
    val (who, about) = list.filter
    val chips: @Composable () -> Unit = {
        list.choices.who.find { it.code == YOU }?.let { you -> Choice(who == YOU, you.counted()) { filter(YOU.takeIf { who != YOU }, about) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterMenu(list, Modifier.weight(1f, fill = false), ::filter)
            if (who != null || about != null) Act(Icons.close, "Clear the filter") { filter(null, null) }
        }
    }
    Column {
        // Larger text gets a second row, where one row would cut off the names.
        if (LocalDensity.current.fontScale < 1.5f) Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) { chips() }
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), itemVerticalAlignment = Alignment.CenterVertically) { chips() }
        if (who != null || about != null) Quiet("${list.objectives.size} of ${list.total} objectives")
    }
}

/** The other choices. The chip has the name of one that is on, or how many are; a screen reader hears all names. */
@Composable
private fun FilterMenu(list: ObjectiveList, modifier: Modifier, filter: (who: String?, about: String?) -> Unit) = Box(modifier) {
    val (who, about) = list.filter
    val others = list.choices.who.filter { it.code != YOU }
    val states = list.choices.state.filter { it.count > 0 || it.code == about }
    val names = listOfNotNull(others.find { it.code == who }, states.find { it.code == about }).map { it.label }
    var open by remember { mutableStateOf(false) }
    FilterChip(
        names.isNotEmpty(), { open = true }, { Text(if (names.size > 1) "Filter (${names.size})" else names.firstOrNull() ?: "Filter", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        Modifier.semantics {
            role = Role.DropdownList
            contentDescription = if (names.isEmpty()) "Filter" else "Filter: " + names.joinToString(", ")
        },
        trailingIcon = { Icon(Icons.down, null) },
    )
    DropdownMenu(open, { open = false }) {
        MenuTitle("Who has to act")
        for (choice in others) Option(choice.counted(), choice.code == who) { filter(choice.code.takeIf { it != who }, about) }
        MenuTitle("State")
        for (choice in states) Option(choice.counted(), choice.code == about) { filter(who, choice.code.takeIf { it != about }) }
    }
}

private const val YOU = "you"

private fun ObjectiveList.Choice.counted() = "$label ($count)"

@Composable
private fun Choice(selected: Boolean, text: String, onClick: () -> Unit) = FilterChip(selected, onClick, { Text(text) }, leadingIcon = if (selected) { { Icon(Icons.check, null) } } else null)

@Composable
private fun ObjectiveCard(objective: Objective, selected: Boolean, onClick: () -> Unit) = Panel(onClick, selected) {
    Text(objective.title, style = MaterialTheme.typography.titleMedium)
    Statuses(objective)
    objective.next?.let { Text("Next: $it", style = MaterialTheme.typography.bodyMedium) }
    for (waiting in objective.waiting.take(3)) Text("${waiting.kind.label}: ${waiting.reason}", style = MaterialTheme.typography.bodyMedium)
    if (objective.waiting.size > 3) Quiet("and ${objective.waiting.size - 3} more")
}

@Composable
private fun Statuses(objective: Objective) = FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    if (objective.who.code != "none") Chip(objective.who)
    // In its own colour only when nobody has to act: otherwise the first one is what counts.
    if (objective.who.code == "none") Chip(objective.state) else Chip(objective.state.label, Tone.QUIET)
}

/** One thing that waits for the user. */
@Composable
private fun WaitingCard(state: AppState, waiting: Waiting) = Panel {
    val scope = rememberCoroutineScope()
    var answer by remember(waiting.id) { mutableStateOf<String?>(null) }
    Chip(waiting.kind)
    Text(waiting.reason, style = MaterialTheme.typography.bodyLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Button({
            answer = null
            scope.launch {
                val problem = state.ask(DASHBOARD, "review") { put("item", waiting.id) }.problem ?: return@launch
                answer = if (problem.code == "unavailable") ELSEWHERE else problem.label
            }
        }) { Text("Review") }
        waiting.session?.let { path -> OutlinedButton({ state.go(path) }) { Text("Open the session") } }
    }
    answer?.let { Note(it, Tone.WAIT) }
}

@Composable
internal fun ObjectiveScreen(state: AppState, id: String, onBack: (() -> Unit)?) {
    val shown = state.objective?.takeIf { it.id == id }
    val objective = shown?.objective
    Column(Modifier.fillMaxSize()) {
        Head(objective?.title ?: "Objective", onBack) { Reload(state) }
        if (objective == null) return@Column Empty(
            when {
                shown == null || !shown.current && shown.problem == null -> "Loading"
                shown.current -> "This objective is no longer there."
                else -> shown.problem?.label.orEmpty()
            },
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.l, end = Space.l, bottom = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            item("fresh") { Freshness(shown) }
            item("state") { Statuses(objective) }
            objective.next?.let { next ->
                item("next") {
                    Section("Next step")
                    Text(next, style = MaterialTheme.typography.bodyLarge)
                }
            }
            if (objective.waiting.isNotEmpty()) item("you") { Section("Waiting on you") }
            items(objective.waiting, { "waiting/" + it.id }) { WaitingCard(state, it) }
            if (objective.outside.isNotEmpty()) item("outside") { Section("Waiting on something else") }
            items(objective.outside, { "outside/" + it.id }) {
                Panel {
                    Text(it.reason, style = MaterialTheme.typography.bodyLarge)
                    it.session?.let { path -> OutlinedButton({ state.go(path) }) { Text("Open the session") } }
                }
            }
            item("main") {
                Section("Main agent", Modifier.padding(bottom = Space.s))
                MainAgent(objective.main) { state.go(it) }
            }
            if (objective.sessions.isNotEmpty()) item("sessions") { Section("Sessions") }
            items(objective.sessions, { "session/" + it.path }) { session ->
                Panel({ state.go(session.path) }) {
                    Text(session.title, style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), itemVerticalAlignment = Alignment.CenterVertically) {
                        Chip(session.state)
                        session.activeAt?.let { Quiet(time(it)) }
                    }
                    session.children.takeIf { it.total > 0 }?.let { Quiet("${agents(it.total)} started by it, ${it.running} running") }
                }
            }
            item("coordinator") {
                Button({ state.go(objective.coordinator) }) { Text("Write to the coordinator") }
                Quiet(objective.folder)
            }
        }
    }
}

private fun agents(count: Int) = if (count == 1) "1 agent" else "$count agents"

@Composable
private fun MainAgent(main: Objective.Main?, go: (String) -> Unit) {
    if (main == null) return Quiet("There is no single one for this objective.")
    val path = main.path
    Panel(path?.let { { go(it) } }) {
        main.title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        Chip(main.state)
        main.why?.let { Text(it.label, style = MaterialTheme.typography.bodyMedium) }
        if (!main.checked) Quiet("AI Hub could not check whether it is still there.")
    }
}
