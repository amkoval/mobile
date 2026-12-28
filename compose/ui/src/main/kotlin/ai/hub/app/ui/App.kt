package ai.hub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The window of the app, inside an [AiHubTheme]. In a narrow one a screen fills it; in a wide one the list of the module
 * stands beside what was opened. [onConnections] opens the host's own window for the hub and the computer.
 */
@Composable
fun App(state: AppState, look: Look = remember { Look() }, onConnections: () -> Unit) {
    LaunchedEffect(state) { state.run() }
    FreshNumber(state)
    Surface(Modifier.fillMaxSize().onPreviewKeyEvent(look::pressed), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.safeDrawingPadding()) {
            val shell = state.shell ?: return@BoxWithConstraints Empty("Loading")
            val window = maxWidth
            // Measured in letters: with large text two columns need more room.
            val room = window / LocalDensity.current.fontScale
            if (room < 600.dp) Column {
                Notice(state)
                Listening(state)
                Column(Modifier.weight(1f)) { Screen(state, shell, look, window, false, onConnections) }
                // Not under what was opened, which needs the height, and has Back.
                if (shell.route == shell.module) NavigationBar {
                    for (module in shell.modules) NavigationBarItem(module.id == shell.module, { choose(state, shell, module) }, { Sign(state, module) }, label = { Name(module.title, waits(state, module)) })
                    NavigationBarItem(false, onConnections, { Icon(Icons.computer, null) }, label = { Name("Connections") })
                }
            } else Row {
                val beside = room >= 900.dp
                NavigationRail(containerColor = MaterialTheme.colorScheme.background) {
                    for (module in shell.modules) NavigationRailItem(module.id == shell.module, {
                        // Who asks for the sessions again wants their list.
                        if (beside && module.id == shell.module && module.id == AppState.SESSIONS) look.openList(true)
                        choose(state, shell, module)
                    }, { Sign(state, module) }, label = { Name(module.title, waits(state, module)) })
                    NavigationRailItem(false, onConnections, { Icon(Icons.computer, null) }, label = { Name("Connections") })
                }
                Column(Modifier.weight(1f)) {
                    Notice(state)
                    Listening(state)
                    Screen(state, shell, look, window, beside, onConnections)
                }
            }
        }
    }
}

/** Shrinks before it breaks: with large text a long word is wider than its share of the bar. */
@Composable
private fun Name(text: String, waits: Int = 0) = Text(text, Modifier.padding(horizontal = Space.xs).then(if (waits > 0) Modifier.semantics { contentDescription = "$text, ${wait(waits)}" } else Modifier), autoSize = TextAutoSize.StepBased(10.sp, LocalTextStyle.current.fontSize, 0.5.sp), maxLines = 1)

/** The bar reads out only the name beside it, so that one tells the number too. */
@Composable
private fun Sign(state: AppState, module: Shell.Entry) = BadgedBox({
    val count = waits(state, module)
    val paint = Tone.YOU.paint(MaterialTheme.colorScheme)
    // It grows with the text, the icon does not: it would cover it.
    val large = LocalDensity.current.fontScale >= 1.5f
    if (count > 0) Badge(if (large) Modifier.offset(x = Space.m) else Modifier, containerColor = paint.text, contentColor = paint.back) { Text("$count") }
}) { Icon(Icons.of(module.icon), null) }

private fun waits(state: AppState, module: Shell.Entry) = if (module.id == AppState.DASHBOARD) state.objectives?.waits ?: 0 else 0

/** The module in front leads to its first screen, another one to where it was left. */
private fun choose(state: AppState, shell: Shell, module: Shell.Entry) = if (module.id == shell.module) state.go(module.id) else state.switch(module.id)

@Composable
private fun Notice(state: AppState) {
    val notice = state.notice ?: return
    Column(Modifier.padding(Space.s)) { Note(notice, Tone.WRONG, "Close") { state.notice = null } }
}

