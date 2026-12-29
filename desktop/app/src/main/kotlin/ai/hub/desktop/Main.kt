package ai.hub.desktop

import ai.hub.app.host.Build
import ai.hub.app.host.hostHasToShow
import ai.hub.app.host.HostWindow
import ai.hub.app.host.PreviewHost
import ai.hub.app.host.PreviewWindow
import ai.hub.phone.app.InterfaceChoice
import ai.hub.phone.app.Platform
import ai.hub.phone.sessions.ClientType
import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.Phase
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.window.Window
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.navigationevent.NavigationEventInfo
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import kotlin.concurrent.thread
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * AI Hub Preview on Windows: the window, and the app core in Node.
 * `--sample`: with an invented computer and hub beside it, and a folder of its own. `--once`: ends when they are drawn.
 * `--memory`: only says how much memory is free, which fails when the Java runtime lacks a module for it.
 */
fun main(arguments: Array<String>) {
    if ("--memory" in arguments) return println("${freeMemory() shr 20} MB free")
    val sample = "--sample" in arguments
    val once = "--once" in arguments
    val name = if (sample) "preview-sample" else "preview"
    val places = System.getProperty("ai.hub.home")?.let { Places(File(it, name)) } ?: Places.ofUser(name)
    // Before the first window. The sample is not the app of the Start menu.
    if (!sample) nameForTaskbar(APP_ID)
    if (!places.take()) {
        JOptionPane.showMessageDialog(null, "$TITLE is open already.", TITLE, JOptionPane.INFORMATION_MESSAGE)
        return
    }
    val files = File(checkNotNull(System.getProperty("ai.hub.files")) { "Start it with start.args." })
    val node = installedNode() ?: File("node.exe")
    val worker = Executors.newSingleThreadExecutor { thread(start = false, isDaemon = true, name = "app", block = it::run) }
    val saved = FileSaved(places.saved)
    // Only in a build that was given it. The sample is there to try the app, and to make the class archive.
    val bezier = System.getProperty("ai.hub.bezier")?.let { OutsideWindow.command(File(it)) }
    // A link that was copied does not outlive the app either.
    val clipboard = WindowsClipboard().also { Runtime.getRuntime().addShutdownHook(thread(start = false) { it.clear() }) }
    val preview = PreviewHost(
        NodeHost(node, File(files, "app-core.cjs")), DpapiVault(places.computer), DpapiVault(places.hub), saved,
        Platform.WINDOWS, ClientType.BROWSER, CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher()),
        Build(System.getProperty("ai.hub.version") ?: "unknown", newest = null) { listOf("LIBRARIES.txt", "NOTICES.txt").joinToString("\n") { File(files, it).readText() } },
        ::qrCode, LineMicrophone(), listOfNotNull(PreviewHost.COMPOSE, BEZIER.takeIf { bezier != null }), clipboard,
    ) { link -> withContext(Dispatchers.IO) { runCatching { Desktop.getDesktop().browse(URI(link)) }.isSuccess } }
    val systemText = systemTextScale()

    application(exitProcessOnExit = true) {
        val window = rememberWindowState(size = DpSize(1100.dp, 780.dp))
        val scope = rememberCoroutineScope()
        var percent by remember { mutableIntStateOf(saved.all()[TEXT_SIZE]?.toIntOrNull() ?: 100) }

        // Saves a draft the core did not take over yet.
        fun close() {
            scope.launch {
                try {
                    preview.app.end()
                } finally {
                    exitApplication()
                }
            }
        }

        fun textSize(next: Int) {
            percent = next.coerceIn(70, 250)
            val text = percent.toString()
            scope.launch(Dispatchers.IO) { runCatching { saved.write(TEXT_SIZE, text) } }
        }

        // Only what no field or window inside took for itself.
        fun pressed(event: KeyEvent): Boolean {
            if (event.type != KeyEventType.KeyDown) return false
            // Here too, for when nothing in the window has the focus.
            if (preview.look.pressed(event)) return true
            when {
                event.isCtrlPressed && event.key in listOf(Key.Equals, Key.Plus, Key.NumPadAdd) -> textSize(percent + 10)
                event.isCtrlPressed && event.key in listOf(Key.Minus, Key.NumPadSubtract) -> textSize(percent - 10)
                event.isCtrlPressed && event.key in listOf(Key.Zero, Key.NumPad0) -> textSize(100)
                preview.state.canBack && event.isAltPressed && event.key == Key.DirectionLeft -> preview.state.back()
                else -> return false
            }
            return true
        }

        // Asked once for each window that opens.
        var drawn by remember { mutableStateOf(if (once) PreviewHost.COMPOSE.id else preview.setting.opening()) }
        var note by remember { mutableStateOf<String?>(null) }
        val textScale = systemText * percent / 100
        LaunchedEffect(Unit) { if (sample) connectSample(preview, node, files) }

        fun reopen() {
            note = null
            drawn = preview.setting.opening()
        }

        if (drawn == BEZIER.id && bezier != null) {
            var connecting by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                preview.app.window(true)
                when (OutsideWindow(bezier + listOf("--zoom", textScale.toString()), preview.app) { connecting = true }.run()) {
                    OutsideWindow.End.CLOSED -> close()
                    OutsideWindow.End.FAILED -> {
                        note = "The Bézier interface did not open. Windows can block it. This is Compose."
                        drawn = PreviewHost.COMPOSE.id
                    }
                }
            }
            if (connecting || hostHasToShow(preview)) {
                fun closed() {
                    // Without the core the other window is of no use.
                    if (preview.app.phase.value is Phase.Failed) return close()
                    connecting = false
                    preview.reviewed()
                    preview.withdraw(preview.offered.value)
                }
                // In front: the other program has the focus, and Windows does not let this one take it.
                Window(onCloseRequest = ::closed, state = rememberWindowState(size = DpSize(720.dp, 780.dp)), title = TITLE, alwaysOnTop = true) {
                    LaunchedEffect(Unit) { this@Window.window.iconImages = icons }
                    HostWindow(preview, isSystemInDarkTheme(), textScale, connecting, { connecting = false }, ::reopen)
                }
            }
            return@application
        }

        Window(onCloseRequest = ::close, state = window, title = if (sample) "$TITLE (sample data)" else TITLE, onKeyEvent = ::pressed) {
            // Not the parameter icon, which makes one small picture and enlarges it.
            LaunchedEffect(Unit) { this@Window.window.iconImages = icons }
            SideEffect { preview.look.appText = percent / 100f }
            LaunchedEffect(window.isMinimized) { preview.app.window(!window.isMinimized) }
            LaunchedEffect(Unit) {
                if (!once) return@LaunchedEffect
                snapshotFlow { preview.state.objectives?.current == true && preview.state.sessions?.current == true }.first { it }
                repeat(2) { withFrameNanos {} }
                println("drawn after ${System.currentTimeMillis() - ProcessHandle.current().info().startInstant().get().toEpochMilli()} ms")
                exitApplication()
            }
            // Escape. An open menu or window comes after this one, so it is closed first.
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = preview.state.canBack) { preview.state.back() }
            PreviewWindow(preview, isSystemInDarkTheme(), textScale, ::reopen, note)
        }
    }
}

