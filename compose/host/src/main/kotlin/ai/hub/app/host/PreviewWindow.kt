package ai.hub.app.host

import ai.hub.app.ui.AiHubTheme
import ai.hub.app.ui.Corner
import ai.hub.app.ui.Outlined
import ai.hub.app.ui.Size as Sizes
import ai.hub.app.ui.Space
import ai.hub.app.ui.App
import ai.hub.phone.app.About
import ai.hub.phone.app.Computer
import ai.hub.phone.app.PhoneLink
import ai.hub.phone.app.Platform
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.PermissionRequest
import ai.hub.phone.sessions.Phase
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.net.URI
import kotlin.math.floor
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * All of the window: the screens, and above them what only the host may do, which is to connect and to allow a request.
 * [guard] is run within each window of the host, to protect it in the way of the system. [reopen] opens the window again,
 * with the interface that was chosen; null: only the next start of the app does. [note]: what the user has to know first.
 */
@Composable
fun PreviewWindow(preview: PreviewHost, dark: Boolean, textScale: Float = 1f, reopen: (() -> Unit)? = null, note: String? = null, guard: @Composable () -> Unit = {}) = AiHubTheme(dark, textScale) {
    val phase by preview.app.phase.collectAsState()
    var connecting by rememberSaveable { mutableStateOf(false) }
    var noted by remember(note) { mutableStateOf(note) }
    Column {
        (phase as? Phase.Failed)?.let { Failed(it.why, preview) }
        noted?.let { Strip(it, "Close") { noted = null } }
        App(preview.state, preview.look) { connecting = true }
    }
    HostWindows(preview, connecting, { connecting = false }, reopen, guard)
}

/** Whether the host has something to show by itself, when the screens are in the window of another program. */
@Composable
fun hostHasToShow(preview: PreviewHost): Boolean {
    val phase by preview.app.phase.collectAsState()
    val review by preview.review.collectAsState()
    val offered by preview.offered.collectAsState()
    return phase is Phase.Failed || review != null || offered != null
}

/** What only the host may show, without the screens: the content of a window beside the one that shows them. [guard]: as for [PreviewWindow]. */
@Composable
fun HostWindow(preview: PreviewHost, dark: Boolean, textScale: Float, connecting: Boolean, onConnected: () -> Unit, reopen: () -> Unit, guard: @Composable () -> Unit = {}) = AiHubTheme(dark, textScale) {
    val phase by preview.app.phase.collectAsState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column { (phase as? Phase.Failed)?.let { Failed(it.why, preview) } }
    }
    HostWindows(preview, connecting, onConnected, reopen, guard)
}

@Composable
private fun HostWindows(preview: PreviewHost, connecting: Boolean, onConnected: () -> Unit, reopen: (() -> Unit)?, guard: @Composable () -> Unit) {
    val review by preview.review.collectAsState()
    var licences by rememberSaveable { mutableStateOf(false) }
    if (connecting) HostWindow("Connections", onConnected, guard) {
        Connections(preview)
        ThisApp(preview, reopen) { licences = true }
    }
    if (licences) HostWindow("Licences", { licences = false }, guard, scrolls = false) { Licences(preview.build) }
    review?.let { about -> HostWindow("Allow this?", preview::reviewed, guard) { Decide(preview, about) } }
    val offered by preview.offered.collectAsState()
    offered?.let { one -> HostWindow("Connect this device?", { preview.withdraw(one) }, guard) { Offer(preview, one) } }
}

@Composable
private fun Failed(why: Phase.Why, preview: PreviewHost) = Strip(
    when (why) {
        Phase.Why.UNSUPPORTED -> if (preview.platform == Platform.WINDOWS) "The app needs Node.js 22 or later on this computer." else "The app needs a newer Android System WebView. Update it in the Play Store."
        Phase.Why.STORAGE -> "The app cannot save its data. Is there free space?"
        Phase.Why.WRONG_CONTRACT -> "The parts of the app do not fit together. Install it again."
        Phase.Why.CREDENTIAL_LOST -> "The saved pairing link can no longer be read. Pair the computer again."
        Phase.Why.CRASHED -> "The app stopped working several times."
    },
    "Try again", preview.app::retry,
)

@Composable
private fun Strip(text: String, button: String, onButton: () -> Unit) = Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.errorContainer) {
    Row(Modifier.safeDrawingPadding().padding(start = Space.l, end = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).padding(vertical = Space.s).semantics { liveRegion = LiveRegionMode.Polite })
        TextButton(onButton) { Text(button) }
    }
}

