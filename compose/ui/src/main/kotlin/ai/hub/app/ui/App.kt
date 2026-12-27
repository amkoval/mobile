package ai.hub.app.ui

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
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The window of the app, inside an [AiHubTheme]. In a narrow one a screen fills it; in a wide one the list of the module
 * stands beside what was opened. [onConnections] opens the host's own window for the hub and the computer.
 */
@Composable
fun App(state: AppState, onConnections: () -> Unit) {
    LaunchedEffect(state) { state.run() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.safeDrawingPadding()) {
            val shell = state.shell ?: return@BoxWithConstraints Empty("Loading")
            // Measured in letters: with large text two columns need more room.
            val room = maxWidth / LocalDensity.current.fontScale
            if (room < 600.dp) Column {
                Notice(state)
                Column(Modifier.weight(1f)) { Screen(state, shell, false, onConnections) }
                // Not under what was opened, which needs the height, and has Back.
                if (shell.route == shell.module) NavigationBar {
                    for (module in shell.modules) NavigationBarItem(module.id == shell.module, { choose(state, shell, module) }, { Icon(Icons.of(module.icon), null) }, label = { Name(module.title) })
                    NavigationBarItem(false, onConnections, { Icon(Icons.computer, null) }, label = { Name("Connections") })
                }
            } else Row {
                NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    for (module in shell.modules) NavigationRailItem(module.id == shell.module, { choose(state, shell, module) }, { Icon(Icons.of(module.icon), null) }, label = { Name(module.title) })
                    NavigationRailItem(false, onConnections, { Icon(Icons.computer, null) }, label = { Name("Connections") })
                }
                Column(Modifier.weight(1f)) {
                    Notice(state)
                    Screen(state, shell, room >= 900.dp, onConnections)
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
    Column(Modifier.padding(8.dp)) { Note(notice, Tone.WRONG, "Close") { state.notice = null } }
}

@Composable
private fun Screen(state: AppState, shell: Shell, wide: Boolean, onConnections: () -> Unit) {
    val back: (() -> Unit)? = if (shell.back) state::back else null
    val first = shell.route == shell.module
    if (!wide) return if (first) First(state, shell, onConnections) else Opened(state, shell, back)
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(380.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f))) { First(state, shell, onConnections) }
        VerticalDivider(Modifier.fillMaxHeight())
        Column(Modifier.weight(1f)) { if (first) Empty("Choose one from the list.") else Opened(state, shell, back) }
    }
}

@Composable
private fun First(state: AppState, shell: Shell, onConnections: () -> Unit) = when (shell.module) {
    AppState.DASHBOARD -> ObjectivesScreen(state, shell.params["objective"])
    AppState.SESSIONS -> SessionsScreen(state, shell.params["session"], onConnections)
    else -> Empty("This version cannot show this.")
}

@Composable
private fun Opened(state: AppState, shell: Shell, back: (() -> Unit)?) = key(shell.path) {
    when (shell.route) {
        "dashboard/:objective" -> ObjectiveScreen(state, shell.params["objective"].orEmpty(), back)
        "sessions/coordinator" -> SessionScreen(state, null, back)
        "sessions/:session" -> SessionScreen(state, shell.params["session"], back)
        else -> Empty("This version cannot show this.")
    }
}
