package ai.hub.desktop

import ai.hub.app.host.Build
import ai.hub.app.host.HostWindow
import ai.hub.app.host.PreviewHost
import ai.hub.app.host.PreviewWindow
import ai.hub.phone.app.AskProblem
import ai.hub.phone.app.Microphone
import ai.hub.phone.app.InterfaceChoice
import ai.hub.phone.app.Platform
import ai.hub.phone.app.SecretClipboard
import ai.hub.phone.app.Unanswered
import ai.hub.phone.sessions.ClientType
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.Phase
import ai.hub.phone.sessions.Vault
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.runDesktopComposeUiTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The whole preview without its window: the screens, the host, the real core in Node, and the invented computer and hub. */
@OptIn(ExperimentalTestApi::class)
class Preview private constructor(private val test: DesktopComposeUiTest, private val folder: File, model: Boolean) {
    var dark by mutableStateOf(false)
    var scale by mutableStateOf(1f)
    var focused by mutableStateOf(true)
    val opened = mutableListOf<String>()
    var note by mutableStateOf<String?>(null)
    var reopened = 0

    /** Only the host's own window, as beside an interface that is a program of its own. */
    var outside by mutableStateOf(false)
    var connecting by mutableStateOf(false)

    /** Whether it is open. It hears one short sound each time. */
    @Volatile var listening = false
        private set
    @Volatile var hasMicrophone = true
    private val microphone = Microphone { heard, _ ->
        if (!hasMicrophone) throw Unanswered(AskProblem.FAILED)
        listening = true
        heard(byteArrayOf(1, 0, 2, 0))
        Microphone.Recording { listening = false }
    }

    /** What the app put on the clipboard; not that of this computer. */
    @Volatile var copied: String? = null
    @Volatile var hasClipboard = true
    private val clipboard = object : SecretClipboard {
        override fun put(text: String) = hasClipboard.also { if (it) copied = text }
        override fun clear() = true.also { copied = null }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val node = checkNotNull(installedNode()) { "This test needs Node 22 or later." }
    private val computer = ProcessBuilder(node.path, "--disable-warning=ExperimentalWarning", File("../sample/computer.ts").canonicalPath).redirectError(ProcessBuilder.Redirect.INHERIT)
        .apply { if (!model) environment()["SAMPLE_NO_DICTATION"] = "1" }.start()
    private val told = Json.parseToJsonElement(computer.inputStream.bufferedReader().readLine()).jsonObject
    val offer = told.getValue("offer").jsonPrimitive.content
    val hub = told.getValue("hub").jsonPrimitive.content
    private val secrets = Memory() to Memory()
    var host by mutableStateOf(made())
        private set

    private fun made() = PreviewHost(
        NodeHost(node, File("../../session-core/dist/app-core.cjs")), secrets.first, secrets.second, FileSaved(folder), Platform.WINDOWS, ClientType.BROWSER, CoroutineScope(worker.asCoroutineDispatcher()),
        Build("of the test", newest = null) { File("build/licences/LIBRARIES.txt").readText() + "\n" + File("../../session-core/dist/NOTICES.txt").readText() },
        ::qrCode, microphone, listOf(PreviewHost.COMPOSE, InterfaceChoice.Choice("other", "Another one")), clipboard,
    ) { opened += it; true }

    fun connect() = runBlocking {
        host.app.phase.first { it != Phase.Loading }
        assertNull(host.hub.save(hub, ""))
        assertEquals(Configured.DONE, host.app.configure(offer, null))
    }

    /** Ends the app as closing its window does, and starts it again with what is saved. */
    fun restart() {
        runBlocking { host.app.end() }
        test.runOnUiThread { host = made() }
    }

    private fun show() = test.setContent {
        LaunchedEffect(host) { host.app.window(true) }
        val window = object : WindowInfo {
            override val isWindowFocused get() = focused
        }
        CompositionLocalProvider(LocalWindowInfo provides window) {
            key(host) { if (outside) HostWindow(host, dark, scale, connecting, { connecting = false }, { reopened++ }) else PreviewWindow(host, dark, scale, { reopened++ }, note) }
        }
    }

    /** All that is saved in files, which must never have a secret in it. */
    fun saved() = folder.walk().filter { it.isFile }.joinToString("\n") { it.readText() }

    fun has(text: String) = until(text) { test.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    fun gone(text: String) = until("no $text") { test.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty() }
    fun has(what: SemanticsMatcher) = until(what.description) { test.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    fun until(what: String, holds: () -> Boolean) = try {
        test.waitUntil(what, 20_000, holds)
    } catch (error: Throwable) {
        picture("failed")
        throw error
    }

    /** Beside the test results, to look at. The last root is the window in front; [whole] draws all of them. */
    fun picture(name: String, whole: Boolean = false) {
        test.waitForIdle()
        val folder = File(System.getProperty("pictures")).apply { mkdirs() }
        if (whole) return ImageIO.write(test.captureToImage().toAwtImage(), "png", File(folder, "$name.png")).let {}
        val roots = test.onAllNodes(isRoot())
        ImageIO.write(roots[roots.fetchSemanticsNodes().lastIndex].captureToImage().toAwtImage(), "png", File(folder, "$name.png"))
    }

    private class Memory : Vault {
        private var secret: String? = null
        override fun read() = secret
        override fun write(secret: String?) { this.secret = secret }
    }

    companion object {
        /** Without a [model] the invented Paseo cannot take dictation. */
        fun run(width: Int = 1200, height: Int = 800, connect: Boolean = true, model: Boolean = true, block: DesktopComposeUiTest.(Preview) -> Unit) = runDesktopComposeUiTest(width, height) {
            val folder = Files.createTempDirectory("preview").toFile()
            val preview = Preview(this, folder, model)
            try {
                if (connect) preview.connect()
                preview.show()
                block(preview)
            } finally {
                runBlocking { preview.host.app.end() }
                preview.computer.destroy()
                preview.worker.shutdown()
                folder.deleteRecursively()
            }
        }
    }
}