@Composable
private fun HostWindow(title: String, onClose: () -> Unit, guard: @Composable () -> Unit, scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit) =
    Dialog(onClose, DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        guard()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding().then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(Space.m)) {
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
    val offered by preview.offered.collectAsState()
    LaunchedEffect(changes, offered) { address = preview.hub.address() }
    val computer by preview.app.computer.collectAsState()
    fun dashboard() {
        changes++
        preview.state.reload()
    }

    if (preview.showsPhoneCode) {
        if (address != null || computer == Computer.PAIRED) {
            ForPhone(preview)
            if (preview.copiesLink) CopyLink(preview)
        }
    } else {
        Quiet("Without typing: on your computer, press Connect your phone under Connections, and read the code with the camera here. If the camera shows only a text, paste it into the first field.")
    }

    Heading("AI Hub")
    Text(address?.let { "Reads the objectives from $it." } ?: "Not connected. The dashboard needs it.")
    Quiet("This app only reads there. It takes nothing from your phone: notifications and answers stay in the AI Hub app.")
    Connect(
        preview, "Address or pairing link of the hub", "Phone key (not needed with a link)",
        save = { link, key -> preview.hub.save(link, key).also { if (it == null) dashboard() } },
        remove = if (address == null) null else ({ scope.launch { preview.hub.forget(); dashboard() } }),
    )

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
        preview, "Pairing link from Paseo on the computer", "Password (if the computer asks for one)",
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

/** How long the code can be seen: in all, and while another window is in use. */
private val SEEN = 2.minutes
private val AWAY = 5.seconds

/** The code comes only after the warning, and never stays. It is only in the memory of this window. */
@Composable
private fun ForPhone(preview: PreviewHost) {
    var step by remember { mutableStateOf(CodeStep.CLOSED) }
    if (step == CodeStep.CLOSED) return Outlined({ step = CodeStep.WARNED }) { Text("Connect your phone") }
    Heading("Connect your phone")
    Text("The code gives access to AI Hub and to this computer: show it to nobody and let nobody photograph it.")
    if (step != CodeStep.SHOWN) {
        if (step == CodeStep.HIDDEN) Text("The code is hidden again.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        return Button({ step = CodeStep.SHOWN }) { Text("Show the code") }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(Unit) {
        delay(SEEN)
        step = CodeStep.HIDDEN
    }
    LaunchedEffect(focused) {
        if (focused) return@LaunchedEffect
        delay(AWAY)
        step = CodeStep.HIDDEN
    }
    val shown by produceState<PhoneCode?>(null) { value = preview.phoneCode() }
    shown?.code?.let { code ->
        Text("Read it with the camera of your phone, where AI Hub Preview has to be installed. It disappears after 2 minutes, and when you use another window.")
        Picture(code)
    }
    shown?.notes?.forEach { Text(it) }
    Outlined({ step = CodeStep.HIDDEN }) { Text("Hide the code") }
}

/** For a device without a camera. The link itself is never shown. */
@Composable
private fun CopyLink(preview: PreviewHost) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf(emptyList<String>()) }
    if (!asking) {
        Outlined({ said = emptyList(); asking = true }, enabled = !busy) { Text("Copy link") }
        said.forEach { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        return
    }
    Heading("Copy the link?")
    Text("The link gives access to your sessions and to AI Hub. It is only for your own devices: send it to nobody.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Button({
            asking = false
            busy = true
            scope.launch {
                said = preview.copyLink()
                busy = false
            }
        }) { Text("Copy") }
        Outlined({ asking = false }) { Text("Cancel") }
    }
}

private enum class CodeStep { CLOSED, WARNED, SHOWN, HIDDEN }

/** Black on white in a dark window too, with the empty border and the whole pixels that a camera needs. */
@Composable
private fun Picture(code: Code) = Canvas(Modifier.widthIn(max = 440.dp).fillMaxWidth().aspectRatio(1f).semantics { contentDescription = "The code for your phone" }) {
    drawRect(Color.White)
    val square = floor(size.width / (code.size + 2 * BORDER)).coerceAtLeast(1f)
    val start = floor((size.width - square * code.size) / 2)
    for (y in 0 until code.size) for (x in 0 until code.size) {
        if (code.dark(x, y)) drawRect(Color.Black, Offset(start + x * square, start + y * square), Size(square, square))
    }
}

private const val BORDER = 4

