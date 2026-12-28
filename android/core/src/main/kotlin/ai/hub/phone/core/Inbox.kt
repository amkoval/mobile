package ai.hub.phone.core

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest

/**
 * MESSAGE: a message a session keeps until the user replies or marks it done.
 * CODE: a sign-in on the home computer waits for the code that a page shows: see [SignInCode].
 */
enum class ItemKind(val wire: String) { PERMISSION("permission"), CLAUDE_CODE("claude_code"), QUESTION("question"), MESSAGE("message"), CODE("code") }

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
    /** A command that only the key for commands may allow, with the fingerprint or PIN. */
    val confirm: Boolean = false,
    /** Of a code: the page that shows it, and the key to seal it with. */
    val url: String? = null,
    val publicKey: String? = null,
) {
    /** The same item in a later inbox. */
    val key: String get() = listOf(kind.wire, id, requestId.orEmpty(), check).joinToString("/")
    val highRisk: Boolean get() = asks && (confirm || risk != "low" && risk != "medium")

    /** `check` is the hash of a command's text: false when the text shown is not the one the home computer wrote. */
    val intact: Boolean get() = !confirm || check == sha256(text)

    /** A permission request: allowed or denied, not answered with text. */
    val asks: Boolean get() = kind == ItemKind.PERMISSION || kind == ItemKind.CLAUDE_CODE
}

/** A command that needed the phone, and how it ended. */
data class CommandRun(val id: String, val title: String, val command: String, val state: String, val askedBy: String, val requestedAtMs: Long?, val outcome: String?, val output: String?)

data class RunningTask(val id: String, val title: String, val state: String, val progress: String?)

enum class KeyState { APPROVED, PENDING, NONE }

/** The number of a phone key, which the user compares when the admin service is installed. Its first 8 characters are the hub's code. */
object KeyNumber {
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789"

    fun of(publicKey: String): String = digest(publicKey).take(20).joinToString("") { ALPHABET[(it.toInt() and 0xff) % ALPHABET.length].toString() }
}

private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
private fun sha256(text: String) = digest(text).joinToString("") { "%02x".format(it) }

data class Inbox(
    val atMs: Long,
    val bridgeAlive: Boolean,
    val automationsStopped: Boolean,
    val handsFreeUntilMs: Long?,
    val key: KeyState,
    val waiting: List<InboxItem>,
    val running: List<RunningTask>,
    /** The key for commands; null: this hub does not know such a key. */
    val confirmKey: KeyState? = null,
    val commands: List<CommandRun> = emptyList(),
) {
    fun handsFree(nowMs: Long) = handsFreeUntilMs != null && handsFreeUntilMs > nowMs

    /** The first line of the widget and the inbox. */
    fun summary(): String = "${waiting.size} waiting · ${running.size} running"

    companion object {
        /** Reads the hub's answer. An item of an unknown kind is left out: this app version cannot answer it. */
        fun parse(text: String): Inbox {
            val o = jsonObject(text, "The hub's inbox is not readable.")
            fun key(name: String) = KeyState.entries.firstOrNull { it.name.lowercase() == o.string(name) }
            return Inbox(
                atMs = o.time("at") ?: throw IllegalArgumentException("The hub's inbox has no time."),
                bridgeAlive = o.flag("bridge_alive") ?: false,
                automationsStopped = o.flag("automations_stopped") ?: false,
                handsFreeUntilMs = o.time("hands_free_until"),
                key = key("key") ?: KeyState.NONE,
                waiting = o.objects("waiting").mapNotNull { i ->
                    val kind = ItemKind.entries.firstOrNull { it.wire == i.string("kind") } ?: return@mapNotNull null
                    val confirm = i.flag("confirm") == true
                    InboxItem(
                        kind = kind,
                        id = i.string("id") ?: return@mapNotNull null,
                        requestId = i.string("request_id"),
                        check = i.string("check") ?: return@mapNotNull null,
                        title = i.string("title") ?: "Task",
                        text = i.string("text") ?: "",
                        risk = i.string("risk"),
                        expiresAtMs = i.time("expires_at"),
                        say = i.string("say")?.takeIf { i.string("way") == "say-yes" && !confirm },
                        confirm = confirm,
                        url = i.string("url"),
                        publicKey = i.string("public_key"),
                    )
                },
                running = o.objects("running").mapNotNull { r ->
                    RunningTask(r.string("id") ?: return@mapNotNull null, r.string("title") ?: "Task", r.string("state") ?: "running", r.string("progress"))
                },
                confirmKey = key("confirm_key"),
                commands = o.objects("commands").mapNotNull { c ->
                    CommandRun(
                        id = c.string("id") ?: return@mapNotNull null,
                        title = c.string("title") ?: "Task",
                        command = c.string("command") ?: "",
                        state = c.string("state") ?: "",
                        askedBy = c.string("asked_by") ?: "",
                        requestedAtMs = c.time("requested_at"),
                        outcome = c.string("outcome"),
                        output = c.string("output"),
                    )
                },
            )
        }
    }
}

enum class Via(val wire: String) { TAP("tap"), VOICE("voice") }

/** The exact texts the phone signs. The hub checks the signature over these bytes, so they are built in one place. */
object Answers {
    fun decision(item: InboxItem, allow: Boolean, via: Via, atMs: Long): String = signed(via, atMs) {
        require(item.asks) { "Only a request is allowed or denied." }
        if (item.confirm && allow) {
            require(via == Via.TAP) { "A command is allowed only by a tap." }
            require(item.intact) { "The text of this command was changed on its way." }
        }
        put("kind", item.kind.wire)
        put("id", item.id)
        item.requestId?.let { put("request_id", it) }
        put("check", item.check)
        put("decision", if (allow) "allow" else "deny")
    }

    fun reply(item: InboxItem, answer: String, via: Via, atMs: Long): String = signed(via, atMs) {
        require(item.kind == ItemKind.QUESTION || item.kind == ItemKind.MESSAGE) { "Only a question or a message takes a text answer." }
        put("kind", item.kind.wire)
        put("id", item.id)
        put("check", item.check)
        put("answer", answer)
    }

    /** [sealed] comes from [SignInCode.seal]: the code itself is never sent. */
    fun code(item: InboxItem, sealed: String, atMs: Long): String = signed(Via.TAP, atMs) {
        require(item.kind == ItemKind.CODE) { "This does not wait for a code." }
        put("kind", item.kind.wire)
        put("id", item.id)
        put("check", item.check)
        put("sealed", sealed)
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

    /** The projects by id, the first one first; none ends the order. */
    fun limitsOrder(projects: List<String>, atMs: Long): String = signed(Via.TAP, atMs) {
        put("kind", "limits_order")
        put("projects", JsonArray(projects.map { JsonPrimitive(it) }))
    }

    /** Raises the limits for [day], the day at home that the shown limits are of. */
    fun limitsRaise(day: String, to: Amounts, atMs: Long): String = signed(Via.TAP, atMs) {
        put("kind", "limits_raise")
        put("day", day)
        put("units", to.units)
        put("running", to.running)
    }

    fun limitsRaiseEnd(atMs: Long): String = signed(Via.TAP, atMs) { put("kind", "limits_raise_end") }

    private fun signed(via: Via, atMs: Long, body: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("v", 1)
        put("at", atMs)
        put("via", via.wire)
        body()
    }.toString()
}
