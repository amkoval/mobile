package ai.hub.preview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ai.hub.app.host.Offered
import ai.hub.app.host.PreviewWindow
import ai.hub.app.ui.Enter
import ai.hub.app.ui.LocalEnter
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.nativeKeyEvent
import androidx.compose.ui.platform.LocalView

class MainActivity : ComponentActivity() {
    private val preview get() = (application as PreviewApp).preview

    /** What the window showed last of a link that waits for the user. */
    private var offered: Offered? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            // The bars of the system change with it, and this activity stays.
            LaunchedEffect(dark) { enableEdgeToEdge() }
            val waiting by preview.offered.collectAsState()
            SideEffect { offered = waiting }
            BackHandler(preview.state.canBack) { preview.state.back() }
            CompositionLocalProvider(LocalEnter provides ::enter) {
                PreviewWindow(preview, dark) {
                    // Another app must not lie over a button that allows something.
                    LocalView.current.rootView.filterTouchesWhenObscured = true
                }
            }
        }
    }

    /**
     * An on-screen keyboard keeps its new-line key. A key that the input method needs for itself does not get here, and
     * many of them hold each word as composing until it ends, so that says nothing about an Enter.
     */
    private fun enter(event: KeyEvent, @Suppress("UNUSED_PARAMETER") composing: Boolean) =
        if (event.nativeKeyEvent.flags and android.view.KeyEvent.FLAG_SOFT_KEYBOARD != 0) Enter.FIELD else Enter.SEND

    override fun onStart() {
        super.onStart()
        preview.app.window(true)
    }

    override fun onStop() {
        // A window that is only made anew goes on.
        if (!isChangingConfigurations) {
            // It does not wait for whoever opens the app next.
            offered?.let(preview::withdraw)
            preview.app.window(false)
        }
        super.onStop()
    }
}
