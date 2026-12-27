package ai.hub.app.host

import ai.hub.app.ui.AiHubTheme
import ai.hub.app.ui.App
import ai.hub.phone.app.About
import ai.hub.phone.app.Computer
import ai.hub.phone.app.Platform
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.PermissionRequest
import ai.hub.phone.sessions.Phase
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * All of the window: the screens, and above them what only the host may do, which is to connect and to allow a request.
 * [guard] is run within each window of the host, to protect it in the way of the system.
 */
@Composable
fun PreviewWindow(preview: PreviewHost, dark: Boolean, textScale: Float = 1f, guard: @Composable () -> Unit = {}) = AiHubTheme(dark, textScale) {
    val phase by preview.app.phase.collectAsState()
    val review by preview.review.collectAsState()
    var connecting by rememberSaveable { mutableStateOf(false) }
    Column {
        (phase as? Phase.Failed)?.let { Failed(it.why, preview) }
        App(preview.state) { connecting = true }
    }
    var licences by rememberSaveable { mutableStateOf(false) }
    if (connecting) HostWindow("Connections", { connecting = false }, guard) {
        Connections(preview)
        ThisApp(preview) { licences = true }
    }
    if (licences) HostWindow("Licences", { licences = false }, guard, scrolls = false) { Licences(preview.build) }
    review?.let { about -> HostWindow("Allow this?", preview::reviewed, guard) { Decide(preview, about) } }
}

@Composable
private fun Failed(why: Phase.Why, preview: PreviewHost) = Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.errorContainer) {
    Row(Modifier.safeDrawingPadding().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val text = when (why) {
            Phase.Why.UNSUPPORTED -> if (preview.platform == Platform.WINDOWS) "The app needs Node.js 22 or later on this computer." else "The app needs a newer Android System WebView. Update it in the Play Store."
            Phase.Why.STORAGE -> "The app cannot save its data. Is there free space?"
            Phase.Why.WRONG_CONTRACT -> "The parts of the app do not fit together. Install it again."
            Phase.Why.CREDENTIAL_LOST -> "The saved pairing link can no longer be read. Pair the computer again."
            Phase.Why.CRASHED -> "The app stopped working several times."
        }
        Text(text, Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
        TextButton(preview.app::retry) { Text("Try again") }
    }
}

@Composable
private fun HostWindow(title: String, onClose: () -> Unit, guard: @Composable () -> Unit, scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit) =
    Dialog(onClose, DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        guard()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding().then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                        TextButton(onClose) { Text("Close") }
                    }
                    content()
                }
            }
        }
    }

@Composable
private fun Connections(preview: PreviewHost) {
    val scope = rememberCoroutineScope()
    var changes by remember { mutableIntStateOf(0) }
    var address by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(changes) { address = preview.hub.address() }
    fun dashboard() {
        changes++
        preview.state.reload()
    }

    Heading("AI Hub")
    Text(address?.let { "Reads the objectives from $it." } ?: "Not connected. The dashboard needs it.")
    Quiet("This app only reads there. It takes nothing from your phone: notifications and answers stay in the AI Hub app.")
    Connect(
        "Address or pairing link of the hub", "Phone key (not needed with a link)",
        save = { link, key -> preview.hub.save(link, key).also { if (it == null) dashboard() } },
        remove = if (address == null) null else ({ scope.launch { preview.hub.forget(); dashboard() } }),
    )

    val computer by preview.app.computer.collectAsState()
    Heading("Computer")
    Text(
        when (computer) {
            Computer.NONE -> "Not connected. The sessions need it."
            Computer.PAIRED -> "A computer is paired."
            Computer.REFUSED -> "The saved pairing link cannot be used. Pair the computer again."
            Computer.LOST -> "The saved pairing link can no longer be read. Pair the computer again."
        },
    )
    Connect(
        "Pairing link from Paseo on the computer", "Password (if the computer asks for one)",
        save = { link, password ->
            when (preview.app.configure(link, password)) {
                Configured.DONE -> null
                Configured.BAD_LINK -> "This is not a pairing link of Paseo."
                Configured.INSECURE -> "This link asks for a connection without encryption."
                Configured.NOT_SAVED -> "It could not be saved."
            }
        },
        remove = if (computer == Computer.NONE) null else ({ scope.launch { preview.app.forget() } }),
    )
    if (computer != Computer.NONE) Quiet("Removing the computer also deletes its drafts and unsent messages here.")
}

