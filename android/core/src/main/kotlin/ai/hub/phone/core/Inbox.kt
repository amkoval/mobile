package ai.hub.phone.core

import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** MESSAGE: a message a session keeps until the user replies or marks it done. */
enum class ItemKind(val wire: String) { PERMISSION("permission"), CLAUDE_CODE("claude_code"), QUESTION("question"), MESSAGE("message") }

/** One thing that waits for the user. `check` ties an answer to exactly this operation or question. */
data class InboxItem(
    val kind: ItemKind,
    val id: String,
    val requestId: String?,
    val check: String,
    val title: String,
    val text: String,
    val risk: String? = null,
    val expiresAtMs: Long? = null,
    /** What to read aloud; only an item with it may be answered by voice. */
    val say: String? = null,
) {
    /** The same item in a later inbox. */
    val key: String get() = listOf(kind.wire, id, requestId.orEmpty(), check).joinToString("/")
    val highRisk: Boolean get() = asks && risk != "low" && risk != "medium"

    /** A permission request: allowed or denied, not answered with text. */
    val asks: Boolean get() = kind == ItemKind.PERMISSION || kind == ItemKind.CLAUDE_CODE
}

data class RunningTask(val id: String, val title: String, val state: String, val progress: String?)

enum class KeyState { APPROVED, PENDING, NONE }

data class Inbox(
    val atMs: Long,
    val bridgeAlive: Boolean,
    val automationsStopped: Boolean,
    val handsFreeUntilMs: Long?,
    val key: KeyState,
    val waiting: List<InboxItem>,
    val running: List<RunningTask>,
) {
    fun handsFree(nowMs: Long) = handsFreeUntilMs != null && handsFreeUntilMs > nowMs

    /** The first line of the widget and the inbox. */
    fun summary(): String = "${waiting.size} waiting · ${running.size} running"

    companion object {
        /** Reads the hub's answer. An item of an unknown kind is left out: this app version cannot answer it. */
        fun parse(text: String): Inbox {
            val o = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("The hub's inbox is not readable.")
            return Inbox(
                atMs = o.time("at") ?: throw IllegalArgumentException("The hub's inbox has no time."),
                bridgeAlive = o.flag("bridge_alive"),
                automationsStopped = o.flag("automations_stopped"),
                handsFreeUntilMs = o.time("hands_free_until"),
                key = KeyState.entries.firstOrNull { it.name.lowercase() == o.string("key") } ?: KeyState.NONE,
                waiting = o.objects("waiting").mapNotNull { i ->
                    val kind = ItemKind.entries.firstOrNull { it.wire == i.string("kind") } ?: return@mapNotNull null
                    InboxItem(
                        kind = kind,
                        id = i.string("id") ?: return@mapNotNull null,
                        requestId = i.string("request_id"),
                        check = i.string("check") ?: return@mapNotNull null,
                        title = i.string("title") ?: "Task",
                        text = i.string("text") ?: "",
                        risk = i.string("risk"),
                        expiresAtMs = i.time("expires_at"),
                        say = i.string("say")?.takeIf { i.string("way") == "say-yes" },
                    )
                },
                running = o.objects("running").mapNotNull { r ->
                    RunningTask(r.string("id") ?: return@mapNotNull null, r.string("title") ?: "Task", r.string("state") ?: "running", r.string("progress"))
                },
            )
        }
    }
}

private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.flag(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull ?: false
private fun JsonObject.time(name: String) = string(name)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
private fun JsonObject.objects(name: String) = (this[name] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

enum class Via(val wire: String) { TAP("tap"), VOICE("voice") }

/** The exact texts the phone signs. The hub checks the signature over these bytes, so they are built in one place. */
object Answers {
    fun decision(item: InboxItem, allow: Boolean, via: Via, atMs: Long): String = signed(via, atMs) {
        require(item.asks) { "Only a request is allowed or denied." }
        put("kind", item.kind.wire)
        put("id", item.id)
        item.requestId?.let { put("request_id", it) }
        put("check", item.check)
        put("decision", if (allow) "allow" else "deny")
    }

    fun reply(item: InboxItem, answer: String, via: Via, atMs: Long): String = signed(via, atMs) {
        require(!item.asks) { "Only a question or a message takes a text answer." }
        put("kind", item.kind.wire)
        put("id", item.id)
        put("check", item.check)
        put("answer", answer)
    }

    /** Closes a message without a reply. */
    fun done(item: InboxItem, atMs: Long): String = signed(Via.TAP, atMs) {
        require(item.kind == ItemKind.MESSAGE) { "Only a message is marked done." }
        put("kind", item.kind.wire)
        put("id", item.id)
        put("check", item.check)
        put("done", true)
    }

    /** Only ever by a tap. */
    fun handsFree(on: Boolean, atMs: Long): String = signed(Via.TAP, atMs) {
        put("kind", "hands_free")
        put("on", on)
    }

    private fun signed(via: Via, atMs: Long, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("v", 1)
        put("at", atMs)
        put("via", via.wire)
        body()
    }.toString()
}
