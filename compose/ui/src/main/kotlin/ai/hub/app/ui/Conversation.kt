package ai.hub.app.ui

import ai.hub.app.ui.AppState.Companion.SESSIONS
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

/** One session. [id] is null for the coordinator's, whichever that is now. [narrow]: there is little room beside the title. */
@Composable
internal fun SessionScreen(state: AppState, look: Look, id: String?, narrow: Boolean, onBack: (() -> Unit)?, onList: (() -> Unit)?) {
    val shown = state.session?.takeIf { if (id == null) it.row?.coordinator == true else it.session == id }
    val labels = state.labels
    val row = shown?.row
    Column(Modifier.fillMaxSize()) {
        Head(row?.title ?: if (id == null) "Coordinator" else "Session", onBack, onList?.let { show -> @Composable { ListButton(look, "Show the list", show) } }, below = { if (row != null && labels != null) About(state, row, labels) }) {
            ChatSize(look)
            if (row?.busy == true) {
                val stop = { state.act(SESSIONS, "stop") { put("session", row.id) } }
                if (narrow) Act(Icons.stop, "Stop", onClick = stop)
                else OutlinedButton(stop, Modifier.padding(end = 8.dp)) {
                    Icon(Icons.stop, null)
                    Text("Stop")
                }
            }
        }
        val talk = state.talk?.takeIf { it.session == shown?.session }
        if (shown == null || labels == null || row == null && talk == null) return@Column Empty(nothing(state, id))
        Box(Modifier.weight(1f)) { ChatText(look) { Talking(state, shown.session, row, talk, labels, Modifier) } }
        if (talk?.state?.sync != "gone") Composer(state, look, shown.session, row?.modes.orEmpty(), labels)
    }
}

/** The conversation behind it changes at once. */
@Composable
private fun ChatSize(look: Look) = Box {
    var open by remember { mutableStateOf(false) }
    Act(Icons.text, "Chat text size") { open = true }
    DropdownMenu(open, { open = false }) {
        MenuTitle("Chat text size")
        ChatText(look) { Text("Messages look like this.", Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge) }
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Act(Icons.less, "Smaller chat text", look.chatText > Look.CHAT.first) { look.chatText(look.chatText - Look.STEP) }
            Text("${look.chatText} %", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Act(Icons.more, "Larger chat text", look.chatText < Look.CHAT.last) { look.chatText(look.chatText + Look.STEP) }
        }
        TextButton({ look.chatText(null) }, enabled = look.ownChatText) { Text("Same as the app") }
    }
}

/** Why there is no session to show. */
private fun nothing(state: AppState, id: String?): String {
    val connection = state.connection?.state
    return when {
        connection == null || connection == "connecting" -> "Loading"
        connection != "online" -> state.labels?.connection?.get(connection) ?: "Loading"
        id == null && state.sessions?.current == true -> "There is no coordinator on this computer."
        else -> "Loading"
    }
}

@Composable
private fun About(state: AppState, row: Row, labels: Labels) {
    var open by remember(row.id) { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Chip(labels.states[row.state] ?: row.state, Tone.of(row.state))
        Quiet(listOfNotNull(row.model ?: row.provider, row.workspace?.name, row.labels.joinToString(", ").ifEmpty { null }).joinToString("  ·  "))
    }
    row.error?.let { Note(it, Tone.WRONG) }
    if (row.children.isEmpty()) return
    Unfolder("Started by it: ${row.children.size}", open) { open = !open }
    if (open) Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
        for (child in row.children) Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { state.go(sessionPath(child.id)) }.heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Text(child.title, Modifier.weight(1f))
            Chip(labels.states[child.state] ?: child.state, Tone.of(child.state))
        }
    }
}

@Composable
private fun Unfolder(title: String, open: Boolean, onClick: () -> Unit) = TextButton(onClick) {
    Text(title)
    Icon(if (open) Icons.up else Icons.down, if (open) "Hide" else "Show")
}

