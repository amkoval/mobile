package ai.hub.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import ai.hub.phone.core.ArchiveResult
import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Inbox
import ai.hub.phone.core.KeepResult
import ai.hub.phone.core.KeyNumber
import ai.hub.phone.core.KeyState
import ai.hub.phone.core.LimitsAnswer
import ai.hub.phone.core.SessionReview

/** What waits for the user, kept for the screens, the widget and the notifications, and the way answers go out. */
object Hub {
    private const val NOT_PAIRED = "Connect the app to the hub first."

    /** Tests replace these three. */
    internal var signer: AnswerSigner = KeystoreSigner
    internal var commandSigner: CommandSigner = KeystoreCommandSigner
    internal var connect: (Context) -> HubClient? = { context -> Settings(context).pairing?.let { HubClient(it) } }

    /** Called on the main thread after each change, while a screen shows the inbox. */
    @Volatile
    var listener: (() -> Unit)? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun cached(context: Context): Inbox? = Settings(context).inbox?.let { runCatching { Inbox.parse(it) }.getOrNull() }

    /** Reads the inbox from the hub and shows it everywhere. Blocks. `alert`: new requests may ring. */
    @Synchronized
    fun refresh(context: Context, alert: Boolean = false): Inbox? {
        val settings = Settings(context)
        val client = connect(context) ?: return null
        var fresh: Inbox? = null
        try {
            val text = client.inbox()
            val inbox = Inbox.parse(text)
            settings.inbox = text
            settings.inboxError = null
            // The hub says whether a key is approved, not whose: ask about this phone's own. A failed question leaves
            // the key unapproved for now; it must not hide the inbox that was read, nor its notifications.
            settings.keyApproved = inbox.key == KeyState.APPROVED && settings.keyCode != null &&
                (settings.keyApproved || runCatching { enroll(context) }.getOrDefault(false))
            settings.commandsApproved = inbox.confirmKey == KeyState.APPROVED && settings.commandNumber != null &&
                (settings.commandsApproved || runCatching { enrollCommands(context) }.getOrDefault(false))
            Asks.show(context, inbox, alert)
            DrivingService.changed(inbox)
            fresh = inbox
        } catch (e: Exception) {
            settings.inboxError = e.message ?: e.javaClass.simpleName
        }
        HubWidget.update(context)
        main.post { listener?.invoke() }
        return fresh
    }

    /** The client for the paired hub; throws when the app is not paired. */
    private fun client(context: Context): HubClient = connect(context) ?: throw IllegalStateException(NOT_PAIRED)

    /** Makes the key when there is none and hands it in. Returns whether it is approved. */
    fun enroll(context: Context): Boolean {
        val enrolled = client(context).enrollKey(signer.publicKey(), HubMessagingService.deviceName())
        Settings(context).run {
            keyCode = enrolled.code
            keyApproved = enrolled.approved
        }
        return enrolled.approved
    }

    /** The same for the key that allows commands. */
    fun enrollCommands(context: Context): Boolean {
        val key = commandSigner.publicKey()
        val enrolled = client(context).enrollKey(key, HubMessagingService.deviceName(), commands = true)
        Settings(context).run {
            commandNumber = KeyNumber.of(key)
            commandsApproved = enrolled.approved
        }
        return enrolled.approved
    }

    /** The home machine's review of the hub's sessions. Blocks; throws with the reason. */
    fun sessions(context: Context): SessionReview = client(context).sessions()

    /** Who holds the agent limits. Blocks; throws with the reason. */
    fun limits(context: Context): LimitsAnswer = client(context).limits()

    /** Signs and sends an order of the projects or a raise of the limits. Blocks; throws with the reason. */
    fun chooseLimits(context: Context, payload: String): String = client(context).chooseLimits(payload, signer.sign(payload))

    /** Archives the named sessions, or every dead one. Blocks; throws with the reason. */
    fun archiveSessions(context: Context, ids: List<String>, dead: Boolean): ArchiveResult = client(context).archiveSessions(ids, dead)

    /** Marks a session "manual cleanup only" or takes the mark off. Blocks; throws with the reason. */
    fun keepSession(context: Context, id: String, keep: Boolean): KeepResult = client(context).keepSession(id, keep)

    /** Signs an answer, unless the key for commands [signed] it already, sends it and reads the inbox again. Blocks. */
    fun send(context: Context, payload: String, signed: String? = null): Pair<Boolean, String> {
        val client = connect(context) ?: return false to NOT_PAIRED
        val result = try {
            client.answer(payload, signed ?: signer.sign(payload))
        } catch (e: Exception) {
            return false to "Not sent: ${e.message ?: e.javaClass.simpleName}"
        }
        refresh(context)
        return result
    }
}
