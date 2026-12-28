package ai.hub.app.ui

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// What the screens read of the app contract (session-core/contract/app). Codes stay texts, so a new one is shown with
// its label; MessagesTest holds the names against the schema.

@Serializable
data class Label(val code: String, val label: String)

@Serializable
data class Shell(val modules: List<Entry>, val module: String, val path: String, val route: String, val params: Map<String, String>, val back: Boolean, val reset: Boolean = false) {
    @Serializable
    data class Entry(val id: String, val title: String, val icon: String)
}

@Serializable
data class Result(val id: String, val ok: Boolean, val problem: Label? = null, val text: String? = null)

// The dashboard.

@Serializable
data class Waiting(val id: String, val kind: Label, val reason: String, val session: String? = null)

@Serializable
data class Objective(
    val id: String, val title: String, val path: String, val folder: String, val state: Label, val next: String? = null, val who: Label, val waiting: List<Waiting>,
    val outside: List<Waiting>, val sessions: List<Of>, val main: Main? = null, val coordinator: String,
) {
    @Serializable
    data class Of(val title: String, val state: Label, val path: String, val activeAt: String? = null, val children: Children)

    @Serializable
    data class Children(val total: Int, val running: Int)

    @Serializable
    data class Main(val state: Label, val checked: Boolean, val why: Label? = null, val title: String? = null, val path: String? = null)
}

/** How fresh a part of the dashboard is. */
interface Fresh {
    val current: Boolean
    val problem: Label?
    val stale: Boolean
    val at: String?
    val committedAt: String?
}

@Serializable
data class ObjectiveList(
    override val current: Boolean, override val problem: Label? = null, override val stale: Boolean, override val at: String? = null, override val committedAt: String? = null,
    val filter: Filter, val choices: Choices, val objectives: List<Objective>, val total: Int, val unlinked: Unlinked,
) : Fresh {
    @Serializable
    data class Filter(val who: String? = null, val state: String? = null)

    @Serializable
    data class Choices(val who: List<Choice>, val state: List<Choice>)

    @Serializable
    data class Choice(val code: String, val label: String, val count: Int)

    @Serializable
    data class Unlinked(val label: String, val waiting: List<Waiting>)
}

@Serializable
data class ObjectiveShown(
    override val current: Boolean, override val problem: Label? = null, override val stale: Boolean, override val at: String? = null, override val committedAt: String? = null,
    val id: String, val objective: Objective? = null,
) : Fresh

// Sessions.

@Serializable
data class Labels(
    val states: Map<String, String>, val connection: Map<String, String>, val sync: Map<String, String>, val modes: Map<String, String>, val outgoing: Map<String, String>,
    val tools: Map<String, String>, val groups: Map<String, String>, val groupBy: Map<String, String>, val sort: Map<String, String>, val problems: Map<String, String>,
)

@Serializable
data class Connection(val state: String, val problem: String? = null, val host: Host? = null) {
    @Serializable
    data class Host(val name: String? = null)
}

@Serializable
data class SessionList(val view: View, val current: Boolean) {
    @Serializable
    data class View(val options: Options, val rows: List<Row>, val groups: List<Group>, val total: Int)

    @Serializable
    data class Options(
        val groupBy: String? = null, val sort: String? = null, val text: String? = null, val labels: List<String>? = null, val states: List<String>? = null,
        val workspaces: List<String>? = null, val first: List<String>? = null, val folded: List<String>? = null,
    )

    @Serializable
    data class Group(val key: String, val kind: String, val title: String? = null, val sessions: List<String>, val waiting: Int, val folded: Boolean)
}

@Serializable
data class Row(
    val id: String, val title: String, val provider: String, val model: String? = null, val state: String, val busy: Boolean, val modes: List<String>, val waiting: Boolean,
    val labels: List<String>, val workspace: Workspace? = null, val coordinator: Boolean, val requests: List<Request>, val error: String? = null, val activeAt: String,
    val children: List<Child>, val draft: Boolean,
) {
    @Serializable
    data class Workspace(val name: String)

    @Serializable
    data class Child(val id: String, val title: String, val state: String)
}

@Serializable
data class Request(val id: String, val kind: String, val title: String, val body: String, val questions: List<Question>, val route: String) {
    val asks get() = kind == "question" && questions.isNotEmpty()
}

@Serializable
data class Question(val key: String, val text: String, val options: List<Option>, val multiple: Boolean, val freeText: Boolean, val optional: Boolean) {
    @Serializable
    data class Option(val label: String, val description: String? = null)
}

@Serializable
data class SessionShown(val session: String, val row: Row? = null)

@Serializable
data class Said(val session: String, val state: State, val reset: Boolean, val items: List<Item>, val removed: List<Int>) {
    @Serializable
    data class State(val sync: String, val older: Boolean, val problem: String? = null)
}

@Serializable
data class Item(
    val seq: Int, val at: String, val kind: String, val text: String, val blocks: List<Block>? = null, val from: String? = null, val tool: Tool? = null, val todo: List<Todo>? = null,
) {
    @Serializable
    data class Tool(val name: String, val status: String)

    @Serializable
    data class Todo(val text: String, val done: Boolean)
}

/** One class for all kinds of block; which fields are set follows from [type]. [items] and [rows] differ by it too. */
@Serializable
data class Block(
    val type: String, val spans: List<Span>? = null, val level: Int = 0, val text: String = "", val ordered: Boolean = false, val start: Int = 1, val items: List<Entry>? = null,
    val blocks: List<Block>? = null, val head: List<List<Span>>? = null, val rows: List<List<List<Span>>>? = null,
) {
    @Serializable
    data class Entry(val checked: Boolean? = null, val blocks: List<Block>)
}

@Serializable
data class Span(val text: String, val style: List<String>? = null, val link: String? = null)

@Serializable
data class Draft(val session: String, val text: String)

/** [state] starting, listening, writing or off. [text]: what was understood so far. */
@Serializable
data class Dictation(val session: String, val state: String, val text: String)

@Serializable
data class Outgoing(val id: String, val session: String, val text: String, val state: String, val reason: String? = null, val can: List<String>, val problem: String? = null)

internal val Wire = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal inline fun <reified T> JsonElement.read(): T = Wire.decodeFromJsonElement(kotlinx.serialization.serializer<T>(), this)
