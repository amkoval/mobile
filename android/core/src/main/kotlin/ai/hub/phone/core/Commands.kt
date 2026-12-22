package ai.hub.phone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** One command from the hub's push (data message fields, all strings). */
data class Command(val id: String, val tool: String, val args: JsonObject, val expiresAtMs: Long)

sealed interface Received {
    data class Run(val command: Command) : Received
    /** Too late: the hub has given up, so running it now (such as a call) would surprise the user. */
    data class Expired(val id: String) : Received
    /** A notification for the user (notify_user, task notices). `waiting`: a kept message, which opens Waiting for you. */
    data class Notice(val id: String, val title: String, val text: String, val waiting: Boolean = false) : Received
    /** Something waits for the user, or no longer does: read the inbox again. */
    data class InboxChanged(val urgent: Boolean) : Received
    /** Not a command of ours, or malformed. */
    data object Ignore : Received
}

object Commands {
    const val TYPE = "ai_hub_command"

    const val NOTICE = "ai_hub_notice"
    const val INBOX = "ai_hub_inbox"

    fun parse(data: Map<String, String>, nowMs: Long): Received {
        if (data["type"] == NOTICE) {
            val text = data["text"]?.takeIf { it.isNotBlank() } ?: return Received.Ignore
            return Received.Notice(data["id"] ?: text.hashCode().toString(), data["title"]?.takeIf { it.isNotBlank() }?.take(80) ?: "AI Hub", text.take(1000), data["open"] == "waiting")
        }
        if (data["type"] == INBOX) return Received.InboxChanged(data["urgent"] == "true")
        if (data["type"] != TYPE) return Received.Ignore
        val id = data["id"]?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return Received.Ignore
        val tool = data["tool"]?.takeIf { it.startsWith("phone_") } ?: return Received.Ignore
        val expires = data["expires_at"]?.toLongOrNull() ?: return Received.Ignore
        val args = try {
            Json.parseToJsonElement(data["args"] ?: "{}") as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return Received.Ignore
        if (nowMs > expires) return Received.Expired(id)
        return Received.Run(Command(id, tool, args, expires))
    }
}
