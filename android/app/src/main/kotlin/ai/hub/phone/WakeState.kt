package ai.hub.phone

import android.os.Handler
import android.os.Looper

/** What the listening service does right now, for the app's screen. In memory only: it dies with the service's process. */
object WakeState {
    data class Now(val listening: Boolean, val text: String)

    @Volatile
    var now = Now(false, "")
        private set

    /** Called on the main thread after each change, while a screen shows the state. */
    @Volatile
    var listener: (() -> Unit)? = null

    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun set(listening: Boolean, text: String) {
        now = Now(listening, text)
        main.post { listener?.invoke() }
    }
}
