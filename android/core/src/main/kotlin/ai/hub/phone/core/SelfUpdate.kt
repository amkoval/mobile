package ai.hub.phone.core

import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** The newest published version, as the JSON file next to the APK names it. */
data class Published(val versionCode: Long, val versionName: String, val url: String, val sha256: String) {
    companion object {
        fun parse(text: String): Published {
            val o = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: throw ActionError("The update information is not readable.")
            fun field(name: String) = o[name] as? JsonPrimitive
            return Published(
                field("version_code")?.longOrNull ?: throw ActionError("The update information has no version."),
                field("version_name")?.contentOrNull ?: "?",
                field("url")?.contentOrNull ?: throw ActionError("The update information has no link."),
                field("sha256")?.contentOrNull ?: throw ActionError("The update information has no SHA-256."),
            )
        }
    }
}

/**
 * Gets a newer version of this app from its public release. The address is fixed in the app, so neither the hub nor
 * an agent can point it elsewhere, and Android installs only an APK with the same signing key.
 */
class SelfUpdate(private val source: String, private val ownVersion: Long, private val open: (String) -> InputStream) {
    /** Downloads a newer version to `apk` and checks it; null when there is none. */
    fun fetch(apk: File): Published? {
        val published = Published.parse(open(source).use { it.readBytes().decodeToString() })
        if (published.versionCode <= ownVersion) return null
        if (folder(published.url) != folder(source)) throw ActionError("The update points away from its release.")
        val digest = MessageDigest.getInstance("SHA-256")
        open(published.url).use { from ->
            apk.outputStream().use { to ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    to.write(buffer, 0, n)
                }
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != published.sha256) {
            apk.delete()
            throw ActionError("The update does not match its SHA-256; the release may be changing right now.")
        }
        return published
    }

    private fun folder(url: String) = URI(url).let { "${it.scheme}://${it.host}${it.path.substringBeforeLast('/')}" }
}
