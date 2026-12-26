package ai.hub.phone.core

import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Hub URL and phone key, as typed into the app or from an aihub://pair link. */
data class Pairing(val hubUrl: String, val key: String) {
    init {
        require(key.length >= 24) { "The phone key must have at least 24 characters." }
        val uri = try { URI(hubUrl) } catch (e: Exception) { throw IllegalArgumentException("\"$hubUrl\" is not a URL.") }
        val local = uri.host == "localhost" || uri.host == "127.0.0.1" || uri.host == "10.0.2.2"
        require(uri.scheme == "https" || (uri.scheme == "http" && local)) { "The hub URL must start with https://." }
    }

    companion object {
        /** aihub://pair?url=<hub base URL>&key=<phone key> */
        fun fromLink(link: String): Pairing {
            val uri = URI(link)
            require(uri.scheme == "aihub" && uri.host == "pair") { "Not an AI Hub pairing link." }
            val params = (uri.rawQuery ?: "").split("&").filter { it.contains("=") }.associate {
                val (k, v) = it.split("=", limit = 2)
                k to URLDecoder.decode(v, "UTF-8")
            }
            return Pairing(normalize(params["url"] ?: ""), params["key"] ?: "")
        }

        /** The base URL without a trailing slash or /mcp, as people may paste the connector URL. */
        fun normalize(url: String): String = url.trim().trimEnd('/').removeSuffix("/mcp")
    }
}

/** Talks to the hub's /phone routes; outbound HTTPS only. */
class HubClient(private val pairing: Pairing, private val timeoutMs: Int = 10_000) {
    class HubError(val status: Int, message: String) : Exception(message)

    companion object {
        /** The hub waits up to 45 s for the home machine. */
        const val SESSIONS_TIMEOUT_MS = 60_000
    }

    fun register(fcmToken: String, device: String, appVersion: String) {
        post("/phone/register", buildJsonObject {
            put("token", fcmToken)
            put("device", device)
            put("app_version", appVersion)
        })
    }

    /** Returns the HTTP status; 409 means the hub had already given up on the command. */
    fun postResult(id: String, outcome: Outcome): Int =
        post("/phone/result", buildJsonObject {
            put("id", id)
            put("ok", outcome.ok)
            put("text", outcome.text.take(4000))
            outcome.data?.let { put("data", it) }
        }, allow = setOf(404, 409))

    /** The version of the hub this phone is connected to, or null when it does not say. */
    fun version(): String? = field(request("GET", "/healthz", null).second, "version")

    /** What waits for the user and what runs, as the hub's JSON (see [Inbox.parse]). */
    fun inbox(): String = request("GET", "/phone/inbox", null).second

    /** What the hub knows of this phone's signing key: the code that the user approves in a chat, and whether they did. */
    data class Enrolled(val code: String, val approved: Boolean)

    /** Hands in the phone's public key; harmless to repeat. */
    fun enrollKey(publicKey: String, device: String): Enrolled {
        val (_, text) = request("POST", "/phone/key", buildJsonObject {
            put("public_key", publicKey)
            put("device", device)
        })
        return Enrolled(field(text, "code") ?: throw HubError(200, "The hub gave no code."), field(text, "state") == "approved")
    }

    /** Sends a signed answer; the second value is what the hub says to it, also when it refuses. */
    fun answer(payload: String, signature: String): Pair<Boolean, String> {
        val (status, text) = request("POST", "/phone/answer", buildJsonObject {
            put("payload", payload)
            put("signature", signature)
        }, allow = setOf(400, 403, 409))
        return (status in 200..299) to (field(text, "text") ?: "The hub answered HTTP $status.")
    }

    /** The hub's review of the sessions it started; the home machine answers it, so it may take a while. */
    fun sessions(idleDays: Int = 3): SessionReview {
        val (status, text) = request("GET", "/phone/sessions?idle_days=$idleDays", null, allow = setOf(400, 502, 504), timeout = SESSIONS_TIMEOUT_MS)
        if (status !in 200..299) throw HubError(status, field(text, "error") ?: "The hub answered HTTP $status.")
        return SessionReview.parse(text)
    }

    /** Archives the named sessions, or every dead one with [dead]. A refusal names its reason. */
    fun archiveSessions(ids: List<String>, dead: Boolean = false): ArchiveResult {
        val body = buildJsonObject {
            if (dead) put("dead", true) else put("ids", JsonArray(ids.map { JsonPrimitive(it) }))
        }
        val (status, text) = request("POST", "/phone/sessions/archive", body, allow = setOf(400, 502, 504), timeout = SESSIONS_TIMEOUT_MS)
        if (status !in 200..299) throw HubError(status, field(text, "error") ?: "The hub answered HTTP $status.")
        return ArchiveResult.parse(text)
    }

    /** Marks a session "manual cleanup only" ([keep]) or takes the mark off. A refusal (HTTP 409) throws with the hub's reason. */
    fun keepSession(id: String, keep: Boolean): KeepResult {
        val body = buildJsonObject {
            put("id", id)
            put("keep", keep)
        }
        val (status, text) = request("POST", "/phone/sessions/keep", body, allow = setOf(400, 409, 502, 504), timeout = SESSIONS_TIMEOUT_MS)
        if (status !in 200..299) throw HubError(status, field(text, "error") ?: "The hub answered HTTP $status.")
        return KeepResult.parse(text)
    }

    private fun field(text: String, name: String): String? =
        runCatching { ((Json.parseToJsonElement(text) as JsonObject)[name] as? JsonPrimitive)?.contentOrNull }.getOrNull()

    private fun post(path: String, body: JsonObject, allow: Set<Int> = emptySet()): Int = request("POST", path, body, allow).first

    private fun request(method: String, path: String, body: JsonObject?, allow: Set<Int> = emptySet(), timeout: Int = timeoutMs): Pair<Int, String> {
        val conn = URI(Pairing.normalize(pairing.hubUrl) + path).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = maxOf(timeoutMs, timeout)
            conn.setRequestProperty("Authorization", "Bearer ${pairing.key}")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status < 400) conn.inputStream else conn.errorStream
            val text = runCatching { stream?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            if (status in 200..299 || status in allow) return status to text
            throw HubError(status, if (status == 401) "The hub refused the phone key." else "The hub answered HTTP $status ${text.take(200)}".trim())
        } finally {
            conn.disconnect()
        }
    }
}
