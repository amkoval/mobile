package ai.hub.phone.app

import ai.hub.phone.sessions.PermissionRequest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.modules.SerializersModule

// The host's side of session-core/contract/app/v1.schema.json in Kotlin; AppContractTest compares the two. What the
// fields mean is said there. The messages of the interface are not typed here: the host passes them on.

/** The version of the app contract these types are written for. */
const val APP_CONTRACT = 1

@Serializable
enum class Platform {
    @SerialName("android") ANDROID,
    @SerialName("windows") WINDOWS,
}

/** Why the host could not answer. */
@Serializable
enum class AskProblem {
    @SerialName("unavailable") UNAVAILABLE,

    /** The user has not connected this app to the hub. */
    @SerialName("no_hub") NO_HUB,
    @SerialName("unreachable") UNREACHABLE,

    /** The hub was reached, but has not been told yet. */
    @SerialName("not_known") NOT_KNOWN,
    @SerialName("refused") REFUSED,

    /** Too little for a dictation. */
    @SerialName("low_memory") LOW_MEMORY,
    @SerialName("failed") FAILED,
}

@Serializable
enum class Permission {
    @SerialName("microphone") MICROPHONE,
    @SerialName("notifications") NOTIFICATIONS,
}

/** What the approval window is about. Of what is at the hub, the core only says which: the host reads it there. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("where")
sealed interface About {
    /** An entry of `GET /phone/inbox`. Several can have the same [id], with another [requestId]. */
    @Serializable
    @SerialName("inbox")
    data class Inbox(val id: String, val requestId: String? = null) : About

    /** A recorded item, which is not in that inbox. The hub also has the `check` that an answer needs. */
    @Serializable
    @SerialName("item")
    data class Item(val id: String) : About

    /** What a provider asks within a session. The hub does not know of it: see [AppHost.decide]. */
    @Serializable
    @SerialName("session")
    data class Session(val session: String, val title: String, val request: PermissionRequest) : About

    /** Of a newer core. */
    @Serializable
    data object Unknown : About
}

@Serializable
data class InterfaceChoice(val choices: List<Choice>, val now: String, val next: String) {
    @Serializable
    data class Choice(val id: String, val title: String)
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("service")
internal sealed interface Ask {
    @Serializable
    @SerialName("objectives")
    data object Objectives : Ask

    @Serializable
    @SerialName("inbox")
    data object Inbox : Ask

    @Serializable
    @SerialName("schedules")
    data object Schedules : Ask

    @Serializable
    @SerialName("workspaces")
    data object Workspaces : Ask

    @Serializable
    @SerialName("link")
    data class Link(val url: String) : Ask

    @Serializable
    @SerialName("review")
    data class Review(val about: About) : Ask

    @Serializable
    @SerialName("permission")
    data class Allowed(val permission: Permission) : Ask

    @Serializable
    @SerialName("interface")
    data class Interface(val next: String? = null) : Ask

    @Serializable
    @SerialName("microphone")
    data class Sound(val open: Boolean) : Ask

    @Serializable
    @SerialName("dictation")
    data object Dictation : Ask

    /** One named call for the agents in folders. No screen of this app asks for them yet. */
    @Serializable
    @SerialName("hub")
    data class Hub(val call: JsonObject) : Ask

    /** One request signed as a source of the hub. This app has no key for it, and never says that it has. */
    @Serializable
    @SerialName("source")
    data class Source(val call: JsonObject) : Ask

    /** A service of a newer core. */
    @Serializable
    data object Unknown : Ask
}

@Serializable
internal sealed interface HostEvent {
    @Serializable
    @SerialName("ready")
    data class Ready(val contract: Int, val sessions: Int, val paseo: String) : HostEvent

    @Serializable
    @SerialName("interface")
    data class Interface(val message: JsonObject) : HostEvent

    @Serializable
    @SerialName("ask")
    data class Asked(val id: String, val module: String, val ask: Ask) : HostEvent

    @Serializable
    @SerialName("save")
    data class Save(val key: String, val value: String?) : HostEvent

    /** Of a command of the host. */
    @Serializable
    @SerialName("result")
    data class Result(val id: String, val ok: Boolean, val problem: Trouble? = null) : HostEvent

    @Serializable
    data object Unknown : HostEvent
}

/** The code stays a text: the host only shows the [label]. */
@Serializable
internal data class Trouble(val code: String, val label: String)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("do")
internal sealed interface HostCommand {
    @Serializable
    @SerialName("start")
    class Start(val id: String, val contract: Int, val platform: Platform, val saved: Map<String, String>? = null) : HostCommand

    @Serializable
    @SerialName("window")
    class Window(val id: String, val shown: Boolean) : HostCommand

    @Serializable
    @SerialName("open")
    class Open(val id: String, val path: String) : HostCommand

    @Serializable
    @SerialName("stop")
    class Stop(val id: String) : HostCommand

    /** [command] is one of the session contract without its id. It can hold the pairing link: never log it. */
    @Serializable
    @SerialName("tell")
    class Tell(val id: String, val module: String, val command: JsonObject) : HostCommand

    @Serializable
    @SerialName("interface")
    class Interface(val message: JsonElement, val again: Boolean? = null) : HostCommand

    @Serializable
    @SerialName("answer")
    class Answer(val ask: String, val ok: Boolean, val value: JsonElement? = null, val problem: AskProblem? = null) : HostCommand
}

internal val AppWire = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    serializersModule = SerializersModule {
        polymorphicDefaultDeserializer(HostEvent::class) { HostEvent.Unknown.serializer() }
        polymorphicDefaultDeserializer(Ask::class) { Ask.Unknown.serializer() }
        polymorphicDefaultDeserializer(About::class) { About.Unknown.serializer() }
    }
}