/** Held, or the garbage collector closes its input and so ends it. */
private var sampleComputer: Process? = null

private suspend fun connectSample(preview: PreviewHost, node: File, files: File) {
    preview.app.phase.first { it != Phase.Loading }
    val (hub, offer) = withContext(Dispatchers.IO) { runCatching {
        val line = startNode(node, File(files, "sample-computer.cjs")).also { sampleComputer = it }.inputStream.bufferedReader().readLine()
        Json.parseToJsonElement(line).jsonObject.let { it.getValue("hub").jsonPrimitive.content to it.getValue("offer").jsonPrimitive.content }
    }.getOrNull() } ?: return
    withContext(Dispatchers.IO) { preview.hub.save(hub, "") }
    preview.app.configure(offer, null)
    preview.state.reload()
}

private const val TITLE = "AI Hub Preview"

private val BEZIER = InterfaceChoice.Choice("bezier", "Bézier")

/** The entry in the Start menu has the same one, see install.ps1. */
private const val APP_ID = "ai.hub.preview"

/** One for each size, made by the build. */
private val icons by lazy { listOf(16, 20, 24, 32, 40, 48, 64, 256).map { size -> ImageIO.read(checkNotNull(Places::class.java.getResource("/icon-$size.png"))) } }

/** In percent, beside the texts of the core, which does not get it. */
private const val TEXT_SIZE = "host:textSize"