/** On every screen while a dictation runs, so that nobody forgets an open microphone. */
@Composable
private fun Listening(state: AppState) {
    val now = state.dictation ?: return
    val open = now.state == "listening"
    val paint = (if (open) Tone.WORK else Tone.QUIET).paint(MaterialTheme.colorScheme)
    Surface(Modifier.fillMaxWidth().padding(Space.s), Corner.row, paint.back, paint.text) {
        Column(Modifier.padding(start = Space.m, end = Space.m, top = Space.s, bottom = Space.xs)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.microphone, null)
                val where = state.dictationTitle?.let { " for “$it”" }.orEmpty()
                Text(when (now.state) {
                    "listening" -> "The microphone is on. Listening$where."
                    "writing" -> "The microphone is off. Writing the text$where."
                    else -> "Starting to listen$where. Do not speak yet."
                }, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
            }
            // The end of it, which is what was just said.
            if (now.text.isNotEmpty()) Text(if (now.text.length > SAID) "…" + now.text.takeLast(SAID) else now.text, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                if (open) Button(state::stopDictation) { Text("Stop and write") }
                TextButton(state::dropDictation) { Text("Discard", color = paint.text) }
            }
        }
    }
}

/** The sessions are a drawer: beside a conversation until it is closed, or over it in a narrow window. */
@Composable
private fun Screen(state: AppState, shell: Shell, look: Look, window: Dp, beside: Boolean, onConnections: () -> Unit) {
    val back: (() -> Unit)? = if (shell.back) state::back else null
    val first = shell.route == shell.module
    val drawer = shell.module == AppState.SESSIONS
    // Any way to another screen closes it, and a window that gets wide.
    var over by rememberSaveable(shell.path, beside) { mutableStateOf(false) }
    val toggle: (() -> Unit)? = when {
        !drawer || !beside && first -> null
        beside -> ({ look.openList(!look.listOpen) })
        else -> ({ over = !over })
    }
    SideEffect { look.onList = toggle }
    if (!beside) {
        if (first) return First(state, shell, look, onConnections)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { Opened(state, shell, look, narrow = true, back, toggle) }
        if (over && drawer) ListOver(look, "Sessions", window, { over = false }) {
            First(state, shell, look, { over = false; onConnections() }, { over = false }) { over = false }
        }
        return
    }
    Row(Modifier.fillMaxSize()) {
        // The dashboard has the window for itself until one of it is opened. It stays the same list, with its place and focus.
        val whole = !drawer && first
        val shown = !drawer || look.listOpen
        if (shown) {
            val limits = listLimits(window - RAIL, LocalDensity.current.fontScale, beside = true)
            Column(if (whole) Modifier.weight(1f).pane(Space.s) else Modifier.width(listWidth(look, limits))) { First(state, shell, look, onConnections, toggle, whole) }
            if (whole) return@Row
            Edge(look, limits)
        }
        Column(Modifier.weight(1f).pane(if (shown) 0.dp else Space.s)) {
            if (first) StartScreen(state, look, toggle.takeIf { !shown }) else Opened(state, shell, look, narrow = false, back, toggle.takeIf { !shown })
        }
    }
}

/** What is in front, as a sheet on the background. */
@Composable
private fun Modifier.pane(start: Dp) = fillMaxHeight().padding(start = start, top = Space.s, end = Space.s, bottom = Space.s)
    .clip(Corner.card).background(MaterialTheme.colorScheme.surface).border(1.dp, MaterialTheme.colorScheme.outlineVariant, Corner.card)

private val RAIL = 80.dp
private const val SAID = 120

@Composable
private fun First(state: AppState, shell: Shell, look: Look, onConnections: () -> Unit, onHide: (() -> Unit)? = null, whole: Boolean = false, onChosen: () -> Unit = {}) = when (shell.module) {
    AppState.DASHBOARD -> ObjectivesScreen(state, shell.params["objective"], whole)
    AppState.SESSIONS -> SessionsScreen(state, look, shell.params["session"], onConnections, onHide, onChosen)
    else -> Empty("This version cannot show this.")
}

@Composable
private fun Opened(state: AppState, shell: Shell, look: Look, narrow: Boolean, back: (() -> Unit)?, onList: (() -> Unit)?) = key(shell.path) {
    when (shell.route) {
        "dashboard/:objective" -> ObjectiveScreen(state, shell.params["objective"].orEmpty(), back)
        "sessions/coordinator" -> SessionScreen(state, look, null, narrow, back, onList)
        "sessions/:session" -> SessionScreen(state, look, shell.params["session"], narrow, back, onList)
        else -> Empty("This version cannot show this.")
    }
}
