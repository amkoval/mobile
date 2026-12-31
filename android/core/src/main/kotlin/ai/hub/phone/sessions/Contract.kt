package ai.hub.phone.sessions

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.modules.SerializersModule

// The messages of session-core/contract/v1.schema.json in Kotlin; ContractTest compares the two. What the fields mean
// is said there. Times are ISO 8601 in UTC.

/** The version of the contract these types are written for. */
const val CONTRACT = 1

@Serializable
enum class ProblemCode {
    @SerialName("not_connected") NOT_CONNECTED,
    @SerialName("bad_pairing") BAD_PAIRING,
    @SerialName("password_required") PASSWORD_REQUIRED,
    @SerialName("wrong_password") WRONG_PASSWORD,
    @SerialName("insecure") INSECURE,
    @SerialName("incompatible") INCOMPATIBLE,
    @SerialName("not_found") NOT_FOUND,
    @SerialName("refused") REFUSED,
    @SerialName("use_hub") USE_HUB,
    @SerialName("bad_command") BAD_COMMAND,
    @SerialName("wrong_contract") WRONG_CONTRACT,
}

@Serializable
enum class SessionState {
    @SerialName("needs_input") NEEDS_INPUT,
    @SerialName("failed") FAILED,
    @SerialName("running") RUNNING,
    @SerialName("attention") ATTENTION,
    @SerialName("done") DONE,
}

/** NOW joins the running turn or starts one, INTERRUPT stops it first, AFTER waits for its end. */
@Serializable
enum class SendMode {
    @SerialName("now") NOW,
    @SerialName("interrupt") INTERRUPT,
    @SerialName("after") AFTER,
}

@Serializable
data class Question(val key: String, val text: String, val options: List<Option>, val multiple: Boolean, val freeText: Boolean, val optional: Boolean) {
    @Serializable
    data class Option(val label: String, val description: String? = null)
}

@Serializable
data class PermissionRequest(
    val id: String,
    val kind: Kind,
    val title: String,
    /** The whole text to decide on. Show all of it. */
    val body: String,
    val actions: List<Action>,
    val questions: List<Question>,
    val route: Route,
) {
    @Serializable
    enum class Kind {
        @SerialName("tool") TOOL,
        @SerialName("plan") PLAN,
        @SerialName("question") QUESTION,
        @SerialName("mode") MODE,
        @SerialName("other") OTHER,
    }

    /** HUB: it belongs to an AI Hub task and is answered on AI Hub's signed way, not with [Sessions.answer]. */
    @Serializable
    enum class Route {
        @SerialName("here") HERE,
        @SerialName("hub") HUB,
    }

    @Serializable
    data class Action(val id: String, val label: String, val allow: Boolean, val danger: Boolean)
}

@Serializable
data class Row(
    val id: String,
    val title: String,
    val provider: String,
    val model: String?,
    val state: SessionState,
    val busy: Boolean,
    val modes: List<SendMode>,
    val waiting: Boolean,
    val waitingSince: String?,
    val labels: List<String>,
    val project: Project?,
    val workspace: Workspace?,
    val parent: String?,
    val hubTask: String?,
    val coordinator: Boolean,
    val internal: Boolean,
    val requests: List<PermissionRequest>,
    val error: String?,
    val createdAt: String,
    val activeAt: String,
    val children: List<Child>,
    val draft: Boolean,
) {
    @Serializable
    data class Project(val key: String, val name: String)

    @Serializable
    data class Workspace(val id: String, val name: String)

    @Serializable
    data class Child(val id: String, val title: String, val state: SessionState)
}

@Serializable
enum class GroupBy {
    @SerialName("label") LABEL,
    @SerialName("workspace") WORKSPACE,
    @SerialName("project") PROJECT,
    @SerialName("state") STATE,
    @SerialName("none") NONE,
}

@Serializable
enum class SortBy {
    @SerialName("activity") ACTIVITY,
    @SerialName("title") TITLE,
    @SerialName("created") CREATED,
}

@Serializable
data class ViewOptions(
    val groupBy: GroupBy? = null,
    val sort: SortBy? = null,
    val text: String? = null,
    val labels: List<String>? = null,
    val states: List<SessionState>? = null,
    val workspaces: List<String>? = null,
    val first: List<String>? = null,
    val folded: List<String>? = null,
)

@Serializable
data class Group(val key: String, val kind: Kind, val title: String?, val sessions: List<String>, val waiting: Int, val folded: Boolean) {
    @Serializable
    enum class Kind {
        @SerialName("waiting") WAITING,
        @SerialName("label") LABEL,
        @SerialName("workspace") WORKSPACE,
        @SerialName("project") PROJECT,
        @SerialName("state") STATE,
        @SerialName("none") NONE,
    }
}

