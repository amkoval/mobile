package ai.hub.phone.app

import ai.hub.phone.link.AppLink
import ai.hub.phone.sessions.Access
import ai.hub.phone.sessions.ClientType
import ai.hub.phone.sessions.Command
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.CoreHost
import ai.hub.phone.sessions.Phase
import ai.hub.phone.sessions.Saved
import ai.hub.phone.sessions.Target
import ai.hub.phone.sessions.Vault
import ai.hub.phone.sessions.Wire
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** The computer whose sessions the app shows. */
enum class Computer {
    NONE,
    PAIRED,

    /** The core cannot use the pairing link. */
    REFUSED,

    /** The saved pairing link can no longer be decrypted: it has to be paired again. */
    LOST,
}

/**
 * The native side of the app core: runs it, keeps what it saves, answers what its modules ask, and carries the texts of
 * the interface, which only gets the [AppLink] of it. The core works without a computer too, for the parts that need
 * only the hub.
 *
 * All functions may be called from any thread. [scope] must run on one background thread: files are written there.
 * [idleTime] after the window left, the core ends; it comes back with the window. [saved] must not be shared with
 * [ai.hub.phone.sessions.Sessions].
 */
class AppHost(
    private val host: CoreHost,
    private val vault: Vault,
    private val saved: Saved,
    private val services: Services,
    private val setting: InterfaceSetting,
    private val platform: Platform,
    private val scope: CoroutineScope,
    private val clientType: ClientType = ClientType.MOBILE,
    private val idleTime: Duration = 5.minutes,
) : AppLink {
    private val phaseState = MutableStateFlow<Phase>(Phase.Loading)
    private val computerState = MutableStateFlow(Computer.NONE)

    /** Whether the core runs. When it failed, the host has to say so itself: the interface gets no news. */
    val phase: StateFlow<Phase> = phaseState.asStateFlow()
    val computer: StateFlow<Computer> = computerState.asStateFlow()

    /** A message of the interface without its result. [key]: where it is saved, when it had to wait for the core. */
    private class Open(val message: JsonObject, var given: Boolean, var key: String? = null)

    private var access: Access? = null
    private var core: CoreHost.Core? = null

    /** Tells the messages of the present core from those of an earlier one. */
    private var run = 0
    private var greeted = false
    private var ending: CompletableDeferred<Unit>? = null
    private var crashes = 0
    private var timer: Job? = null
    private var idle: Job? = null
    private var shown = false
    private val wanted get() = shown || idleTime.isInfinite()
    private var ids = 0
    private var keys = System.currentTimeMillis()

    private var ear: ((String) -> Unit)? = null
    private var attach: JsonObject? = null
    private var place: String? = null
    private val open = LinkedHashMap<String, Open>()

    /** The open microphone, or the one that is being opened. */
    private var recording: Recorded? = null

    private class Recorded {
        var line: Microphone.Recording? = null
    }

    private val calls = HashMap<String, CompletableDeferred<HostEvent.Result?>>()

    init {
        scope.launch { load() }
    }

    override fun say(text: String) = act {
        val message = runCatching { AppWire.parseToJsonElement(text) }.getOrElse { JsonPrimitive(text) }
        val id = message.text("id")
        if (message !is JsonObject || id == null) return@act post(HostCommand.Interface(message))
        if (message.text("do") == "attach") attach = message
        if (phaseState.value is Phase.Failed) return@act refuse(id, given = false)
        val one = Open(message, given = false)
        open[id] = one
        if (greeted) return@act give(one)
        // It can be a text to send, and the app can end before the core has started.
        if (message.text("do") == "act") {
            val key = "$SAY${keys++}"
            try {
                saved.write(key, message.toString())
                one.key = key
            } catch (_: IOException) {
                return@act fail(Phase.Why.STORAGE)
            }
        }
        if (phaseState.value == Phase.Stopped) begin()
    }

    override fun listen(ear: (String) -> Unit): AutoCloseable {
        act {
            this.ear = ear
            attach = null
        }
        return AutoCloseable {
            act {
                if (this.ear !== ear) return@act
                this.ear = null
                attach = null
            }
        }
    }

    /** The window came to the front, or left it. */
    fun window(shown: Boolean) = act {
        if (this.shown == shown) return@act
        this.shown = shown
        idle?.cancel()
        post(HostCommand.Window(id(), shown))
        if (shown && core == null && phaseState.value != Phase.Starting) {
            crashes = 0
            begin()
        }
        if (shown) return@act
        // Nobody sees any more that it is open.
        scope.launch { if (closeMicrophone()) tellSilent() }
        endLater()
    }

    /** Opens a place of the app, such as `sessions/<id>` from a notification. */
    fun open(path: String) = act {
        if (greeted) post(HostCommand.Open(id(), path)) else place = path
    }

    /** Tries again now, after a failure. */
    fun retry() = act {
        if (core != null || phaseState.value == Phase.Starting) return@act
        crashes = 0
        begin()
    }

    /**
     * What the requester decided in the host's own window about a request of a session. This is the only way to allow
     * one: never call it for the interface. Null when it is done, otherwise the text to show.
     */
    suspend fun decide(session: String, request: String, allow: Boolean, action: String? = null, note: String? = null): String? {
        val answer = CompletableDeferred<HostEvent.Result?>()
        act {
            if (!greeted) {
                answer.complete(null)
                return@act
            }
            val id = id()
            calls[id] = answer
            tell(id, Command.Answer(id, session, request, allow, action, note))
        }
        val result = answer.await() ?: return UNCERTAIN
        return if (result.ok) null else result.problem?.label ?: UNCERTAIN
    }

    /** Pairs with a computer, as [ai.hub.phone.sessions.Sessions.configure]. */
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
        access = fresh
        computerState.value = Computer.PAIRED
        renew()
        Configured.DONE
    }

    /** What another device needs to reach the paired computer, for the window of the host only. Null without one. */
    suspend fun access(): PhoneLink.Computer? = done { access?.let { PhoneLink.Computer(it.link, it.password) } }

    /** Whether [link] leads to the computer that is paired already. Null without one. */
    suspend fun pairedWith(link: String): Boolean? = done { access?.let { Target.parse(it.link)?.computer == Target.parse(link)?.computer } }

    /** Removes the computer and everything saved of its sessions. The rest of the app stays. */
    suspend fun forget() = done {
        vault.write(null)
        access = null
        computerState.value = Computer.NONE
        renew()
    }

    /** Ends the core, for an app that quits. False when an action of the interface may not have been done. */
    suspend fun end(): Boolean = scope.async {
        idle?.cancel()
        shown = false
        halt()
        open.values.none { it.message.text("do") == "act" && it.key == null }
    }.await()

    private fun act(work: () -> Unit) {
        scope.launch { work() }
    }

    /** Goes on when the caller goes away, such as with its window. */
    private suspend fun <T> done(work: () -> T): T = scope.async { work() }.await()

    private fun load() {
        try {
            access = vault.read()?.let { Wire.decodeFromString(Access.serializer(), it) }
            if (access != null) computerState.value = Computer.PAIRED
        } catch (_: Exception) {
            computerState.value = Computer.LOST
        }
        // Given to an earlier run of the app and not taken over. Nobody waits for the results.
        for ((key, text) in saved.all().filterKeys { it.startsWith(SAY) }.toSortedMap()) {
            val message = runCatching { AppWire.parseToJsonElement(text).jsonObject }.getOrNull()
            if (message == null) {
                saved.write(key, null)
                continue
            }
            open[key] = Open(JsonObject(message + ("id" to JsonPrimitive(key))), given = true, key)
        }
        phaseState.value = Phase.Stopped
        if (wanted) begin()
    }

    /** A new core, since the way to the computer is fixed at its start (see [CoreHost.start]). */
    private fun renew() {
        finish(Phase.Stopped)
        crashes = 0
        // The start does it again, and tells when it fails.
        val _ = runCatching { own(access?.let { Target.parse(it.link) }?.computer) }
        if (wanted) begin()
    }

    /** Deletes what the sessions of another computer left. */
    private fun own(computer: String?) {
        val kept = saved.all()
        if (kept[OWNER] == computer) return
        kept.keys.filter { it.startsWith("$SESSIONS/") || it.startsWith(SAY) }.forEach { saved.write(it, null) }
        saved.write(OWNER, computer)
    }

    private fun begin() {
        val target = access?.let { Target.parse(it.link) }
        timer?.cancel()
        phaseState.value = Phase.Starting
        try {
            // Not when the link is lost: pairing with the same computer again keeps its drafts.
            if (computerState.value != Computer.LOST) own(target?.computer)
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
        core = host.start(target?.address ?: NOWHERE, listener)
    }

    private fun take(text: String) {
        val event = try {
            AppWire.decodeFromString(HostEvent.serializer(), text)
        } catch (_: IllegalArgumentException) {
            // Without the text: it can hold what a session said.
            return fail(Phase.Why.WRONG_CONTRACT)
        }
        when (event) {
            is HostEvent.Ready -> if (event.contract == APP_CONTRACT) greet() else fail(Phase.Why.WRONG_CONTRACT)
            is HostEvent.Interface -> pass(event.message)
            is HostEvent.Asked -> answer(event)
            is HostEvent.Save -> try {
                saved.write(event.key, event.value)
            } catch (_: IOException) {
                fail(Phase.Why.STORAGE)
            }
            is HostEvent.Result -> answered(event)
            HostEvent.Unknown -> {}
        }
    }

    /** The core is loaded: gives it everything it needs to go on where the last one stopped. */
    private fun greet() {
        val kept = try {
            saved.all().filterKeys { !it.startsWith(OWN) }
        } catch (_: IOException) {
            return fail(Phase.Why.STORAGE)
        }
        greeted = true
        post(HostCommand.Start(STARTED, APP_CONTRACT, platform, kept))
        access?.let {
            val direct = Target.parse(it.link)?.direct
            tell(CONNECTED, Command.Connect(CONNECTED, offer = it.link.takeIf { direct == null }, url = direct, password = it.password, clientId = it.clientId, clientType = clientType))
        }
        attach?.takeIf { it.text("id") !in open }?.let { post(HostCommand.Interface(JsonObject(it + ("id" to JsonPrimitive(ATTACHED))))) }
        if (shown) post(HostCommand.Window(id(), true))
        place?.let { post(HostCommand.Open(id(), it)) }
        place = null
        open.values.forEach(::give)
        if (!wanted) endLater()
    }

    private fun give(one: Open) {
        post(HostCommand.Interface(one.message, true.takeIf { one.given }))
        one.given = true
    }

    /** To the window. The results of what this class said for it, or an earlier window, are nobody's. */
    private fun pass(message: JsonObject) {
        if (message.text("type") == "result") {
            val id = message.text("id").orEmpty()
            open.remove(id)?.let(::drop)
            if (id.startsWith(OWN)) return
        }
        ear?.invoke(message.toString())
    }

    private fun drop(one: Open) {
        one.key?.let { saved.write(it, null) }
    }

    /** For a message that no core will answer. */
    private fun refuse(id: String, given: Boolean) {
        if (id.startsWith(OWN)) return
        val problem = if (given) Trouble("interrupted", UNCERTAIN) else Trouble("failed", "This does not work now.")
        val result = buildJsonObject {
            put("type", "result")
            put("id", id)
            put("ok", false)
            put("problem", AppWire.encodeToJsonElement(Trouble.serializer(), problem))
        }
        ear?.invoke(result.toString())
    }

    private fun answer(event: HostEvent.Asked) {
        val present = run
        scope.launch {
            val answer = try {
                HostCommand.Answer(event.id, true, serve(event.ask))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val problem = (error as? Unanswered)?.problem ?: if (error is IOException) AskProblem.UNREACHABLE else AskProblem.FAILED
                HostCommand.Answer(event.id, false, problem = problem)
            }
            if (present == run) post(answer)
        }
    }

    private suspend fun serve(ask: Ask): JsonElement? = when (ask) {
        Ask.Objectives -> AppWire.parseToJsonElement(services.hub.objectives())
        is Ask.Link -> {
            if (!LINK.containsMatchIn(ask.url)) throw Unanswered(AskProblem.REFUSED)
            services.open(ask.url)
            null
        }
        is Ask.Review -> {
            if (ask.about == About.Unknown) throw Unanswered(AskProblem.UNAVAILABLE)
            services.review(ask.about)
            null
        }
        is Ask.Allowed -> buildJsonObject { put("granted", services.permission(ask.permission)) }
        is Ask.Interface -> {
            if (ask.next != null && !setting.choose(ask.next)) throw Unanswered(AskProblem.REFUSED)
            AppWire.encodeToJsonElement(InterfaceChoice.serializer(), setting.state())
        }
        is Ask.Sound -> {
            if (ask.open) openMicrophone() else closeMicrophone()
            null
        }
        Ask.Dictation -> {
            (services.microphone ?: throw Unanswered(AskProblem.UNAVAILABLE)).check()
            null
        }
        // The hub has routes for them; their modules come later.
        Ask.Inbox, Ask.Schedules, Ask.Workspaces, is Ask.Hub, is Ask.Source, Ask.Unknown -> throw Unanswered(AskProblem.UNAVAILABLE)
    }

    private suspend fun openMicrophone() {
        val microphone = services.microphone ?: throw Unanswered(AskProblem.UNAVAILABLE)
        if (!shown || recording != null) throw Unanswered(AskProblem.REFUSED)
        val mine = Recorded().also { recording = it }
        fun current(work: () -> Unit) = act { if (recording === mine) work() }
        val line = try {
            microphone.open(
                { piece -> current { tellSessions { put("do", "sound"); put("audio", Base64.getEncoder().encodeToString(piece)) } } },
                { current { recording = null; tellSilent() } },
            )
        } catch (error: Exception) {
            if (recording === mine) recording = null
            throw error
        }
        mine.line = line
        if (recording === mine) return
        // The window or the core went away meanwhile.
        line.close()
        throw Unanswered(AskProblem.REFUSED)
    }

    /** Whether it was open. */
    private suspend fun closeMicrophone(): Boolean {
        val mine = recording ?: return false
        mine.line?.close()
        // The last pieces wait for this thread, and have to come before what follows here.
        yield()
        if (recording === mine) recording = null
        return true
    }

    private fun tellSilent() = tellSessions { put("do", "silent") }

    /** What is no command of the session contract. */
    private fun tellSessions(fields: JsonObjectBuilder.() -> Unit) = post(HostCommand.Tell(id(), SESSIONS, buildJsonObject(fields)))

    private fun answered(result: HostEvent.Result) {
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
            // The interface learns of a lost connection from the core, but not of a link the core cannot use at all.
            CONNECTED -> if (!result.ok) computerState.value = Computer.REFUSED
            STOPPED -> ending?.complete(Unit)
        }
        calls.remove(result.id)?.complete(result)
    }

    private fun tell(id: String, command: Command) {
        val fields = Wire.encodeToJsonElement(Command.serializer(), command).jsonObject
        post(HostCommand.Tell(id, SESSIONS, JsonObject(fields - "id")))
    }

    private fun post(command: HostCommand) {
        if (greeted) core?.post(AppWire.encodeToString(HostCommand.serializer(), command))
    }

    private fun id() = "$OWN${++ids}"

    private fun endLater() {
        if (idleTime.isInfinite()) return
        idle?.cancel()
        idle = scope.launch {
            delay(idleTime)
            // Not within this job: a window that comes back stops the waiting, not the ending.
            scope.launch { halt() }
        }
    }

    /** Lets the core stop its modules, and then ends it. */
    private suspend fun halt() {
        if (greeted && ending == null) {
            val stopped = CompletableDeferred<Unit>().also { ending = it }
            post(HostCommand.Stop(STOPPED))
            // What comes now waits for the next core.
            greeted = false
            withTimeoutOrNull(STOP) { stopped.await() }
            ending = null
        }
        if (phaseState.value !is Phase.Failed) finish(Phase.Stopped)
        if (shown) begin()
    }

    private fun died() {
        ending?.let {
            it.complete(Unit)
            return
        }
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
        val left = open.toMap()
        open.clear()
        for ((id, one) in left) {
            // One that stays saved is given again by the next run of the app.
            val gone = !one.given && runCatching { drop(one) }.isSuccess
            refuse(id, given = !gone)
        }
    }

    private fun finish(phase: Phase) {
        run++
        greeted = false
        timer?.cancel()
        core?.end()
        core = null
        phaseState.value = phase
        recording?.line?.let { scope.launch { it.close() } }
        recording = null
        calls.values.forEach { it.complete(null) }
        calls.clear()
    }

    internal companion object {
        /** Begins the keys and ids of the host itself. No module has this name; the core does not get such keys. */
        const val OWN = "host:"
        private const val OWNER = "host:computer"
        private const val SAY = "host:say:"
        private const val STARTED = "host:start"
        private const val CONNECTED = "host:connect"
        private const val ATTACHED = "host:attach"
        private const val STOPPED = "host:stop"
        private const val SESSIONS = "sessions"

        /** `.invalid` never leads anywhere (RFC 2606). */
        const val NOWHERE = "wss://nowhere.invalid"
        private const val UNCERTAIN = "It may not have been done. Look before you try again."
        private val LINK = Regex("^(https?://|mailto:)", RegexOption.IGNORE_CASE)

        private val START: Duration = 30.seconds
        private val STOP: Duration = 2.seconds
        private val STABLE: Duration = 5.minutes
        private val RESTARTS = listOf(Duration.ZERO, 1.seconds, 5.seconds, 30.seconds)

        private fun JsonElement.text(name: String) = ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    }
}
