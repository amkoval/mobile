package ai.hub.app.ui

import ai.hub.app.ui.AppState.Companion.SESSIONS
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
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
        val about = if (row != null && labels != null) about(row, labels, Tone.of(row.state).paint(MaterialTheme.colorScheme).text) else null
        Head(row?.title ?: if (id == null) "Coordinator" else "Session", onBack, onList?.let { show -> @Composable { ListButton(look, "Show the list", show) } }, about, narrow, below = { if (row != null && labels != null) Below(state, row, labels) }) {
            ChatSize(look)
            if (row?.busy == true) {
                val stop = { state.act(SESSIONS, "stop") { put("session", row.id) } }
                if (narrow) Act(Icons.stop, "Stop", onClick = stop)
                else Outlined(stop, Modifier.padding(end = Space.s)) {
                    Icon(Icons.stop, null)
                    Text("Stop")
                }
            }
        }
        HorizontalDivider()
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
        ChatText(look) { Text("Messages look like this.", Modifier.padding(horizontal = Space.m, vertical = Space.s), style = MaterialTheme.typography.bodyLarge) }
        Row(Modifier.padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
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

/** How it is, in the colour of its state, and where it runs. */
private fun about(row: Row, labels: Labels, colour: Color) = buildAnnotatedString {
    withStyle(SpanStyle(colour, fontWeight = FontWeight.SemiBold)) { append(labels.states[row.state] ?: row.state) }
    for (part in listOfNotNull(row.model ?: row.provider, row.workspace?.name)) append(" · $part")
}

@Composable
private fun Below(state: AppState, row: Row, labels: Labels) {
    var open by remember(row.id) { mutableStateOf(false) }
    row.error?.let { Note(it, Tone.WRONG) }
    if (row.children.isEmpty()) return
    Unfolder("Started by it: ${row.children.size}", open) { open = !open }
    if (open) Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
        for (child in row.children) Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { state.go(sessionPath(child.id)) }.heightIn(min = Size.target), Arrangement.spacedBy(Space.s), Alignment.CenterVertically,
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
    val unfolded = remember(session) { mutableStateListOf<Int>() }
    val entries = remember(talk?.items) { folded(talk?.items.orEmpty()) }
    fun fold(steps: Entry.Steps) {
        val shown = scroll.layoutInfo.visibleItemsInfo.find { it.key == steps.key }
        val opens = steps.first !in unfolded
        if (opens) unfolded += steps.first else unfolded -= steps.first
        if (shown == null) return
        // The list is laid out from its end: its line stays where it was, or goes up to make room for what unfolds under it.
        val height = scroll.layoutInfo.viewportSize.height
        if (opens) scroll.requestScrollToItem(shown.index + steps.items.size, -maxOf(shown.offset, height / 2))
        else scroll.requestScrollToItem((shown.index - steps.items.size).coerceAtLeast(0), -shown.offset)
    }
    // Unfolding can lead away from the end without a scroll of the user.
    LaunchedEffect(unfolded.size) {
        withFrameNanos {}
        atEnd = scroll.firstVisibleItemIndex == 0
    }
    val outbox = state.outbox.filter { it.session == session }
    val requests = row?.requests.orEmpty()
    // The end stays in view until the user leaves it. New things alone do not count as leaving.
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress to (scroll.firstVisibleItemIndex == 0) }.collect { (moving, end) -> if (moving || end) atEnd = end }
    }
    // Only asked for: this can run while the window is measured, where scrollToItem fails since it measures at once.
    LaunchedEffect(talk?.items?.lastOrNull()?.seq, outbox.size, requests.size) { if (atEnd) scroll.requestScrollToItem(0) }
    Column(modifier) {
        if (talk != null && talk.state.sync != "live") Column(Modifier.padding(horizontal = Space.l, vertical = Space.xs)) {
            Note(sentences(labels.sync[talk.state.sync] ?: talk.state.sync, talk.state.problem?.let { labels.problems[it] }), Tone.of(talk.state.sync))
        }
        Box(Modifier.weight(1f).fadesAbove(MaterialTheme.colorScheme.surface) { scroll.canScrollForward }) {
            // From the end, so that it starts there and new things push the old ones up.
            LazyColumn(
                Modifier.fillMaxSize(), scroll, PaddingValues(horizontal = Space.l, vertical = Space.s), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.Bottom), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(requests.asReversed(), { "request/" + it.id }) { RequestCard(state, session, it) }
                items(outbox.asReversed(), { "out/" + it.id }) { Reading { Sent(state, it, labels) } }
                for (entry in entries.asReversed()) when (entry) {
                    is Entry.One -> item(entry.item.seq, entry.item.kind) { Reading { SaidItem(state, entry.item, labels) } }
                    is Entry.Steps -> {
                        val open = entry.first in unfolded
                        if (open) items(entry.items.asReversed(), { it.seq }, { it.kind }) { Reading(Modifier.padding(start = Space.xl)) { SaidItem(state, it, labels) } }
                        item(entry.key, "steps") { Reading { StepsLine(entry, open, labels) { fold(entry) } } }
                    }
                }
                if (talk?.state?.older == true) item("older") { Older(state) }
                if (talk?.state?.sync == "live" && talk.items.isEmpty()) item("none") { Quiet("Nothing was said here yet.") }
            }
            if (!atEnd) {
                val scope = rememberCoroutineScope()
                Surface(Modifier.align(Alignment.BottomEnd).padding(Space.m), Corner.field, MaterialTheme.colorScheme.secondaryContainer, shadowElevation = 3.dp) {
                    Act(Icons.down, "Go to the end") { scope.launch { scroll.scrollToItem(0) } }
                }
            }
        }
    }
}