/** The list as it is to be drawn: [groups] in their order, each naming its rows by id. */
@Serializable
data class SessionView(val options: ViewOptions, val rows: List<Row>, val groups: List<Group>, val total: Int, val choices: Choices) {
    @Serializable
    data class Choices(val labels: List<Label>, val workspaces: List<Workspace>)

    @Serializable
    data class Label(val label: String, val count: Int)

    @Serializable
    data class Workspace(val id: String, val name: String, val count: Int)
}

@Serializable
data class Span(val text: String, val style: List<Style>? = null, val link: String? = null) {
    @Serializable
    enum class Style {
        @SerialName("bold") BOLD,
        @SerialName("italic") ITALIC,
        @SerialName("strike") STRIKE,
        @SerialName("code") CODE,
    }
}

/** Formatted text, already read from Markdown. */
@Serializable
sealed interface Block {
    @Serializable
    @SerialName("text")
    data class Text(val spans: List<Span>) : Block

    @Serializable
    @SerialName("heading")
    data class Heading(val level: Int, val spans: List<Span>) : Block

    @Serializable
    @SerialName("code")
    data class Code(val language: String, val text: String) : Block

    @Serializable
    @SerialName("list")
    data class Listing(val ordered: Boolean, val start: Int, val items: List<Entry>) : Block {
        @Serializable
        data class Entry(val checked: Boolean? = null, val blocks: List<Block>)
    }

    @Serializable
    @SerialName("quote")
    data class Quote(val blocks: List<Block>) : Block

    @Serializable
    @SerialName("table")
    data class Table(val align: List<Align?>, val head: List<List<Span>>, val rows: List<List<List<Span>>>) : Block {
        @Serializable
        enum class Align {
            @SerialName("left") LEFT,
            @SerialName("center") CENTER,
            @SerialName("right") RIGHT,
        }
    }

    @Serializable
    @SerialName("rule")
    data object Rule : Block
}

@Serializable
data class Item(
    val seq: Int,
    val at: String,
    val turn: String?,
    val kind: Kind,
    val text: String,
    /** Set for AGENT and MESSAGE: draw these instead of [text]. */
    val blocks: List<Block>? = null,
    val from: String? = null,
    val tool: Tool? = null,
    val todo: List<Todo>? = null,
) {
    @Serializable
    enum class Kind {
        @SerialName("me") ME,
        @SerialName("agent") AGENT,
        @SerialName("thinking") THINKING,
        @SerialName("tool") TOOL,
        @SerialName("message") MESSAGE,
        @SerialName("todo") TODO,
        @SerialName("error") ERROR,
        @SerialName("notice") NOTICE,
        @SerialName("compaction") COMPACTION,
        @SerialName("other") OTHER,
    }

    @Serializable
    data class Tool(
        val name: String,
        val status: Status,
        /** How long it took, when that is known. */
        val ms: Int? = null,
    ) {
        @Serializable
        enum class Status {
            @SerialName("running") RUNNING,
            @SerialName("completed") COMPLETED,
            @SerialName("failed") FAILED,
            @SerialName("canceled") CANCELED,
        }
    }

    @Serializable
    data class Todo(val text: String, val done: Boolean)
}

@Serializable
data class Outgoing(
    val id: String,
    val session: String,
    val text: String,
    val mode: SendMode,
    val images: Int,
    val state: State,
    val reason: Reason? = null,
    /** What can be done with it now: [Sessions.release], [Sessions.resend], [Sessions.discard]. */
    val can: List<Can>,
    val problem: String? = null,
    val at: String,
) {
    @Serializable
    enum class State {
        @SerialName("waiting") WAITING,
        @SerialName("held") HELD,
        @SerialName("sending") SENDING,
        @SerialName("failed") FAILED,
        @SerialName("unknown") UNKNOWN,
    }

    @Serializable
    enum class Reason {
        @SerialName("turn") TURN,
        @SerialName("request") REQUEST,
    }

    @Serializable
    enum class Can {
        @SerialName("release") RELEASE,
        @SerialName("resend") RESEND,
        @SerialName("discard") DISCARD,
    }
}

@Serializable
data class ConnectionStatus(val state: State, val problem: ProblemCode? = null, val retryAt: String? = null, val host: Computer? = null, val readOnly: Boolean? = null) {
    @Serializable
    enum class State {
        @SerialName("off") OFF,
        @SerialName("connecting") CONNECTING,
        @SerialName("online") ONLINE,
        @SerialName("offline") OFFLINE,
        @SerialName("refused") REFUSED,
    }

    @Serializable
    data class Computer(val name: String?, val version: String?)
}

@Serializable
data class ConversationState(val sync: Sync, val older: Boolean, val problem: ProblemCode? = null) {
    @Serializable
    enum class Sync {
        @SerialName("loading") LOADING,
        @SerialName("live") LIVE,
        @SerialName("behind") BEHIND,
        @SerialName("gone") GONE,
    }
}