@Composable
private fun Talking(state: AppState, session: String, row: Row?, talk: Talk?, labels: Labels, modifier: Modifier) {
    val scroll = remember(session) { LazyListState() }
    var atEnd by remember(session) { mutableStateOf(true) }
    val outbox = state.outbox.filter { it.session == session }
    val requests = row?.requests.orEmpty()
    // The end stays in view until the user leaves it. New things alone do not count as leaving.
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress to (scroll.firstVisibleItemIndex == 0) }.collect { (moving, end) -> if (moving || end) atEnd = end }
    }
    LaunchedEffect(talk?.items?.lastOrNull()?.seq, outbox.size, requests.size) { if (atEnd) scroll.scrollToItem(0) }
    Column(modifier) {
        if (talk != null && talk.state.sync != "live") Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Note(sentences(labels.sync[talk.state.sync] ?: talk.state.sync, talk.state.problem?.let { labels.problems[it] }), Tone.of(talk.state.sync))
        }
        Box(Modifier.weight(1f)) {
            // From the end, so that it starts there and new things push the old ones up.
            LazyColumn(
                Modifier.fillMaxSize(), scroll, PaddingValues(horizontal = 16.dp, vertical = 8.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
            ) {
                items(requests.asReversed(), { "request/" + it.id }) { RequestCard(state, session, it) }
                items(outbox.asReversed(), { "out/" + it.id }) { Sent(state, it, labels) }
                items(talk?.items.orEmpty().asReversed(), { it.seq }, { it.kind }) { SaidItem(state, it, labels) }
                if (talk?.state?.older == true) item("older") { Older(state) }
                if (talk?.state?.sync == "live" && talk.items.isEmpty()) item("none") { Quiet("Nothing was said here yet.") }
            }
            if (!atEnd) {
                val scope = rememberCoroutineScope()
                Surface(Modifier.align(Alignment.BottomEnd).padding(12.dp), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.secondaryContainer, shadowElevation = 3.dp) {
                    Act(Icons.down, "Go to the end") { scope.launch { scroll.scrollToItem(0) } }
                }
            }
        }
    }
}

@Composable
private fun Older(state: AppState) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    OutlinedButton({
        busy = true
        scope.launch { state.ask(SESSIONS, "older").problem?.let { state.notice = it.label } }.invokeOnCompletion { busy = false }
    }, enabled = !busy) { Text(if (busy) "Loading" else "Show older messages") }
}

@Composable
private fun SaidItem(state: AppState, item: Item, labels: Labels) {
    when (item.kind) {
        "me" -> Mine { Text(item.text, style = MaterialTheme.typography.bodyLarge) }
        "agent", "message" -> SelectionContainer {
            Column(Modifier.widthIn(max = WIDTH).fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                if (item.kind == "message") Quiet("From ${item.from ?: "another session"}")
                Blocks(item.blocks ?: listOf(Block("text", listOf(Span(item.text))))) { url -> state.act(SESSIONS, "link") { put("url", url) } }
            }
        }
        "thinking" -> Column {
            var open by remember { mutableStateOf(false) }
            Unfolder("Thinking", open) { open = !open }
            if (open) SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic) }
        }
        "tool" -> ToolCall(state, item, labels)
        "todo" -> Column {
            Quiet("Tasks")
            for (todo in item.todo.orEmpty()) Row(Modifier.semantics(mergeDescendants = true) {}) {
                Tick(todo.done)
                Text(todo.text, style = MaterialTheme.typography.bodyLarge)
            }
        }
        "error" -> Note(item.text, Tone.WRONG)
        "compaction" -> Quiet(item.text.ifEmpty { "The earlier talk was shortened." })
        else -> if (item.text.isNotEmpty()) Quiet(item.text)
    }
}

/** So wide that a line can still be read. */
private val WIDTH = 760.dp

@Composable
private fun Mine(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxWidth().padding(start = 40.dp), Alignment.CenterEnd) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        SelectionContainer {
            Column(Modifier.widthIn(max = WIDTH).padding(12.dp), Arrangement.spacedBy(4.dp)) {
                Text("You", style = MaterialTheme.typography.labelMedium)
                content()
            }
        }
    }
}