@Composable
private fun ThisApp(preview: PreviewHost, onLicences: () -> Unit) {
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    Heading("This app")
    Text("Version ${preview.build.version}")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (preview.build.newest != null) OutlinedButton({ scope.launch { problem = if (preview.openNewest()) null else "No browser could be opened." } }) { Text("Get the newest build") }
        OutlinedButton(onLicences) { Text("Licences") }
    }
    problem?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}

/** In paragraphs, since it is too long to be laid out at once. A title stands between two lines of "=". */
@Composable
private fun Licences(build: Build) {
    val text by produceState<List<Pair<Boolean, String>>?>(null) {
        value = withContext(Dispatchers.IO) {
            build.licences().replace("\r", "").split(Regex("(?m)^={20,}$")).flatMapIndexed { i, part ->
                if (i % 2 == 1) listOf(true to part.trim()) else part.split("\n\n").filter { it.isNotBlank() }.map { false to it.trim('\n') }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(text.orEmpty()) { (title, part) -> if (title) Heading(part) else Text(part, style = MaterialTheme.typography.bodySmall) }
    }
}

/** [save] gives null when it is done, otherwise what is wrong. */
@Composable
private fun Connect(link: String, secret: String, save: suspend (String, String) -> String?, remove: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Both can hold a secret, so neither is offered to the keyboard for learning.
    val keys = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
    OutlinedTextField(first, { first = it }, Modifier.fillMaxWidth(), label = { Text(link) }, singleLine = true, keyboardOptions = keys)
    OutlinedTextField(second, { second = it }, Modifier.fillMaxWidth(), label = { Text(secret) }, singleLine = true, keyboardOptions = keys, visualTransformation = PasswordVisualTransformation())
    said?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button({
            busy = true
            scope.launch {
                said = save(first, second) ?: "Saved.".also { first = ""; second = "" }
                busy = false
            }
        }, enabled = !busy && first.isNotBlank()) { Text("Connect") }
        if (remove != null) OutlinedButton({
            said = null
            remove()
        }, enabled = !busy) { Text("Remove") }
    }
}

/** Shows the whole request, since the answer goes to what is written here. */
@Composable
private fun Decide(preview: PreviewHost, about: About.Session) {
    val scope = rememberCoroutineScope()
    val request = about.request
    var note by remember(request.id) { mutableStateOf("") }
    var busy by remember(request.id) { mutableStateOf(false) }
    var problem by remember(request.id) { mutableStateOf<String?>(null) }
    fun decide(allow: Boolean, action: String?) {
        busy = true
        scope.launch {
            problem = preview.app.decide(about.session, request.id, allow, action, note.trim().takeIf { !allow && it.isNotEmpty() })
            busy = false
            if (problem == null) preview.reviewed()
        }
    }
    Quiet("Asked by the session")
    Text(about.title, style = MaterialTheme.typography.titleMedium)
    Text(request.title, style = MaterialTheme.typography.titleMedium)
    if (request.body.isNotEmpty()) Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        SelectionContainer {
            Text(request.body, Modifier.fillMaxWidth().padding(12.dp), fontFamily = FontFamily.Monospace.takeIf { request.kind == PermissionRequest.Kind.TOOL })
        }
    }
    OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Reason for a refusal (optional)") }, enabled = !busy)
    problem?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = MaterialTheme.colorScheme.error) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val (yes, no) = request.actions.partition { it.allow }
        if (no.isEmpty()) OutlinedButton({ decide(false, null) }, enabled = !busy) { Text("Refuse") }
        for (action in no) OutlinedButton({ decide(false, action.id) }, enabled = !busy) { Text(action.label) }
        if (yes.isEmpty()) Button({ decide(true, null) }, enabled = !busy) { Text("Allow") }
        for (action in yes) {
            val danger = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)
            Button({ decide(true, action.id) }, enabled = !busy, colors = if (action.danger) danger else ButtonDefaults.buttonColors()) { Text(action.label) }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
private fun Quiet(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