/** Says what a link would connect. It can come from anywhere, so nothing is saved before the button. */
@Composable
private fun Offer(preview: PreviewHost, offered: Offered) {
    val link = when (offered) {
        is Offered.Usable -> offered.link
        is Offered.Refused -> return Text("This code cannot be used. ${offered.why} Nothing was changed.")
    }
    val scope = rememberCoroutineScope()
    var busy by remember(offered) { mutableStateOf(false) }
    var problem by remember(offered) { mutableStateOf<String?>(null) }
    val replaced by produceState<Replaced?>(null, offered) { value = preview.replaced(link) }
    link.hub?.let { hub ->
        val host = URI(hub.hubUrl).rawAuthority
        Heading("AI Hub")
        Text(host)
        replaced?.hub?.let { old -> Text(if (old == hub.hubUrl) "It is connected already. Its key is replaced." else "This replaces the connection to ${URI(old).rawAuthority}.") }
    }
    if (link.computer != null) {
        Heading("Computer")
        Text("A computer with Paseo")
        when (replaced?.sameComputer) {
            true -> Text("It is connected already. Its pairing link and password are replaced.")
            false -> Text("This replaces the computer that is connected now, and deletes its drafts and unsent messages here.")
            null -> {}
        }
    }
    Quiet("Connect only if you have just read this code from the screen of your own computer. Whoever made the code decides what this app shows and who reads what you write.")
    problem?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = MaterialTheme.colorScheme.error) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Button({
            busy = true
            scope.launch {
                problem = preview.accept(link)
                busy = false
                if (problem == null) preview.withdraw(offered)
            }
        }, enabled = !busy && replaced != null) { Text("Connect") }
        Outlined({ preview.withdraw(offered) }, enabled = !busy) { Text("Cancel") }
    }
}

@Composable
private fun ThisApp(preview: PreviewHost, reopen: (() -> Unit)?, onLicences: () -> Unit) {
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    Heading("This app")
    Text("Version ${preview.build.version}")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (preview.build.newest != null) Outlined({ scope.launch { problem = if (preview.openNewest()) null else "No browser could be opened." } }) { Text("Get the newest build") }
        Outlined(onLicences) { Text("Licences") }
    }
    problem?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    Interfaces(preview, reopen)
}

/** Nothing where this build has only one. */
@Composable
private fun Interfaces(preview: PreviewHost, reopen: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(preview.setting.state()) }
    if (state.choices.size < 2) return
    Heading("Interface")
    Quiet("It draws the same app in another way. Your connections and drafts stay.")
    Column(Modifier.selectableGroup()) {
        for (choice in state.choices) {
            fun choose() {
                scope.launch { state = withContext(Dispatchers.IO) { runCatching { preview.setting.choose(choice.id) }; preview.setting.state() } }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = Sizes.target).selectable(choice.id == state.next, role = Role.RadioButton, onClick = ::choose), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
                RadioButton(choice.id == state.next, onClick = null)
                Text(choice.title)
            }
        }
    }
    if (state.next == state.now) return
    if (reopen == null) Text("The next start of the app uses it.") else Button(reopen) { Text("Open it now") }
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
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        items(text.orEmpty()) { (title, part) -> if (title) Heading(part) else Text(part, style = MaterialTheme.typography.bodySmall) }
    }
}

/** [save] gives null when it is done, otherwise what is wrong. */
@Composable
private fun Connect(preview: PreviewHost, link: String, secret: String, save: suspend (String, String) -> String?, remove: (() -> Unit)?) {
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
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Button({
            if (PhoneLink.claims(first)) {
                preview.offer(first)
                first = ""
                return@Button
            }
            busy = true
            scope.launch {
                said = save(first, second) ?: "Saved.".also { first = ""; second = "" }
                busy = false
            }
        }, enabled = !busy && first.isNotBlank()) { Text("Connect") }
        if (remove != null) Outlined({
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
    if (request.body.isNotEmpty()) Surface(shape = Corner.row, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        SelectionContainer {
            Text(request.body, Modifier.fillMaxWidth().padding(Space.m), fontFamily = FontFamily.Monospace.takeIf { request.kind == PermissionRequest.Kind.TOOL })
        }
    }
    OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Reason for a refusal (optional)") }, enabled = !busy)
    problem?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = MaterialTheme.colorScheme.error) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        val (yes, no) = request.actions.partition { it.allow }
        if (no.isEmpty()) Outlined({ decide(false, null) }, enabled = !busy) { Text("Refuse") }
        for (action in no) Outlined({ decide(false, action.id) }, enabled = !busy) { Text(action.label) }
        if (yes.isEmpty()) Button({ decide(true, null) }, enabled = !busy) { Text("Allow") }
        for (action in yes) {
            val danger = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)
            Button({ decide(true, action.id) }, enabled = !busy, colors = if (action.danger) danger else ButtonDefaults.buttonColors()) { Text(action.label) }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(top = Space.m).semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
private fun Quiet(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