@Composable
private fun ToolCall(state: AppState, item: Item, labels: Labels) {
    var open by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<String?>(null) }
    val status = item.tool?.status
    if (open) LaunchedEffect(status) {
        val result = state.ask(SESSIONS, "detail") { put("seq", item.seq) }
        detail = result.text ?: result.problem?.label.orEmpty()
    }
    Surface(Modifier.widthIn(max = WIDTH).fillMaxWidth(), RoundedCornerShape(8.dp), MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide the details" else "Show the details", role = Role.Button) { open = !open }
                    .heightIn(min = 44.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(item.tool?.name ?: "Tool", style = MaterialTheme.typography.labelLarge)
                    if (item.text.isNotEmpty()) Text(item.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (status != null) Chip(labels.tools[status] ?: status, Tone.of(status))
            }
            if (open) Box(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(10.dp)) {
                val text = detail
                if (text == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                // Measuring a very long text would hold up the window.
                else SelectionContainer {
                    Text(if (text.length > LONGEST) text.take(LONGEST) + "\n(shortened)" else text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

private const val LONGEST = 40_000

/** A message of the user that the session does not have yet. */
@Composable
private fun Sent(state: AppState, message: Outgoing, labels: Labels) = Mine {
    Text(message.text, style = MaterialTheme.typography.bodyLarge)
    Chip(labels.outgoing[message.state] ?: message.state, when (message.state) {
        "failed", "unknown" -> Tone.WRONG
        "sending" -> Tone.WORK
        else -> Tone.WAIT
    })
    when (message.reason) {
        "turn" -> Quiet("Goes out when the agent has finished its turn.")
        "request" -> Quiet("Goes out when the open request is answered. Sending it now drops that request.")
    }
    message.problem?.let { Quiet(it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (can in message.can) {
            val text = when (can) {
                "release" -> "Send now"
                "resend" -> "Send again"
                "discard" -> "Discard"
                else -> continue
            }
            OutlinedButton({ state.act(SESSIONS, can) { put("message", message.id) } }) { Text(text) }
        }
    }
}

/** What to do with an Enter that reaches the message field. */
enum class Enter {
    /** Sends, or with Shift adds a new line. */
    SEND,

    /** The field gets it, as from an on-screen keyboard. */
    FIELD,

    /** It belongs to the input method. */
    NOTHING,
}

/**
 * Tells what an Enter is for, from the key and from whether the field holds text that an input method is still composing.
 * An app of a system that differs provides its own.
 */
val LocalEnter = staticCompositionLocalOf<(KeyEvent, Boolean) -> Enter> { { _, composing -> if (composing) Enter.NOTHING else Enter.SEND } }

@Composable
private fun Composer(state: AppState, look: Look, session: String, modes: List<String>, labels: Labels) {
    val sending = session in state.sending
    val ready = state.canSend(session)
    val usual = modes.firstOrNull() ?: "now"
    val enter = LocalEnter.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
            Box(Modifier.weight(1f)) { ChatText(look) { OutlinedTextField(
                state.field(session), { state.type(session, it) },
                Modifier.fillMaxWidth().onPreviewKeyEvent {
                    if (it.key != Key.Enter && it.key != Key.NumPadEnter || it.isAltPressed || it.isMetaPressed) return@onPreviewKeyEvent false
                    val value = state.field(session)
                    val does = enter(it, value.composition != null)
                    if (does == Enter.FIELD) return@onPreviewKeyEvent false
                    if (does == Enter.SEND && it.type == KeyEventType.KeyDown) {
                        // The field has no key of its own for a new line with Shift.
                        if (it.isShiftPressed) state.type(session, TextFieldValue(value.text.replaceRange(value.selection.min, value.selection.max, "\n"), TextRange(value.selection.min + 1)))
                        else state.send(session, usual)
                    }
                    true
                },
                // As high as eight lines of the usual size: with large text the conversation needs the room.
                label = { Text("Message") }, maxLines = (8 / LocalDensity.current.fontScale).toInt().coerceIn(2, 8),
            ) } }
            if (modes.size > 1) Box {
                var open by remember { mutableStateOf(false) }
                Act(Icons.up, "Other ways to send", ready) { open = true }
                DropdownMenu(open, { open = false }) {
                    for (mode in modes) DropdownMenuItem({ Text(labels.modes[mode] ?: mode) }, {
                        open = false
                        state.send(session, mode)
                    })
                }
            }
            FilledIconButton({ state.send(session, usual) }, enabled = ready) {
                if (sending) CircularProgressIndicator(Modifier.padding(8.dp).semantics { contentDescription = "Sending" }, strokeWidth = 2.dp)
                else Icon(Icons.send, labels.modes[usual] ?: "Send")
            }
        }
    }
}
