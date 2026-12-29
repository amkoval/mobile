package ai.hub.phone.app

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The clipboard of the system, for a text that may stay in no history and on no other device. */
interface SecretClipboard {
    /** False, and nothing of it on the clipboard, when the system does not take the text or does not keep it out of its history and its cloud. */
    fun put(text: String): Boolean

    /** Empties it if it still holds what was last [put] there. False: it could not be looked at now. */
    fun clear(): Boolean
}

/** Puts a secret on the clipboard and takes it away after [kept], also when the window that asked for it is closed. */
class SecretCopy(private val clipboard: SecretClipboard, private val scope: CoroutineScope, private val kept: Duration = KEPT) {
    private val order = Mutex()
    private var removal: Job? = null

    suspend fun copy(text: String): Boolean = order.withLock {
        // A copy that fails may have left the one before it, whose removal then still has to come.
        if (!withContext(Dispatchers.IO) { clipboard.put(text) }) return false
        removal?.cancel()
        removal = scope.launch(Dispatchers.IO) {
            delay(kept)
            // In the same order as the copies, or it could take away one that has just come.
            while (!order.withLock { clipboard.clear() }) delay(AGAIN)
        }
        true
    }

    companion object {
        val KEPT = 60.seconds
        private val AGAIN = 1.seconds
    }
}
