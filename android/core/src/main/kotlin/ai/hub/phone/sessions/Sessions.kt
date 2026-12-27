package ai.hub.phone.sessions

import java.io.IOException
import java.util.TreeMap
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What becomes of an action. */
sealed interface Reply<out T> {
    data class Done<T>(val value: T) : Reply<T>

    /** It was not done. Choose the words by [problem]; [detail] is English text for a report. */
    data class Refused(val problem: ProblemCode, val detail: String?) : Reply<Nothing>

    /** The core ended before it answered, so it may or may not have been done: look at the state. */
    data object Interrupted : Reply<Nothing>
}

/** Whether the core runs. The connection to the computer is a separate thing, in [Sessions.connection]. */
sealed interface Phase {
    /** The saved pairing link is still being read. */
    data object Loading : Phase

    /** No computer is saved: show nothing of this. */
    data object NotConfigured : Phase

    /** Not in use; [Sessions.enter] starts it. */
    data object Stopped : Phase
    data object Starting : Phase
    data object Running : Phase

    /** It does not run and does not try again by itself; [Sessions.reconnect] does. Everything saved is kept. */
    data class Failed(val why: Why) : Phase

    enum class Why {
        /** This device cannot run the core: its web view is too old. */
        UNSUPPORTED,

        /** The core in the app speaks another version of the contract. An error of the build. */
        WRONG_CONTRACT,

        /** It ended or did not start several times in a row. */
        CRASHED,

        /** The saved pairing link can no longer be decrypted: the computer has to be paired again. */
        CREDENTIAL_LOST,

        /** Messages and drafts cannot be saved, such as with a full disk. */
        STORAGE,
    }
}

enum class Configured {
    DONE,

    /** Neither a pairing link of Paseo nor a direct address this device can use. */
    BAD_LINK,

    /** It asks for an unencrypted way, other than within the device itself. */
    INSECURE,

    /** The system could not keep it. */
    NOT_SAVED,
}

/** The text of the entry field. Put it into the field when [version] changes, and never otherwise; at 0 it is not read yet. */
data class Entry(val text: String, val version: Int)

data class Conversation(val session: String, val row: Row?, val state: ConversationState, val items: List<Item>, val entry: Entry)

/** The list as it was last known; not [current] while the computer is away or its list is not read yet. */
data class SessionList(val view: SessionView, val current: Boolean)

/**
 * The sessions of the paired computer, for screens of any technology: they draw the state and call the actions.
 * This class starts the session core, keeps what it saves, and brings it back after it ended.
 *
 * All actions may be called from any thread. [scope] must run on one background thread: files are written there.
 * [idleTime] after the last screen left, the core ends; with [Duration.INFINITE] it keeps running, for an app that stays
 * in the background, which starts it with [reconnect].
 */
