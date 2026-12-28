package ai.hub.app.ui

import ai.hub.phone.link.AppLink
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** The open conversation, put together from its pieces. */
data class Talk(val session: String, val state: Said.State, val items: List<Item>) {
    companion object {
        fun next(before: Talk?, said: Said): Talk {
            val kept = if (said.reset || before?.session != said.session) emptyList() else before.items
            val all = kept.associateBy { it.seq } + said.items.associateBy { it.seq } - said.removed.toSet()
            return Talk(said.session, said.state, all.values.sortedBy { it.seq })
        }
    }
}

/**
 * What the core shows, and the way to tell it what the user does. For the main thread; [run] has to run while there is a
 * window. [canDictate]: the host has a microphone for it.
 */
@Stable
class AppState(private val link: AppLink, val canDictate: Boolean = false) {
    var shell by mutableStateOf<Shell?>(null)
        private set
    var objectives by mutableStateOf<ObjectiveList?>(null)
        private set
    var objective by mutableStateOf<ObjectiveShown?>(null)
        private set
    var labels by mutableStateOf<Labels?>(null)
        private set
    var connection by mutableStateOf<Connection?>(null)
        private set
    var sessions by mutableStateOf<SessionList?>(null)
        private set
    var session by mutableStateOf<SessionShown?>(null)
        private set
    var talk by mutableStateOf<Talk?>(null)
        private set
    var outbox by mutableStateOf<List<Outgoing>>(emptyList())
        private set

    /** A problem of something the user did, or that nobody asked for. Shown until it is closed. */
    var notice by mutableStateOf<String?>(null)

    val canBack get() = shell?.back == true

    /** Another window can still get answers to an earlier one's messages. */
    private val mine = UUID.randomUUID().toString()
    private var ids = 0
    private val asked = HashMap<String, (Result) -> Unit>()

    /** The entry field of each session: the only place its text is in, so that no second one can bring back an old text. */
    private val fields = mutableStateMapOf<String, TextFieldValue>()

    /** The changes of a field that the core has not taken yet. */
    private val typed = HashMap<String, Int>()

    /** The last message of a session that was refused. Sent again with its id, it cannot arrive twice. */
    private val refused = HashMap<String, Pair<String, String>>()

    fun field(session: String) = fields[session] ?: TextFieldValue()

    suspend fun run() {
        val heard = Channel<String>(Channel.UNLIMITED)
        link.listen { heard.trySend(it) }.use {
            say("attach") { put("contract", CONTRACT) }
            for (text in heard) take(withContext(Dispatchers.Default) { read(text) } ?: continue)
        }
    }

    fun go(path: String) = tell("go") { put("path", path) }
    fun switch(module: String) = tell("switch") { put("module", module) }
    fun back() = tell("back") {}

    /** An action whose problem goes into [notice]. */
    fun act(module: String, action: String, fields: JsonObjectBuilder.() -> Unit = {}) = tell("act", fields = inside(module, action, fields))

    /** Reads the objectives again, such as after the host got another hub. */
    fun reload() = act(DASHBOARD, "reload")

    /** An action whose result the screen needs. */
    suspend fun ask(module: String, action: String, fields: JsonObjectBuilder.() -> Unit = {}): Result {
        val answer = CompletableDeferred<Result>()
        val id = say("act", answer::complete, inside(module, action, fields))
        try {
            return answer.await()
        } finally {
            asked.remove(id)
        }
    }

    /** What the field holds now; to be called on each change. */
    fun type(session: String, value: TextFieldValue) {
        val changed = value.text != field(session).text
        fields[session] = value
        if (!changed) return
        typed[session] = (typed[session] ?: 0) + 1
        say("act", { typed[session] = typed.getValue(session) - 1 }, inside(SESSIONS, "draft") {
            put("session", session)
            put("text", value.text)
        })
    }

    /** The sessions with a message that the core has not taken yet. */
    var sending by mutableStateOf(emptySet<String>())
        private set

    fun canSend(session: String) = field(session).text.isNotBlank() && session !in sending

    /** Sends what the field holds and empties it. The core clears its draft when it takes the message; otherwise the text comes back. */
    fun send(session: String, mode: String) {
        if (!canSend(session)) return
        val text = field(session).text
        val message = refused.remove(session)?.takeIf { it.first == text }?.second ?: UUID.randomUUID().toString()
        sending += session
        fields[session] = TextFieldValue()
        say("act", { result ->
            sending -= session
            result.problem?.let { notice = it.label }
            if (!result.ok) {
                refused[session] = text to message
                val since = field(session).text
                type(session, atEnd(if (since.isEmpty()) text else "$text\n$since"))
            }
        }, inside(SESSIONS, "send") {
            put("session", session)
            put("text", text)
            put("mode", mode)
            put("message", message)
        })
    }

    /** The one that runs, in whichever session. Null: the microphone is closed, and no text is on its way. */
    var dictation by mutableStateOf<Dictation?>(null)
        private set