/** [data] is base64. */
@Serializable
data class Image(val data: String, val mimeType: String)

@Serializable
data class Found(val places: List<Place>, val more: Boolean) {
    @Serializable
    data class Place(val seq: Int, val by: By)

    @Serializable
    enum class By {
        @SerialName("me") ME,
        @SerialName("agent") AGENT,
    }
}

@Serializable
internal sealed interface Event {
    @Serializable
    @SerialName("ready")
    data class Ready(val contract: Int, val paseo: String) : Event

    @Serializable
    @SerialName("connection")
    data class Connection(val status: ConnectionStatus) : Event

    @Serializable
    @SerialName("sessions")
    data class Listed(val view: SessionView, val current: Boolean) : Event

    @Serializable
    @SerialName("session")
    data class Opened(val session: String, val row: Row?) : Event

    @Serializable
    @SerialName("conversation")
    data class Talk(val session: String, val state: ConversationState, val reset: Boolean, val items: List<Item>, val removed: List<Int>) : Event

    @Serializable
    @SerialName("draft")
    data class Draft(val session: String, val text: String) : Event

    @Serializable
    @SerialName("outbox")
    data class Outbox(val messages: List<Outgoing>) : Event

    @Serializable
    @SerialName("save")
    data class Save(val key: String, val value: String?) : Event

    /** Both kinds of result; [problem] is set when it is not [ok]. */
    @Serializable
    @SerialName("result")
    data class Result(
        val id: String,
        val ok: Boolean,
        val text: String? = null,
        val message: String? = null,
        val seq: Int? = null,
        val found: Found? = null,
        val problem: ProblemCode? = null,
    ) : Event

    /** An event that a newer core of the same contract has and this app does not know. */
    @Serializable
    data object Unknown : Event
}

/** What the app is to the computer. The daemon knows these three only. */
@Serializable
enum class ClientType {
    @SerialName("mobile") MOBILE,
    @SerialName("browser") BROWSER,
    @SerialName("cli") CLI,
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("do")
internal sealed interface Command {
    val id: String

    @Serializable
    @SerialName("start")
    data class Start(override val id: String, val contract: Int, val saved: Map<String, String>? = null) : Command

    /** No data class: it must not print its link and password. */
    @Serializable
    @SerialName("connect")
    class Connect(override val id: String, val offer: String? = null, val url: String? = null, val password: String? = null, val clientId: String, val clientType: ClientType? = null, val readOnly: Boolean? = null) : Command

    @Serializable
    @SerialName("disconnect")
    data class Disconnect(override val id: String) : Command

    @Serializable
    @SerialName("forget")
    data class Forget(override val id: String) : Command

    @Serializable
    @SerialName("wake")
    data class Wake(override val id: String) : Command

    @Serializable
    @SerialName("background")
    data class Background(override val id: String) : Command

    @Serializable
    @SerialName("view")
    data class SetView(override val id: String, val view: ViewOptions) : Command

    @Serializable
    @SerialName("open")
    data class Open(override val id: String, val session: String) : Command

    @Serializable
    @SerialName("close")
    data class Close(override val id: String) : Command

    @Serializable
    @SerialName("older")
    data class Older(override val id: String) : Command

    @Serializable
    @SerialName("detail")
    data class Detail(override val id: String, val seq: Int) : Command

    @Serializable
    @SerialName("speech")
    data class Speech(override val id: String, val seq: Int) : Command

    @Serializable
    @SerialName("find")
    data class Find(override val id: String, val text: String) : Command

    @Serializable
    @SerialName("reveal")
    data class Reveal(override val id: String, val seq: Int) : Command

    @Serializable
    @SerialName("draft")
    data class Draft(override val id: String, val session: String, val text: String) : Command

    @Serializable
    @SerialName("send")
    data class Send(
        override val id: String,
        val session: String,
        val text: String,
        val mode: SendMode? = null,
        val images: List<Image>? = null,
        val message: String? = null,
        val again: Boolean? = null,
    ) : Command

    @Serializable
    @SerialName("release")
    data class Release(override val id: String, val message: String) : Command

    @Serializable
    @SerialName("resend")
    data class Resend(override val id: String, val message: String) : Command

    @Serializable
    @SerialName("discard")
    data class Discard(override val id: String, val message: String) : Command

    @Serializable
    @SerialName("answer")
    data class Answer(
        override val id: String,
        val session: String,
        val request: String,
        val allow: Boolean,
        val action: String? = null,
        val note: String? = null,
        val answers: Map<String, String>? = null,
    ) : Command

    @Serializable
    @SerialName("stop")
    data class Stop(override val id: String, val session: String) : Command

    @Serializable
    @SerialName("seen")
    data class Seen(override val id: String, val session: String) : Command
}

internal val Wire = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    serializersModule = SerializersModule {
        polymorphicDefaultDeserializer(Event::class) { Event.Unknown.serializer() }
    }
}