class Sessions(
    private val host: CoreHost,
    private val vault: Vault,
    private val saved: Saved,
    private val scope: CoroutineScope,
    private val clientType: ClientType = ClientType.MOBILE,
    private val idleTime: Duration = 5.minutes,
) {
    private val phaseState = MutableStateFlow<Phase>(Phase.Loading)
    private val connectionState = MutableStateFlow(OFF)
    private val listState = MutableStateFlow<SessionList?>(null)
    private val conversationState = MutableStateFlow<Conversation?>(null)
    private val outboxState = MutableStateFlow<List<Outgoing>>(emptyList())

    val phase: StateFlow<Phase> = phaseState.asStateFlow()
    val connection: StateFlow<ConnectionStatus> = connectionState.asStateFlow()

    /** Null until the first list of this computer. */
    val list: StateFlow<SessionList?> = listState.asStateFlow()

    /** The one that is open, null when none is. */
    val conversation: StateFlow<Conversation?> = conversationState.asStateFlow()

    /** Messages that did not reach the computer yet, of all sessions. */
    val outbox: StateFlow<List<Outgoing>> = outboxState.asStateFlow()

    private class Call(val answer: CompletableDeferred<Reply<Event.Result>>)

    /** [given]: a core had it already. [typed] is what the entry field held then. */
    private class Unsent(val command: Command.Send, var given: Boolean) {
        val answer = CompletableDeferred<Reply<String>>()
        var typed: String? = null
    }

    private var access: Access? = null
    private var screens = 0
    private val wanted get() = screens > 0 || idleTime.isInfinite()
    private var core: CoreHost.Core? = null

    /** Tells the messages of the present core from those of an earlier one. */
    private var run = 0
    private var greeted = false
    private var crashes = 0
    private var timer: Job? = null
    private var idle: Job? = null
    private var ids = 0
    private var view: ViewOptions? = null
    private val items = TreeMap<Int, Item>()
    private val calls = HashMap<String, Call>()

    /** Given by a screen and not yet taken over by a core. The files under [SEND] and [DRAFT] hold them as well. */
    private val sends = LinkedHashMap<String, Unsent>()
    private val drafts = LinkedHashMap<String, Command.Draft>()

    init {
        scope.launch { load() }
    }

    /** A screen of the sessions came to the front. */
    fun enter() = act {
        if (screens++ > 0) return@act
        idle?.cancel()
        if (core != null) return@act post(Command.Wake(id()))
        crashes = 0
        begin()
    }

    /** It left the front again. The core ends after [idleTime]; the system may freeze the app before that. */
    fun leave() = act {
        if (screens == 0 || --screens > 0) return@act
        if (core == null && phaseState.value == Phase.Starting && !wanted) return@act finish(Phase.Stopped)
        post(Command.Background(id()))
        endLater()
    }

    /**
     * Ends the core now, for an app that quits: afterwards every draft is saved, also one typed just before. False when
     * one could not be saved. A later [enter] or [send] starts the core again.
     */
    suspend fun end(): Boolean = done {
        idle?.cancel()
        // The core saves a draft before it answers; it may not have come to these.
        val kept = drafts.values.map { runCatching { saved.write(DRAFT + it.session, it.text) }.isSuccess }
        if (core != null || phaseState.value == Phase.Starting) finish(Phase.Stopped)
        kept.all { it }
    }

    /**
     * Pairs with a computer, by a pairing link or a direct address such as `ws://127.0.0.1:6767`. What was saved for the
     * same one stays; that of another one is deleted. A direct address counts as a computer of its own.
     */
    suspend fun configure(link: String, password: String?): Configured = done {
        val target = Target.parse(link)?.takeIf { it.direct == null || host.direct } ?: return@done Configured.BAD_LINK
        if (!target.secure) return@done Configured.INSECURE
        val same = access?.takeIf { Target.parse(it.link)?.computer == target.computer }
        val fresh = Access(link.trim(), password?.takeIf { it.isNotEmpty() }, same?.clientId ?: UUID.randomUUID().toString())
        try {
            vault.write(Wire.encodeToString(Access.serializer(), fresh))
        } catch (_: Exception) {
            return@done Configured.NOT_SAVED
        }
        finish(Phase.Stopped)
        access = fresh
        crashes = 0
        // The start does it again, and tells when it fails.
        runCatching { own(target) }
        if (wanted) begin()
        Configured.DONE
    }

    /** Removes the computer from the app, with everything saved. */
    suspend fun forget() = done {
        finish(Phase.NotConfigured)
        access = null
        vault.write(null)
        reset()
        saved.clear()
    }

    /** Tries again now, after a failure or while the computer is away. */
    fun reconnect() = act {
        crashes = 0
        when {
            core == null -> begin()
            connectionState.value.state == ConnectionStatus.State.REFUSED -> connect()
            else -> post(Command.Wake(id()))
        }
    }

    fun view(options: ViewOptions) = act {
        view = options
        post(Command.SetView(id(), options))
    }

    /** Shows a session in [conversation], which starts empty. Also possible while the core is not running yet. */
    fun open(session: String) = act {
        items.clear()
        val row = listState.value?.view?.rows?.find { it.id == session }
        conversationState.value = Conversation(session, row, LOADING, emptyList(), Entry("", 0))
        post(Command.Open(id(), session))
    }

    fun close() = act {
        items.clear()
        conversationState.value = null
        post(Command.Close(id()))
    }

    /** The text being typed; call it on each change. */
    fun draft(session: String, text: String) = act {
        conversationState.value?.takeIf { it.session == session }?.let {
            conversationState.value = it.copy(entry = Entry(text, maxOf(1, it.entry.version)))
        }
        keepDraft(session, text)
    }

    /**
     * Sends a message; the answer is its id in [outbox]. It is saved first, so it survives the end of the app from here
     * on, and it is never delivered twice. After Refused it is not sent, and stays in the entry field. Works without a
     * screen too, such as for an answer typed into a notification.
     */
    suspend fun send(session: String, text: String, mode: SendMode = SendMode.NOW, images: List<Image> = emptyList()): Reply<String> {
        val message = UUID.randomUUID().toString()
        val unsent = Unsent(Command.Send(message, session, text, mode, images.ifEmpty { null }, message), given = false)
        act {
            if (access == null || phaseState.value is Phase.Failed) {
                unsent.answer.complete(NOT_CONNECTED)
                return@act
            }
            try {
                saved.write(SEND + message, Wire.encodeToString(Command.serializer(), unsent.command))
            } catch (_: IOException) {
                unsent.answer.complete(NOT_SAVED)
                return@act
            }
            // The message takes the place of its draft, which must not come after it.
            dropDraft(session)
            unsent.typed = conversationState.value?.takeIf { it.session == session }?.entry?.text
            sends[message] = unsent
            when {
                greeted -> give(unsent)
                phaseState.value == Phase.Stopped -> {
                    begin()
                    if (!wanted) endLater()
                }
            }
        }
        return unsent.answer.await()
    }

    suspend fun release(message: String) = ask({ Command.Release(it, message) }) {}
    suspend fun resend(message: String) = ask({ Command.Resend(it, message) }) {}
    suspend fun discard(message: String) = ask({ Command.Discard(it, message) }) {}

    /** Loads older entries of the open session. */
    suspend fun older() = ask({ Command.Older(it) }) {}

    /** What a tool did: its input and output. */
    suspend fun detail(seq: Int) = ask({ Command.Detail(it, seq) }) { it.text.orEmpty() }

    /** The entry as text to read aloud. */
    suspend fun speech(seq: Int) = ask({ Command.Speech(it, seq) }) { it.text.orEmpty() }
    suspend fun find(text: String) = ask({ Command.Find(it, text) }) { it.found ?: Found(emptyList(), more = false) }

    /** Loads back to a place that was found; the answer is the entry to show. */
    suspend fun reveal(seq: Int) = ask({ Command.Reveal(it, seq) }) { it.seq ?: seq }

    /** Answers a request with route HERE. [answers] go by the key of their question. */
    suspend fun answer(session: String, request: String, allow: Boolean, action: String? = null, note: String? = null, answers: Map<String, String>? = null) =
        ask({ Command.Answer(it, session, request, allow, action, note, answers) }) {}

    suspend fun stop(session: String) = ask({ Command.Stop(it, session) }) {}
    suspend fun seen(session: String) = ask({ Command.Seen(it, session) }) {}

    private fun act(work: () -> Unit) {
        scope.launch { work() }
    }

    /** Goes on when the caller goes away, such as with its screen. */
    private suspend fun <T> done(work: () -> T): T = scope.async { work() }.await()

    private suspend fun <T> ask(command: (String) -> Command, value: (Event.Result) -> T): Reply<T> {
        val answer = CompletableDeferred<Reply<Event.Result>>()
        act {
            if (!greeted) {
                answer.complete(NOT_CONNECTED)
                return@act
            }
            val id = id()
            calls[id] = Call(answer)
            post(command(id))
        }
        return when (val reply = answer.await()) {
            is Reply.Done -> Reply.Done(value(reply.value))
            is Reply.Refused -> reply
            Reply.Interrupted -> Reply.Interrupted
        }
    }

    private fun load() {
        access = try {
            vault.read()?.let { Wire.decodeFromString(Access.serializer(), it) }
        } catch (_: Exception) {
            phaseState.value = Phase.Failed(Phase.Why.CREDENTIAL_LOST)
            return
        }
        phaseState.value = if (access == null) Phase.NotConfigured else Phase.Stopped
    }

    /** Clears what belongs to another computer. */
    private fun own(target: Target) {
        val owner = saved.all()[OWNER]
        if (owner == target.computer) return
        reset()
        saved.clear()
        saved.write(OWNER, target.computer)
    }

    private fun reset() {
        items.clear()
        view = null
        sends.values.forEach { it.answer.complete(Reply.Interrupted) }
        sends.clear()
        drafts.clear()
        listState.value = null
        conversationState.value = null
        outboxState.value = emptyList()
    }

    private fun begin() {
        val target = Target.parse(access?.link ?: return) ?: return
        timer?.cancel()
        phaseState.value = Phase.Starting
        try {
            own(target)
            takeBack()
        } catch (_: IOException) {
            return fail(Phase.Why.STORAGE)
        }
        val present = ++run
        val listener = object : CoreHost.Listener {
            override fun said(text: String) = act { if (present == run) take(text) }
            override fun ended(why: CoreHost.End) = act {
                if (present != run) return@act
                if (why == CoreHost.End.UNSUPPORTED) fail(Phase.Why.UNSUPPORTED) else died()
            }
        }
        timer = scope.launch {
            delay(START)
            died()
        }
        core = host.start(target.address, listener)
    }

    /** What was given to an earlier run of the app and not taken over. */
    private fun takeBack() {
        for ((key, value) in saved.all()) {
            try {
                if (key.startsWith(SEND) && key.removePrefix(SEND) !in sends) {
                    val command = Wire.decodeFromString(Command.serializer(), value) as Command.Send
                    sends[command.id] = Unsent(command, given = true)
                }
                if (key.startsWith(DRAFT) && key.removePrefix(DRAFT) !in drafts) {
                    drafts[key.removePrefix(DRAFT)] = Command.Draft(id(), key.removePrefix(DRAFT), value)
                }
            } catch (_: IllegalArgumentException) {
                saved.write(key, null)
            }
        }
    }

    private fun take(text: String) {
        val event = try {
            Wire.decodeFromString(Event.serializer(), text)
        } catch (_: IllegalArgumentException) {
            // Without the text: it can hold what a session said.
            return fail(Phase.Why.WRONG_CONTRACT)
        }
        when (event) {
            is Event.Ready -> if (event.contract == CONTRACT) greet() else fail(Phase.Why.WRONG_CONTRACT)
            is Event.Connection -> connectionState.value = event.status
            is Event.Listed -> listState.value = SessionList(event.view, event.current)
            is Event.Opened -> change(event.session) { it.copy(row = event.row) }
            is Event.Talk -> change(event.session) {
                if (event.reset) items.clear()
                event.removed.forEach(items::remove)
                event.items.associateByTo(items) { item -> item.seq }
                it.copy(state = event.state, items = items.values.toList())
            }
            // Only the first one after `open`: when the core comes back, the field has newer text.
            is Event.Draft -> change(event.session) { if (it.entry.version == 0) it.copy(entry = Entry(event.text, 1)) else it }
            is Event.Outbox -> outboxState.value = event.messages
            is Event.Save -> try {
                saved.write(event.key, event.value)
            } catch (_: IOException) {
                fail(Phase.Why.STORAGE)
            }
            is Event.Result -> answered(event)
            Event.Unknown -> {}
        }
    }

    private fun change(session: String, work: (Conversation) -> Conversation) {
        val open = conversationState.value ?: return
        if (open.session == session) conversationState.value = work(open)
    }

    /** The core is loaded: gives it everything it needs to go on where the last one stopped. */
    private fun greet() {
        val kept = try {
            saved.all().filterKeys { !it.startsWith(OWN) }
        } catch (_: IOException) {
            return fail(Phase.Why.STORAGE)
        }
        greeted = true
        post(Command.Start(STARTED, CONTRACT, kept))
        view?.let { post(Command.SetView(id(), it)) }
        sends.values.forEach(::give)
        drafts.values.forEach(::post)
        connect()
        if (screens == 0) post(Command.Background(id()))
    }

    private fun connect() {
        val to = access ?: return
        val direct = Target.parse(to.link)?.direct
        post(Command.Connect(CONNECTED, offer = to.link.takeIf { direct == null }, url = direct, password = to.password, clientId = to.clientId, clientType = clientType))
        conversationState.value?.let { post(Command.Open(id(), it.session)) }
    }

    private fun give(unsent: Unsent) {
        post(if (unsent.given) unsent.command.copy(again = true) else unsent.command)
        unsent.given = true
    }

    private fun keepDraft(session: String, text: String) {
        val command = Command.Draft(id(), session, text)
        // Last in line, after a message that was given before it.
        drafts.remove(session)
        drafts[session] = command
        if (greeted) return post(command)
        if (access == null) return
        try {
            saved.write(DRAFT + session, text)
        } catch (_: IOException) {
            fail(Phase.Why.STORAGE)
        }
    }

    private fun dropDraft(session: String) {
        if (drafts.remove(session) != null) saved.write(DRAFT + session, null)
    }

    private fun answered(result: Event.Result) {
        val refused = Reply.Refused(result.problem ?: ProblemCode.REFUSED, result.message)
        when (result.id) {
            STARTED -> {
                if (!result.ok) return fail(Phase.Why.WRONG_CONTRACT)
                phaseState.value = Phase.Running
                timer?.cancel()
                timer = scope.launch {
                    delay(STABLE)
                    crashes = 0
                }
            }
            // The core tells of a lost connection itself, but not of a link it cannot use at all.
            CONNECTED -> if (!result.ok) connectionState.value = ConnectionStatus(ConnectionStatus.State.REFUSED, refused.problem)
        }
        calls.remove(result.id)?.answer?.complete(if (result.ok) Reply.Done(result) else refused)
        sends.remove(result.id)?.let { unsent ->
            saved.write(SEND + result.id, null)
            if (result.ok) sent(unsent) else putBack(unsent.command)
            unsent.answer.complete(if (result.ok) Reply.Done(result.id) else refused)
        }
        drafts.values.find { it.id == result.id }?.let { dropDraft(it.session) }
    }

    /** Empties the entry field, unless something new was typed since. */
    private fun sent(unsent: Unsent) = change(unsent.command.session) {
        if (it.entry.text == unsent.typed || it.entry.version == 0) it.copy(entry = Entry("", it.entry.version + 1)) else it
    }

    /** A message that is not sent becomes a draft again, unless there is a newer one. */
    private fun putBack(command: Command.Send) {
        if (command.session !in drafts) keepDraft(command.session, command.text)
    }

    private fun post(command: Command) {
        if (greeted) core?.post(Wire.encodeToString(Command.serializer(), command))
    }

    private fun id() = "a${++ids}"

    private fun endLater() {
        idle?.cancel()
        idle = scope.launch {
            delay(idleTime)
            if (core != null) finish(Phase.Stopped)
        }
    }

    private fun died() {
        if (!wanted) return finish(Phase.Stopped)
        if (crashes == RESTARTS.size) return fail(Phase.Why.CRASHED)
        finish(Phase.Starting)
        val wait = RESTARTS[crashes++]
        timer = scope.launch {
            delay(wait)
            begin()
        }
    }

    private fun fail(why: Phase.Why) {
        finish(Phase.Failed(why))
        // Nothing will send these now. One that a core had already is kept, since it may be on its way.
        for (unsent in sends.values.toList()) {
            if (!unsent.given) {
                sends.remove(unsent.command.id)
                runCatching { saved.write(SEND + unsent.command.id, null) }
                if (why != Phase.Why.STORAGE) putBack(unsent.command)
            }
            unsent.answer.complete(if (unsent.given) Reply.Interrupted else NOT_CONNECTED)
        }
    }

    /** Ends the core. What is shown stays, marked as old. */
    private fun finish(phase: Phase) {
        run++
        greeted = false
        timer?.cancel()
        core?.end()
        core = null
        phaseState.value = phase
        connectionState.value = OFF
        listState.value = listState.value?.copy(current = false)
        conversationState.value?.let { conversationState.value = it.copy(state = it.state.copy(sync = ConversationState.Sync.BEHIND)) }
        calls.values.forEach { it.answer.complete(Reply.Interrupted) }
        calls.clear()
        if (phase == Phase.Stopped) sends.values.forEach { it.answer.complete(Reply.Interrupted) }
    }

    private companion object {
        /** Keys of this class among the saved ones; the core does not get them. */
        const val OWN = "host:"
        const val OWNER = "host:computer"
        const val SEND = "host:send:"
        const val DRAFT = "host:draft:"

        const val STARTED = "start"
        const val CONNECTED = "connect"

        val START: Duration = 30.seconds
        val STABLE: Duration = 5.minutes
        val RESTARTS = listOf(Duration.ZERO, 1.seconds, 5.seconds, 30.seconds)

        val OFF = ConnectionStatus(ConnectionStatus.State.OFF)
        val LOADING = ConversationState(ConversationState.Sync.LOADING, older = false)
        val NOT_CONNECTED = Reply.Refused(ProblemCode.NOT_CONNECTED, "The session core does not run.")
        val NOT_SAVED = Reply.Refused(ProblemCode.REFUSED, "The message could not be saved.")
    }
}