/** In the middle, and not wider than can be read well. */
@Composable
private fun Reading(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) = Box(Modifier.widthIn(max = Size.reading).fillMaxWidth().then(modifier), content = content)

/** What the conversation shows: one thing that was said, or all the agent did between two of them. */
internal sealed interface Entry {
    data class One(val item: Item) : Entry

    data class Steps(val items: List<Item>) : Entry {
        /** Stays the same while more steps follow. */
        val first get() = items.first().seq
        val key get() = "steps/$first"
    }
}

internal fun folded(items: List<Item>): List<Entry> = buildList {
    val steps = mutableListOf<Item>()
    fun end() {
        if (steps.isNotEmpty()) add(Entry.Steps(steps.toList()))
        steps.clear()
    }
    for (item in items) {
        if (item.kind == "tool" || item.kind == "thinking") {
            steps += item
            continue
        }
        end()
        add(Entry.One(item))
    }
    end()
}

/** One line for all the steps. What failed or still runs is told on it, also when there is no room for the rest. */
@Composable
private fun StepsLine(steps: Entry.Steps, open: Boolean, labels: Labels, onClick: () -> Unit) {
    val tools = steps.items.filter { it.kind == "tool" }
    val last = tools.lastOrNull()?.let { it.text.lineSequence().first().ifBlank { it.tool?.name ?: "Tool" } }
    val count = if (tools.size == 1) "1 step" else "${tools.size} steps"
    val failed = tools.count { it.tool?.status == "failed" }
    val colours = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall
    Row(
        Modifier.fillMaxWidth().clip(Corner.row).clickable(onClickLabel = if (open) "Hide the steps" else "Show the steps", role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (open) "Unfolded" else "Folded" }.heightIn(min = Size.target),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (open) Icons.down else Icons.open, null, Modifier.padding(end = Space.s), colours.onSurfaceVariant)
        Text(if (last == null) "Thinking" else "$count: $last", Modifier.weight(1f, fill = false), colours.onSurfaceVariant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        @Composable
        fun Told(text: String, tone: Tone) = Text(" · $text", color = tone.paint(colours).text, style = style, fontWeight = FontWeight.SemiBold)
        if (failed > 0) Told("$failed ${(labels.tools["failed"] ?: "failed").lowercase()}", Tone.WRONG)
        if (tools.any { it.tool?.status == "running" }) Told(labels.tools["running"] ?: "Running", Tone.WORK)
    }
}

@Composable
private fun Older(state: AppState) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Outlined({
        busy = true
        scope.launch { state.ask(SESSIONS, "older").problem?.let { state.notice = it.label } }.invokeOnCompletion { busy = false }
    }, enabled = !busy) { Text(if (busy) "Loading" else "Show older messages") }
}