    /** The name of its session, which is perhaps no longer in the list. */
    var dictationTitle by mutableStateOf<String?>(null)
        private set

    /** The [notice] on the last one, which is over with the next. */
    private var dictationNotice: String? = null

    /** Until [stopDictation] or [dropDictation]. The text goes into the field of this session, and is not sent. */
    fun dictate(session: String) {
        if (!canDictate || dictation != null) return
        if (notice == dictationNotice) notice = null
        dictation = Dictation(session, "starting", "")
        dictationTitle = this.session?.takeIf { it.session == session }?.row?.title
        say("act", { result ->
            dictation = null
            result.problem?.let {
                notice = it.label
                dictationNotice = it.label
            }
            result.text?.let { insert(session, it) }
        }, inside(SESSIONS, "dictate") { put("session", session) })
    }

    fun stopDictation() = act(SESSIONS, "dictated")
    fun dropDictation() = act(SESSIONS, "undictate")

    /** Where the cursor is, or instead of what is selected. */
    private fun insert(session: String, text: String) {
        if (text.isBlank()) return
        val field = field(session)
        val before = field.text.take(field.selection.min)
        val after = field.text.drop(field.selection.max)
        val fresh = before + (if (before.isEmpty() || before.last().isWhitespace()) "" else " ") + text
        type(session, TextFieldValue(fresh + (if (after.firstOrNull()?.isLetterOrDigit() == true) " " else "") + after, TextRange(fresh.length)))
    }

    private fun atEnd(text: String) = TextFieldValue(text, TextRange(text.length))

    private fun inside(module: String, action: String, fields: JsonObjectBuilder.() -> Unit): JsonObjectBuilder.() -> Unit = {
        put("module", module)
        put("action", buildJsonObject {
            put("do", action)
            fields()
        })
    }

    /** The answers are taken on the main thread, so [done] runs there too. */
    private fun tell(what: String, done: () -> Unit = {}, fields: JsonObjectBuilder.() -> Unit) {
        say(what, { result ->
            done()
            result.problem?.let { notice = it.label }
        }, fields)
    }

    private fun say(what: String, answer: ((Result) -> Unit)? = null, fields: JsonObjectBuilder.() -> Unit): String {
        val id = "$mine:${++ids}"
        if (answer != null) asked[id] = answer
        link.say(buildJsonObject {
            put("id", id)
            put("do", what)
            fields()
        }.toString())
        return id
    }

    private fun take(event: Any) {
        when (event) {
            is Shell -> {
                if (event.reset) reset()
                shell = event
            }
            is ObjectiveList -> objectives = event
            is ObjectiveShown -> objective = event
            is Labels -> labels = event
            is Connection -> connection = event
            is SessionList -> sessions = event
            is SessionShown -> session = event
            is Said -> talk = Talk.next(talk, event)
            // One from before what is on its way would take back what was typed or sent since.
            is Draft -> if ((typed[event.session] ?: 0) == 0 && event.session !in sending && event.text != field(event.session).text) {
                fields[event.session] = atEnd(event.text)
            }
            // The text comes with the result of `dictate`.
            is Dictation -> dictation = event.takeIf { it.state != "off" }
            is Messages -> outbox = event.list
            is Trouble -> notice = event.label
            is Result -> asked.remove(event.id)?.invoke(event)
        }
    }

    /** The core started again, perhaps without its computer. It says again what still holds. */
    private fun reset() {
        objectives = null
        objective = null
        connection = null
        sessions = null
        session = null
        talk = null
        outbox = emptyList()
        dictation = null
    }

    private class Messages(val list: List<Outgoing>)
    private class Trouble(val label: String)

    internal companion object {
        /** The version of the app contract the screens are written for. */
        const val CONTRACT = 1
        const val SESSIONS = "sessions"
        const val DASHBOARD = "dashboard"

        /** Null for what these screens do not know. */
        fun read(text: String): Any? {
            val event = Wire.parseToJsonElement(text).jsonObject
            return when (event.word("type")) {
                "shell" -> event.read<Shell>()
                "result" -> event.read<Result>()
                "trouble" -> Trouble(event.getValue("problem").read<Label>().label)
                "part" -> part(event.word("module"), event.getValue("part").jsonObject)
                else -> null
            }
        }

        private fun part(module: String?, part: JsonObject): Any? = when ("$module ${part.word("type")}") {
            "dashboard list" -> part.read<ObjectiveList>()
            "dashboard objective" -> part.read<ObjectiveShown>()
            "sessions labels" -> part.read<Labels>()
            "sessions connection" -> part.getValue("status").read<Connection>()
            "sessions sessions" -> part.read<SessionList>()
            "sessions session" -> part.read<SessionShown>()
            "sessions conversation" -> part.read<Said>()
            "sessions draft" -> part.read<Draft>()
            "sessions dictation" -> part.read<Dictation>()
            "sessions outbox" -> Messages(part.getValue("messages").read())
            else -> null
        }

        private fun JsonObject.word(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
    }
}
