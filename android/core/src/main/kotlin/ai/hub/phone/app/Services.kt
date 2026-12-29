package ai.hub.phone.app

import ai.hub.phone.core.HubClient
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Thrown by a service that cannot do it. An [IOException] counts as UNREACHABLE. */
class Unanswered(val problem: AskProblem) : Exception(problem.name)

/**
 * What the native host does for the modules. It stays this short: no service allows a request, returns a key or runs a
 * command.
 */
interface Services {
    val hub: HubReading

    /** Opens it outside the app. It is always http, https or mailto. */
    suspend fun open(link: String)

    /**
     * Opens the host's own window and returns at once. What the requester decides there goes to the hub as a signed
     * answer, or to [AppHost.decide]; the core and the interface do not learn it from here. What the window shows of an
     * item of the hub, and the `check` that goes into the answer, come from the hub and never from the core.
     */
    suspend fun review(about: About)

    /** Asks for it if necessary; whether it is granted. */
    suspend fun permission(permission: Permission): Boolean

    /** Null: this app does not use one. */
    val microphone: Microphone? get() = null
}

/** The microphone of the device. What it hears is kept nowhere. */
fun interface Microphone {
    /** Before anything is started for a dictation. Throws [Unanswered] when the device cannot take one now. */
    suspend fun check() {}

    /**
     * Opens it, after asking for the permission if necessary. [heard] gets the sound in order: 16 kHz, 16 bit, the lower
     * byte first, one channel. [ended] is called when it closes by itself. Both may be called from any thread. Throws
     * [Unanswered] when there is none to use.
     */
    suspend fun open(heard: (ByteArray) -> Unit, ended: () -> Unit): Recording

    fun interface Recording {
        /** Returns when the last piece was given and the microphone is closed. May be called again. */
        suspend fun close()
    }
}

/** Reads of the hub, each as the JSON the hub gave. [client] is null while the app is not paired with a hub. */
class HubReading(private val io: CoroutineDispatcher = Dispatchers.IO, private val client: () -> HubClient?) {
    suspend fun objectives(): String = read { objectives() }

    private suspend fun read(what: HubClient.() -> String): String = withContext(io) {
        val hub = client() ?: throw Unanswered(AskProblem.NO_HUB)
        try {
            hub.what()
        } catch (error: HubClient.HubError) {
            throw Unanswered(
                when (error.status) {
                    // A hub from before this route.
                    404 -> AskProblem.UNAVAILABLE
                    401, 403 -> AskProblem.REFUSED
                    503 -> AskProblem.NOT_KNOWN
                    else -> AskProblem.UNREACHABLE
                },
            )
        }
    }
}
