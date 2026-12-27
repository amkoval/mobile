package ai.hub.preview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ai.hub.app.host.PreviewWindow
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView

class MainActivity : ComponentActivity() {
    private val preview get() = (application as PreviewApp).preview

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            // The bars of the system change with it, and this activity stays.
            LaunchedEffect(dark) { enableEdgeToEdge() }
            BackHandler(preview.state.canBack) { preview.state.back() }
            PreviewWindow(preview, dark) {
                // Another app must not lie over a button that allows something.
                LocalView.current.rootView.filterTouchesWhenObscured = true
            }
        }
    }

    override fun onStart() {
        super.onStart()
        preview.app.window(true)
    }

    override fun onStop() {
        // A window that is only made anew goes on.
        if (!isChangingConfigurations) preview.app.window(false)
        super.onStop()
    }
}
