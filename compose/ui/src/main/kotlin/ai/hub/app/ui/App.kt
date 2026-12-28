package ai.hub.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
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
    Surface(Modifier.fillMaxSize().onPreviewKeyEvent(look::pressed), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.safeDrawingPadding()) {
            val shell = state.shell ?: return@BoxWithConstraints Empty("Loading")
            val window = maxWidth
            // Measured in letters: with large text two columns need more room.
            val room = window / LocalDensity.current.fontScale
            if (room < 600.dp) Column {
                Notice(state)
                Column(Modifier.weight(1f)) { Screen(state, shell, look, window, false, onConnections) }
                // Not under what was opened, which needs the height, and has Back.
                if (shell.route == shell.module) NavigationBar {
                    for (module in shell.modules) NavigationBarItem(module.id == shell.module, { choose(state, shell, module) }, { Icon(Icons.of(module.icon), null) }, label = { Name(module.title) })
                    NavigationBarItem(false, onConnections, { Icon(Icons.computer, null) }, label = { Name("Connections") })
                }
            } else Row {
                val beside = room >= 900.dp
                NavigationRail(containerColor = MaterialTheme.colorScheme.background) {
                    for (module in shell.modules) NavigationRailItem(module.id == shell.module, {
                        // Who asks for the sessions again wants their list.
                        if (beside && module.id == shell.module && module.id == AppState.SESSIONS) look.openList(true)
                        choose(state, shell, module)
                    }, { Icon(Icons.of(module.icon), null) }, label = { Name(module.title) })
                    NavigationRailItem(false, onConnections, { Icon(Icons.computer, null) }, label = { Name("Connections") })
                }
                Column(Modifier.weight(1f)) {
                    Notice(state)
                    Screen(state, shell, look, window, beside, onConnections)
                }
            }
        }
    }
}

/** Shrinks before it breaks: with large text a long word is wider than its share of the bar. */
@Composable
private fun Name(text: String) = Text(text, autoSize = TextAutoSize.StepBased(10.sp, LocalTextStyle.current.fontSize, 0.5.sp), maxLines = 1)

/** The module in front leads to its first screen, another one to where it was left. */
private fun choose(state: AppState, shell: Shell, module: Shell.Entry) = if (module.id == shell.module) state.go(module.id) else state.switch(module.id)

@Composable
private fun Notice(state: AppState) {
    val notice = state.notice ?: return
    Column(Modifier.padding(Space.s)) { Note(notice, Tone.WRONG, "Close") { state.notice = null } }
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
        Surface(Modifier.fillMaxSize(), color = if (drawer) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.background) { Opened(state, shell, look, narrow = true, back, toggle) }
        if (over && drawer) ListOver(look, "Sessions", window, { over = false }) {
            First(state, shell, look, { over = false; onConnections() }, { over = false }) { over = false }
        }
        return
    }
    Row(Modifier.fillMaxSize()) {
        val shown = !drawer || look.listOpen
        if (shown) {
            val limits = listLimits(window - RAIL, LocalDensity.current.fontScale, beside = true)
            Column(Modifier.width(listWidth(look, limits))) { First(state, shell, look, onConnections, toggle) }
            Edge(look, limits)
        }
        val inside: @Composable () -> Unit = {
            if (!first) Opened(state, shell, look, narrow = false, back, toggle.takeIf { !shown })
            else if (shown) Empty("Choose one from the list.")
            else Empty("The list is closed.", "Show the list") { look.openList(true) }
        }
        if (drawer) Surface(
            Modifier.weight(1f).fillMaxHeight().padding(start = if (shown) 0.dp else Space.s, top = Space.s, end = Space.s, bottom = Space.s),
            Corner.card, MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), content = inside,
        ) else Column(Modifier.weight(1f)) { inside() }
    }
}

private val RAIL = 80.dp

@Composable
private fun First(state: AppState, shell: Shell, look: Look, onConnections: () -> Unit, onHide: (() -> Unit)? = null, onChosen: () -> Unit = {}) = when (shell.module) {
    AppState.DASHBOARD -> ObjectivesScreen(state, shell.params["objective"])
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
