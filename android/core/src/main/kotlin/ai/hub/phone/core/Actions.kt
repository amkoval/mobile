package ai.hub.phone.core

import java.net.URI
import java.net.URLEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * The phone tools of the hub connector (phone_call, phone_play, phone_media, phone_volume,
 * phone_status), with the same arguments as its src/phone/gateway.ts. The hub validated the
 * arguments already; they are checked again here.
 */
class Actions(private val device: Device) {
    fun run(tool: String, args: JsonObject): Outcome =
        try {
            when (tool) {
                "phone_call" -> call(args.string("number"), args.string("contact"))
                "phone_play" -> play(args.string("url"), args.string("query"), PlayApp.parse(args.string("app")))
                "phone_media" -> media(MediaCommand.parse(args.string("command")))
                "phone_volume" -> volume(args.number("percent") ?: throw ActionError("Give the volume in percent."))
                "phone_status" -> status()
                else -> throw ActionError("The phone app does not know the tool \"$tool\"; update the app.")
            }
        } catch (e: ActionError) {
            Outcome(false, e.message ?: "Failed.")
        } catch (e: SecurityException) {
            Outcome(false, "Android refused: a permission is missing (${e.message}). Open the AI Hub app and grant it.")
        } catch (e: Exception) {
            Outcome(false, "The phone failed: ${e.javaClass.simpleName}: ${e.message}")
        }

    /** Contacts whose name contains every word of the query, one per distinct number; an exact name wins. */
    fun findContacts(query: String): List<Contact> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val seen = HashSet<String>()
        val found = device.contacts().filter { c ->
            val name = c.name.lowercase()
            words.all { name.contains(it) } && seen.add("${c.name}|${digits(c.number)}")
        }
        val exact = found.filter { it.name.equals(query.trim(), ignoreCase = true) }
        return exact.ifEmpty { found }
    }

    private fun call(numberArg: String?, contact: String?): Outcome {
        var number = numberArg?.let(::digits)
        var name: String? = null
        if (number.isNullOrEmpty()) {
            if (contact.isNullOrBlank()) throw ActionError("Give a phone number or a contact name.")
            val matches = findContacts(contact)
            if (matches.isEmpty()) throw ActionError("No contact matches \"$contact\".")
            if (matches.map { digits(it.number) }.toSet().size > 1) {
                val list = matches.take(10).joinToString("; ") { "${it.name}: ${it.number}" }
                throw ActionError("Several contacts match \"$contact\": $list. Ask which one and call again with the number.")
            }
            name = matches[0].name
            number = digits(matches[0].number)
        }
        if (!PHONE_NUMBER.matches(number)) throw ActionError("\"$number\" is not a phone number.")
        device.placeCall(number)
        return Outcome(true, "Calling ${if (name != null) "$name ($number)" else number}.", buildJsonObject {
            put("number", number)
            put("contact", name?.let(::JsonPrimitive) ?: JsonNull)
        })
    }

    private fun play(url: String?, query: String?, app: PlayApp): Outcome {
        if (!url.isNullOrBlank()) {
            val parsed = try { URI(url) } catch (e: Exception) { throw ActionError("\"$url\" is not a link.") }
            if (parsed.scheme != "https" && parsed.scheme != "http") throw ActionError("Only http and https links can be opened.")
            device.openUrl(url, app.packageName)
            return Outcome(true, "Opened $url.", buildJsonObject { put("url", url); put("app", app.wire) })
        }
        if (query.isNullOrBlank()) throw ActionError("Give a link or a search query.")
        if (app == PlayApp.YOUTUBE_MUSIC) {
            device.playFromSearch(query, app.packageName!!)
            return Outcome(true, "Playing \"$query\" in YouTube Music.", buildJsonObject { put("query", query); put("app", app.wire) })
        }
        val search = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8")
        device.openUrl(search, if (app == PlayApp.DEFAULT) null else PlayApp.YOUTUBE.packageName)
        return Outcome(
            true,
            "Opened YouTube search for \"$query\". For a specific video, pass its link instead.",
            buildJsonObject { put("url", search); put("app", app.wire) },
        )
    }

    private fun media(command: MediaCommand): Outcome {
        device.mediaKey(command)
        return Outcome(true, "Sent ${command.wire} to the media player.", buildJsonObject { put("command", command.wire) })
    }

    private fun volume(percent: Double): Outcome {
        val current = device.musicVolume()
        val level = Math.round(percent.coerceIn(0.0, 100.0) / 100.0 * current.max).toInt()
        device.setMusicVolume(level)
        return Outcome(true, "Media volume set to $level of ${current.max}.", buildJsonObject { put("level", level); put("max", current.max) })
    }

    private fun status(): Outcome {
        val b = device.battery()
        val charging = when (b.charging) { true -> "charging"; false -> "not charging"; null -> "unknown" }
        return Outcome(true, "Phone is online, battery ${b.percent ?: "?"}% ($charging).", buildJsonObject {
            put("online", true)
            put("battery", b.percent?.let(::JsonPrimitive) ?: JsonNull)
            put("charging", b.charging?.let(::JsonPrimitive) ?: JsonNull)
        })
    }

    companion object {
        private val PHONE_NUMBER = Regex("^\\+?[0-9*#]{3,20}$")
        fun digits(number: String): String = number.replace(Regex("[\\s().-]"), "")
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

