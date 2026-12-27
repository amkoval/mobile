package ai.hub.phone

import android.os.Build
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.hub.phone.sessions.Block
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.ConversationState
import ai.hub.phone.sessions.CoreHost
import ai.hub.phone.sessions.Entry
import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.Phase
import ai.hub.phone.sessions.Reply
import ai.hub.phone.sessions.Sessions
import ai.hub.phone.sessions.Vault
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real web view and Keystore against the fake daemon of session-core. Start `node test/daemon.ts` there, make its
 * two ports reachable with `adb reverse`, and give what it prints as the arguments `offer`, `relay` and `controls`.
 */
@RunWith(AndroidJUnit4::class)
class WebViewHostTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val offer = arguments.getString("offer")!!
    private val relay = "ws://127.0.0.1:${arguments.getString("relay")}"
    private val controls = arguments.getString("controls")!!
    private val folder = File(app.cacheDir, "sessions-test").apply { deleteRecursively() }
    private val vault = KeystoreVault(File(folder, "computer"), "ai-hub-paseo-test")
    private val worker = Executors.newSingleThreadExecutor()
    private var sessions: Sessions? = null

    @After
    fun clean() {
        sessions?.let { runBlocking { it.forget() } }
        worker.shutdown()
        vault.write(null)
        folder.deleteRecursively()
    }

    private fun sessions(host: CoreHost, vault: Vault = this.vault) =
        Sessions(host, vault, FileSaved(File(folder, "saved")), CoroutineScope(worker.asCoroutineDispatcher())).also { sessions = it }

    private fun control(body: String): String = (URL("http://127.0.0.1:$controls").openConnection() as HttpURLConnection).run {
        doOutput = true
        outputStream.use { it.write(body.toByteArray()) }
        inputStream.bufferedReader().readText()
    }

    private fun <T> onMain(work: () -> T): T = CompletableFuture<T>().also { result -> instrumentation.runOnMainSync { result.complete(work()) } }.get()
    private fun script(view: WebView, code: String): String = CompletableFuture<String>().also { result -> onMain { view.evaluateJavascript(code, result::complete) } }.get(10, TimeUnit.SECONDS)
    private fun <T> soon(work: suspend () -> T): T = runBlocking { withTimeout(60_000) { work() } }

    private class Heard : CoreHost.Listener {
        val said = LinkedBlockingQueue<String>()
        val ended = CompletableFuture<CoreHost.End>()
        override fun said(text: String) = said.put(text)
        override fun ended(why: CoreHost.End) {
            ended.complete(why)
        }
    }

    /** The page of the app with another script in it. */
    private fun page(script: String): (String) -> InputStream = { name -> if (name.endsWith(".js")) script.byteInputStream() else app.assets.open("session-core/$name") }

    @Test
    fun talksToAComputerAndOutlivesTheDeathOfItsProcess() = soon {
        control("""{"do":"agent","args":["a",{"title":"First"}]}""")
        control("""{"do":"say","args":["a",{"type":"assistant_message","text":"hello"}]}""")
        val host = WebViewHost(app)
        val sessions = sessions(host)
        assertEquals(Configured.DONE, sessions.configure(offer, null))
        assertFalse(String(File(folder, "computer").readBytes(), Charsets.ISO_8859_1).contains("offer"))
        sessions.enter()
        assertEquals("First", sessions.list.first { it?.current == true }!!.view.rows.first { it.id == "a" }.title)
        sessions.open("a")
        val shown = sessions.conversation.first { it?.state?.sync == ConversationState.Sync.LIVE && it.items.isNotEmpty() }!!
        assertTrue(shown.items.first().blocks!!.single() is Block.Text)
        val view = onMain { host.view!! }
        // A page that counts as hidden would have its timers slowed down.
        assertEquals("\"visible\"", script(view, "document.visibilityState"))
        assertEquals("true", script(view, "isSecureContext"))
        assertTrue(sessions.send("a", "before") is Reply.Done)

        sessions.draft("a", "unfinished")
        assertTrue(Build.VERSION.SDK_INT >= 29)
        onMain { view.webViewRenderProcess!!.terminate() }
        sessions.phase.first { it != Phase.Running }
        assertTrue(sessions.send("b", "to nobody") is Reply.Done)
        assertTrue(sessions.send("a", "after", images = emptyList()) is Reply.Done)
        sessions.draft("a", "the next one")
        sessions.outbox.first { messages -> messages.none { it.session == "a" } }
        assertTrue(onMain { host.view !== view })
        sessions.close()
        sessions.open("a")
        assertEquals(Entry("the next one", 1), sessions.conversation.first { it?.entry?.version == 1 }!!.entry)
        val delivered = JSONArray(control("""{"get":"delivered"}"""))
        assertEquals(listOf("before", "after"), (0 until delivered.length()).map { delivered.getJSONObject(it) }.filter { it.getString("agentId") == "a" }.map { it.getString("text") })
    }

    @Test
    fun thePageReachesTheRelayAndNothingElse() {
        val heard = Heard()
        val probe = """
            const tell = (what) => aiHubHost.postMessage(what);
            const socket = (name, url) => new Promise((done) => {
              try {
                const s = new WebSocket(url);
                s.onopen = () => done(name + " open");
                s.onerror = () => done(name + " refused");
              } catch (e) { done(name + " refused"); }
            }).then(tell);
            const get = (name, url) => fetch(url, { mode: "no-cors" }).then((r) => tell(name + " " + r.status), () => tell(name + " refused"));
            (async () => {
              await socket("relay", "$relay/ws?role=client&serverId=srv_test&v=2");
              // The same server, so that only the policy can refuse it.
              await socket("other name", "${relay.replace("127.0.0.1", "localhost")}/ws?role=client&serverId=srv_test&v=2");
              await socket("other host", "wss://example.com");
              await get("web", "https://example.com/");
              await get("asset", "/NOTICES.txt");
              await get("file", "file:///android_asset/session-core/NOTICES.txt");
              const frame = document.createElement("iframe");
              frame.src = "https://example.com/";
              document.documentElement.append(frame);
              await tell("window " + (window.open("https://example.com/") ? "open" : "refused"));
              location.href = "https://example.com/";
              setTimeout(() => tell("still " + location.href), 1500);
            })();
        """
        val core = WebViewHost(app, files = page(probe)).start(relay, heard)
        val told = List(8) { heard.said.poll(20, TimeUnit.SECONDS) }
        core.end()
        assertEquals(
            listOf("relay open", "other name refused", "other host refused", "web refused", "asset refused", "file refused", "window refused", "still https://ai-hub.invalid/session-core.html"),
            told,
        )
        assertFalse(heard.ended.isDone)
    }

    @Test
    fun theAppCoreStartsToo() {
        val heard = Heard()
        val core = WebViewHost(app, "app-core").start(relay, heard)
        assertEquals("ready", JSONObject(heard.said.poll(20, TimeUnit.SECONDS)!!).getString("type"))
        core.post("""{"id":"0","do":"start","contract":1,"platform":"android","saved":{}}""")
        core.post("""{"do":"interface","message":{"id":"1","do":"attach","contract":1}}""")
        val shell = generateSequence { heard.said.poll(20, TimeUnit.SECONDS) }.map(::JSONObject).filter { it.getString("type") == "interface" }.map { it.getJSONObject("message") }.first { it.getString("type") == "shell" }
        assertEquals("shell" to "dashboard", shell.getString("type") to shell.getString("module"))
        core.end()
        assertFalse(heard.ended.isDone)
    }

    @Test
    fun anotherPageEndsTheCoreAndGetsNoChannel() {
        val heard = Heard()
        val host = WebViewHost(app, files = page("aiHubHost.postMessage('here')"))
        host.start(relay, heard)
        assertEquals("here", heard.said.poll(20, TimeUnit.SECONDS))
        onMain { host.view!!.loadDataWithBaseURL("https://example.com/", "<script>aiHubHost.postMessage('there')</script>", "text/html", "utf-8", null) }
        assertEquals(CoreHost.End.DIED, heard.ended.get(20, TimeUnit.SECONDS))
        assertEquals(null, heard.said.poll(1, TimeUnit.SECONDS))
        assertEquals(null, onMain { host.view })
    }

    @Test
    fun aCoreOfAnotherContractIsRefused() = soon {
        val sessions = sessions(WebViewHost(app, files = page("aiHubHost.postMessage(JSON.stringify(${JSONObject("""{"type":"ready","contract":2,"paseo":"0"}""")}))")))
        sessions.configure(offer, null)
        sessions.enter()
        assertEquals(Phase.Failed(Phase.Why.WRONG_CONTRACT), sessions.phase.first { it is Phase.Failed })
    }

    @Test
    fun theVaultNeedsItsKey() {
        assertEquals(null, vault.read())
        vault.write("first")
        vault.write("grüezi")
        assertEquals("grüezi", KeystoreVault(File(folder, "computer"), "ai-hub-paseo-test").read())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("ai-hub-paseo-test")
        assertThrows(IllegalStateException::class.java) { vault.read() }
        vault.write("again")
        assertEquals("again", vault.read())
    }
}
