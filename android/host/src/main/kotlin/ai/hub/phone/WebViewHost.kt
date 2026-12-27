package ai.hub.phone

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import ai.hub.phone.sessions.CoreHost
import java.io.IOException
import java.io.InputStream

/**
 * Runs a core in a web view that is never shown: the page `<core>.html` and `<core>.js` of the assets.
 *
 * The page has an address of its own that exists nowhere; only the two files of the app are answered under it, and
 * every other request of any kind gets an empty refusal here. Connections of the page do not pass through that check,
 * so the page's content security policy limits them to the relay of the paired computer. Only this address gets the
 * channel to the app.
 */
class WebViewHost(context: Context, private val core: String = "session-core", private val files: (String) -> InputStream = { context.applicationContext.assets.open("session-core/$it") }) : CoreHost {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    /** The web view of the running core, for tests. Main thread only. */
    internal var view: WebView? = null
        private set

    private val page = "$ORIGIN/$core.html"
    private val types = mapOf(page to "text/html", "$ORIGIN/$core.js" to "text/javascript")

    override val direct get() = false

    override fun start(address: String, listener: CoreHost.Listener): CoreHost.Core = WebCore(address, listener).also { main.post(it::load) }

    private inner class WebCore(private val relay: String, private val listener: CoreHost.Listener) : CoreHost.Core {
        // All of this belongs to the main thread.
        private var web: WebView? = null
        private var channel: JavaScriptReplyProxy? = null
        private var over = false

        override fun post(text: String) {
            main.post { channel?.postMessage(text) }
        }

        override fun end() {
            main.post(::close)
        }

        fun load() {
            if (over) return
            try {
                if (!able()) return stop(CoreHost.End.UNSUPPORTED)
                web = create().also { view = it }
            } catch (_: Exception) {
                // Such as while Android replaces the web view, or on a device without one.
                stop(CoreHost.End.UNSUPPORTED)
            }
        }

        private fun able(): Boolean {
            val version = WebViewCompat.getCurrentWebViewPackage(context)?.versionName?.substringBefore('.')?.toIntOrNull() ?: 0
            return version >= OLDEST && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }

        @SuppressLint("SetJavaScriptEnabled")
        private fun create(): WebView {
            WebView.setWebContentsDebuggingEnabled(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            val made = WebView(context)
            made.settings.run {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                setGeolocationEnabled(false)
                setSupportMultipleWindows(true) // The request then comes to onCreateWindow, which refuses it.
                cacheMode = WebSettings.LOAD_NO_CACHE
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                // It would report addresses to Google; there is only the page of the app.
                safeBrowsingEnabled = false
            }
            made.webViewClient = Client()
            made.webChromeClient = object : WebChromeClient() {
                /** Kept out of the system's log: it could hold what a session said. */
                override fun onConsoleMessage(message: ConsoleMessage) = true
                override fun onCreateWindow(view: WebView, dialog: Boolean, gesture: Boolean, result: Message) = false
            }
            WebViewCompat.addWebMessageListener(made, CHANNEL, setOf(ORIGIN)) { _, message, _, isMainFrame, reply ->
                if (over || !isMainFrame) return@addWebMessageListener
                channel = reply
                message.data?.let(listener::said)
            }
            made.loadUrl(page)
            return made
        }

        private fun close() {
            over = true
            channel = null
            val old = web ?: return
            web = null
            if (view === old) view = null
            old.destroy()
        }

        private fun stop(why: CoreHost.End) {
            if (over) return
            close()
            listener.ended(why)
        }

        private inner class Client : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            /** Runs on a thread of the web view. */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val type = types[request.url.toString()]
                if (type == null || request.method != "GET") return refusal()
                return try {
                    WebResourceResponse(type, "utf-8", 200, "OK", mapOf("Content-Security-Policy" to policy(relay)), files(request.url.lastPathSegment!!))
                } catch (_: IOException) {
                    refusal()
                }
            }

            override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
                if (url != page) stop(CoreHost.End.DIED)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) stop(CoreHost.End.DIED)
            }

            /** Without this answer Android would end the whole app with it. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                stop(CoreHost.End.DIED)
                return true
            }
        }
    }

    internal companion object {
        /** `.invalid` never leads anywhere (RFC 2606), and https makes the page a secure context. */
        const val ORIGIN = "https://ai-hub.invalid"
        const val CHANNEL = "aiHubHost"

        /** The Chromium version session-core is built for (scripts/bundle.ts). */
        const val OLDEST = 111

        fun policy(relay: String) = "default-src 'none'; script-src 'self'; connect-src $relay; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        private fun refusal() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArray(0).inputStream())
    }
}