@Composable
private fun SaidItem(state: AppState, item: Item, labels: Labels) {
    when (item.kind) {
        "me" -> Mine { Text(item.text, style = MaterialTheme.typography.bodyLarge) }
        "agent", "message" -> SelectionContainer {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.xs)) {
                if (item.kind == "message") Quiet("From ${item.from ?: "another session"}")
                Blocks(item.blocks ?: listOf(Block("text", listOf(Span(item.text))))) { url -> state.act(SESSIONS, "link") { put("url", url) } }
            }
        }
        "thinking" -> SelectionContainer { Text(item.text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic) }
        "tool" -> ToolCall(state, item, labels)
        "todo" -> Surface(Modifier.fillMaxWidth(), Corner.card, MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(Space.l), Arrangement.spacedBy(Space.xs)) {
                val todos = item.todo.orEmpty()
                Quiet("Tasks · ${todos.count { it.done }} of ${todos.size} done")
                for (todo in todos) Row(Modifier.semantics(mergeDescendants = true) {}) {
                    Tick(todo.done)
                    Text(todo.text, color = if (todo.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        "error" -> Note(item.text, Tone.WRONG)
        "compaction" -> Quiet(item.text.ifEmpty { "The earlier talk was shortened." })
        else -> if (item.text.isNotEmpty()) Quiet(item.text)
    }
}

/** The side and the colour tell whose it is; a screen reader hears it. */
@Composable
private fun Mine(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxWidth(), Alignment.CenterEnd) {
    Box(Modifier.fillMaxWidth(0.85f), Alignment.CenterEnd) {
        Surface(Modifier.semantics { contentDescription = "You" }, Corner.mine, MaterialTheme.colorScheme.primaryContainer) {
            SelectionContainer { Column(Modifier.padding(horizontal = Space.l, vertical = Space.m), Arrangement.spacedBy(Space.xs), content = content) }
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
    Surface(Modifier.fillMaxWidth(), Corner.row, MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide the details" else "Show the details", role = Role.Button) { open = !open }
                    .heightIn(min = Size.target).padding(horizontal = Space.m, vertical = Space.s),
                Arrangement.spacedBy(Space.s), Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(item.tool?.name ?: "Tool", style = MaterialTheme.typography.labelLarge)
                    if (item.text.isNotEmpty()) Text(item.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (status != null) Chip(labels.tools[status] ?: status, Tone.of(status))
            }
            if (open) Box(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(Space.m)) {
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
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        for (can in message.can) {
            val text = when (can) {
                "release" -> "Send now"
                "resend" -> "Send again"
                "discard" -> "Discard"
                else -> continue
            }
            Outlined({ state.act(SESSIONS, can) { put("message", message.id) } }) { Text(text) }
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
    var focused by remember { mutableStateOf(false) }
    val colours = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), Alignment.Center) { Framed(focused, Modifier.widthIn(max = Size.reading)) {
        Row(Modifier.fillMaxWidth().padding(Space.xs), Arrangement.spacedBy(Space.xs), Alignment.Bottom) {
            Box(Modifier.weight(1f)) { ChatText(look) { BasicTextField(
                state.field(session), { state.type(session, it) },
                Modifier.fillMaxWidth().named("Message").onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent {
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
                maxLines = (8 / LocalDensity.current.fontScale).toInt().coerceIn(2, 8),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colours.onSurface), cursorBrush = SolidColor(colours.primary),
                decorationBox = { field ->
                    Inside("Message", state.field(session).text.isEmpty(), MaterialTheme.typography.bodyLarge, Modifier.padding(start = Space.l, top = Space.m, bottom = Space.m), field)
                },
            ) } }
            if (state.canDictate) {
                val now = state.dictation
                val paint = Tone.WORK.paint(colours)
                // One button for both, so that it keeps the focus of the keyboard.
                FilledIconButton(
                    { if (now == null) state.dictate(session) else state.stopDictation() }, enabled = now == null || now.session == session,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (now == null) Color.Transparent else paint.back, contentColor = if (now == null) colours.onSurfaceVariant else paint.text, disabledContainerColor = Color.Transparent,
                    ),
                ) { if (now?.session == session) Icon(Icons.stop, "Stop dictating and write") else Icon(Icons.microphone, "Dictate") }
            }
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
                if (sending) CircularProgressIndicator(Modifier.padding(Space.s).semantics { contentDescription = "Sending" }, strokeWidth = 2.dp)
                else Icon(Icons.send, labels.modes[usual] ?: "Send")
            }
        }
    } }
}
