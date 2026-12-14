package ai.hub.phone.core

import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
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

    private fun post(path: String, body: JsonObject, allow: Set<Int> = emptySet()): Int {
        val conn = URI(Pairing.normalize(pairing.hubUrl) + path).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer ${pairing.key}")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            if (status in 200..299 || status in allow) return status
            val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()?.take(200) ?: ""
            throw HubError(status, if (status == 401) "The hub refused the phone key." else "The hub answered HTTP $status $detail".trim())
        } finally {
            conn.disconnect()
        }
    }
}

