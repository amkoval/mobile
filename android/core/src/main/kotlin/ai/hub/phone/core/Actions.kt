package ai.hub.phone.core

import java.net.URI
import java.net.URLEncoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * The phone tools of the hub connector (phone_call, phone_contacts, phone_play, phone_playlists, phone_media, phone_volume,
 * phone_status, phone_find), with the same arguments as its src/phone/gateway.ts. The hub validated the
 * arguments already; they are checked again here.
 */
class Actions(
    private val device: Device,
    /** How long phone_play waits for the player to report playback. */
    private val confirmMs: Long = 6_000,
    /** How long phone_media waits for the player to report the new state. */
    private val mediaConfirmMs: Long = 2_000,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    fun run(tool: String, args: JsonObject): Outcome =
        try {
            when (tool) {
                "phone_call" -> call(args.string("number"), args.string("contact"))
                "phone_contacts" -> contacts(args.string("query"))
                "phone_play" -> args.string("playlist")?.takeIf { it.isNotBlank() }?.let(::playPlaylist) ?: play(args.string("url"), args.string("query"), PlayApp.parse(args.string("app")))
                "phone_playlists" -> playlists()
                "phone_media" -> media(MediaCommand.parse(args.string("command")))
                "phone_volume" -> volume(args.number("percent") ?: throw ActionError("Give the volume in percent."))
                "phone_status" -> status()
                "phone_find" -> find(args.string("action") ?: "ring")
                else -> throw ActionError("The phone app does not know the tool \"$tool\"; update the app.")
            }
        } catch (e: ActionError) {
            Outcome(false, e.message ?: "Failed.")
        } catch (e: SecurityException) {
            Outcome(false, "Android refused: a permission is missing (${e.message}). Open the AI Hub app and grant it.")
        } catch (e: Exception) {
            Outcome(false, "The phone failed: ${e.javaClass.simpleName}: ${e.message}")
        }

    /** Contacts that fit the query, one per distinct number (see ContactMatch). */
    fun findContacts(query: String): List<Contact> = ContactMatch.find(device.contacts(), query)

    /** Which number to call for the matches, or null when the user has to choose. */
    private fun pick(matches: List<Contact>): Contact? {
        if (matches.isEmpty()) return null
        if (matches.map { digits(it.number) }.toSet().size == 1) return matches[0]
        if (matches.map { it.id ?: it.name }.toSet().size > 1) return null
        matches.filter { it.primary }.singleOrNull()?.let { return it }
        return matches.filter { it.label.equals("mobile", ignoreCase = true) }.singleOrNull()
    }

    private fun describe(c: Contact) = "${c.name}${c.label?.let { ", $it" } ?: ""}"

    private fun contactJson(c: Contact) = buildJsonObject {
        put("name", c.name)
        put("number", digits(c.number))
        put("label", c.label?.let(::JsonPrimitive) ?: JsonNull)
        put("primary", c.primary)
    }

    private fun contacts(query: String?): Outcome {
        if (query.isNullOrBlank()) throw ActionError("Give a contact name.")
        val matches = findContacts(query)
        val pick = pick(matches)
        val text = when {
            matches.isEmpty() -> "No contact matches \"$query\"."
            pick != null -> "Found ${describe(pick)}: ${digits(pick.number)}."
            else -> "${matches.size} numbers match \"$query\": " +
                matches.take(MAX_LISTED).joinToString("; ") { "${describe(it)}: ${digits(it.number)}" } + "."
        }
        return Outcome(true, text, buildJsonObject {
            put("matches", JsonArray(matches.take(MAX_LISTED).map(::contactJson)))
            put("pick", pick?.let(::contactJson) ?: JsonNull)
        })
    }

    private fun call(numberArg: String?, contact: String?): Outcome {
        var number = numberArg?.let(::digits)
        var who: Contact? = null
        if (number.isNullOrEmpty()) {
            if (contact.isNullOrBlank()) throw ActionError("Give a phone number or a contact name.")
            val matches = findContacts(contact)
            if (matches.isEmpty()) throw ActionError("No contact matches \"$contact\".")
            val pick = pick(matches) ?: run {
                val list = matches.take(MAX_LISTED).joinToString("; ") { "${describe(it)}: ${digits(it.number)}" }
                throw ActionError("Several numbers match \"$contact\": $list. Nothing was dialed. Ask which one and call again with the number.")
            }
            who = pick
            number = digits(pick.number)
        }
        if (!PHONE_NUMBER.matches(number)) throw ActionError("\"$number\" is not a phone number.")
        device.placeCall(number)
        return Outcome(true, "Calling ${if (who != null) "${describe(who)} ($number)" else number}.", buildJsonObject {
            put("number", number)
            put("contact", who?.name?.let(::JsonPrimitive) ?: JsonNull)
            put("label", who?.label?.let(::JsonPrimitive) ?: JsonNull)
        })
    }

    private fun names(lists: List<Playlist>) = lists.take(MAX_PLAYLISTS).joinToString(", ") { it.name }

    private fun playlists(): Outcome {
        val saved = device.playlists()
        return Outcome(true, if (saved.isEmpty()) NO_PLAYLISTS else "Saved playlists: ${names(saved)}.", buildJsonObject {
            put("playlists", JsonArray(saved.take(MAX_PLAYLISTS).map { JsonPrimitive(it.name) }))
        })
    }

    /** Starts one of the user's saved playlists, from its first song. */
    private fun playPlaylist(spoken: String): Outcome {
        val saved = device.playlists()
        if (saved.isEmpty()) throw ActionError(NO_PLAYLISTS)
        val found = Playlists.find(saved, spoken)
        if (found.isEmpty()) throw ActionError("No saved playlist matches \"$spoken\". Saved playlists: ${names(saved)}.")
        val list = found.singleOrNull() ?: throw ActionError("Which playlist: ${names(found)}? Nothing was started; ask and call again with one name.")
        val first = device.playlistInfo(list.id)?.first ?: list.first
        val url = list.playUrl(first)
        val before = playingTitle(list.app.packageName)
        device.openUrl(url, list.app.packageName)
        val check = confirmPlayback(list.app.packageName, before)
        // YouTube shows nothing about a private playlist, so the player got no song to start with.
        val hint = if (check.playing == false && first == null) " If the playlist is private, set it to Unlisted in YouTube so it can start by itself." else ""
        return Outcome(true, "Started the playlist \"${list.name}\".${check.text}$hint", buildJsonObject {
            put("playlist", list.name); put("url", url); put("app", list.app.wire); check.put(this)
        })
    }

    private fun play(url: String?, query: String?, app: PlayApp): Outcome {
        if (!url.isNullOrBlank()) {
            val parsed = try { URI(url) } catch (e: Exception) { throw ActionError("\"$url\" is not a link.") }
            if (parsed.scheme != "https" && parsed.scheme != "http") throw ActionError("Only http and https links can be opened.")
            val before = playingTitle(app.packageName)
            device.openUrl(url, app.packageName)
            val check = confirmPlayback(app.packageName, before)
            return Outcome(true, "Opened $url.${check.text}", buildJsonObject { put("url", url); put("app", app.wire); check.put(this) })
        }
        if (query.isNullOrBlank()) throw ActionError("Give a link or a search query.")
        if (app == PlayApp.YOUTUBE_MUSIC) {
            val before = playingTitle(app.packageName)
            device.playFromSearch(query, app.packageName!!)
            val check = confirmPlayback(app.packageName, before)
            return Outcome(true, "Asked YouTube Music to play \"$query\".${check.text}", buildJsonObject { put("query", query); put("app", app.wire); check.put(this) })
        }
        val search = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8")
        device.openUrl(search, if (app == PlayApp.DEFAULT) null else PlayApp.YOUTUBE.packageName)
        return Outcome(
            true,
            "Opened YouTube search for \"$query\". For a specific video, pass its link instead.",
            buildJsonObject { put("url", search); put("app", app.wire) },
        )
    }

    /**
     * Sends the media key, then waits until the player's own playback state shows the result, so the reply says
     * what the phone does ("Paused ...") rather than that a key was sent. A pause or stop that the player does not
     * report within [mediaConfirmMs] is a failure, so the assistant does not tell the user the music stopped.
     */
    private fun media(command: MediaCommand): Outcome {
        val before = device.mediaSessions()
        val wasPlaying = before?.firstOrNull { it.playing }
        device.mediaKey(command)
        if (before == null) {
            return Outcome(true, "Sent ${command.wire} to the media player. Not checked: allow notification access in the AI Hub app.", buildJsonObject {
                put("command", command.wire); put("playing", JsonNull); put("confirmed", JsonNull)
            })
        }
        val wantsStopped = command == MediaCommand.PAUSE || command == MediaCommand.STOP ||
            (command == MediaCommand.PLAY_PAUSE && wasPlaying != null)
        var waited = 0L
        while (true) {
            val sessions = device.mediaSessions() ?: emptyList()
            val playing = sessions.firstOrNull { it.playing }
            val done = when {
                wantsStopped -> playing == null
                command == MediaCommand.NEXT || command == MediaCommand.PREVIOUS ->
                    playing != null && (wasPlaying == null || playing.title != wasPlaying.title || playing.packageName != wasPlaying.packageName)
                else -> playing != null
            }
            if (done || waited >= mediaConfirmMs) return mediaOutcome(command, wantsStopped, wasPlaying, playing, done, waited)
            sleep(MEDIA_STEP_MS)
            waited += MEDIA_STEP_MS
        }
    }

    private fun mediaOutcome(command: MediaCommand, wantsStopped: Boolean, was: MediaSession?, now: MediaSession?, done: Boolean, waitedMs: Long): Outcome {
        val text = when {
            wantsStopped && done -> if (was != null) "Paused ${describe(was)}." else "Nothing is playing now."
            wantsStopped -> "Sent ${command.wire}, but ${describe(now!!)} still plays after ${mediaConfirmMs / 1000} s."
            done -> "Playing now: ${describe(now!!)}."
            command == MediaCommand.NEXT || command == MediaCommand.PREVIOUS ->
                if (now == null) "Sent ${command.wire}, but nothing is playing." else "Sent ${command.wire}; still playing ${describe(now)}."
            else -> "Sent ${command.wire}, but nothing plays after ${mediaConfirmMs / 1000} s: the phone may be locked, or the player needs a tap."
        }
        val ok = done || !(wantsStopped || command == MediaCommand.PLAY)
        return Outcome(ok, text, buildJsonObject {
            put("command", command.wire)
            put("playing", now != null)
            put("confirmed", done)
            put("waited_ms", waitedMs)
            if (now != null) sessionJson(now) else if (was != null && wantsStopped) sessionJson(was.copy(playing = false))
        })
    }

    private fun volume(percent: Double): Outcome {
        val current = device.musicVolume()
        val level = Math.round(percent.coerceIn(0.0, 100.0) / 100.0 * current.max).toInt()
        device.setMusicVolume(level)
        return Outcome(true, "Media volume set to $level of ${current.max}.", buildJsonObject { put("level", level); put("max", current.max) })
    }

    private fun find(action: String): Outcome = when (action) {
        "ring" -> {
            device.ring()
            Outcome(true, "The phone rings at full volume for up to 2 minutes, also on silent. Tap \"Found it\" on the phone to stop it.", buildJsonObject { put("ringing", true) })
        }
        "stop" -> {
            device.stopRinging()
            Outcome(true, "The phone stopped ringing.", buildJsonObject { put("ringing", false) })
        }
        else -> throw ActionError("Unknown action \"$action\".")
    }

    private fun status(): Outcome {
        val b = device.battery()
        val charging = when (b.charging) { true -> "charging"; false -> "not charging"; null -> "unknown" }
        val sessions = device.mediaSessions()
        val playing = sessions?.firstOrNull { it.playing }
        val media = when {
            sessions == null -> "media unknown (allow notification access in the AI Hub app)"
            playing != null -> "playing ${describe(playing)}"
            else -> "nothing playing"
        }
        return Outcome(true, "Phone is online, battery ${b.percent ?: "?"}% ($charging), $media.", buildJsonObject {
            put("online", true)
            put("battery", b.percent?.let(::JsonPrimitive) ?: JsonNull)
            put("charging", b.charging?.let(::JsonPrimitive) ?: JsonNull)
            put("media_access", sessions != null)
            put("playing", if (sessions == null) JsonNull else JsonPrimitive(playing != null))
            if (playing != null) sessionJson(playing)
        })
    }

    /** What phone_play learned about playback; `playing` is null when the app cannot see media sessions. */
    private class Check(val text: String, val playing: Boolean?, val session: MediaSession?) {
        fun put(o: kotlinx.serialization.json.JsonObjectBuilder) {
            o.put("playing", playing?.let(::JsonPrimitive) ?: JsonNull)
            session?.let { o.sessionJson(it) }
        }
    }

    private fun matches(s: MediaSession, packageName: String?) = s.playing && (packageName == null || s.packageName == packageName)

    private fun playingTitle(packageName: String?): String? =
        device.mediaSessions()?.firstOrNull { matches(it, packageName) }?.title

    /**
     * Waits until the player reports that it plays, so the reply says what the phone does rather than what it was
     * asked. A new title wins; the same title as before counts only at the end (the same song asked again).
     */
    private fun confirmPlayback(packageName: String?, before: String?): Check {
        var waited = 0L
        var nudged = false
        while (true) {
            val sessions = device.mediaSessions()
                ?: return Check(" Playback not checked: allow notification access in the AI Hub app.", null, null)
            val fresh = sessions.firstOrNull { matches(it, packageName) && (before == null || it.title != before) }
            if (fresh != null) return Check(" Playing now: ${describe(fresh)}.", true, fresh)
            // The player opened the video but sits paused (autoplay held back, the link opened
            // over the same video): press play once. Only for its own session, never for another app.
            if (!nudged && waited >= nudgeAfterMs(confirmMs) && packageName != null &&
                sessions.any { it.packageName == packageName && !it.playing } && sessions.none { matches(it, packageName) }
            ) {
                device.mediaKey(MediaCommand.PLAY)
                nudged = true
            }
            if (waited >= confirmMs) {
                val same = sessions.firstOrNull { matches(it, packageName) }
                if (same != null) return Check(" Playing now: ${describe(same)}.", true, same)
                return Check(
                    " Not playing after ${confirmMs / 1000} s: the phone may be locked, or the app shows an ad or a prompt.",
                    false,
                    null,
                )
            }
            sleep(STEP_MS)
            waited += STEP_MS
        }
    }

    private fun describe(s: MediaSession): String {
        val what = listOfNotNull(s.title, s.artist).joinToString(" - ").ifEmpty { "something" }
        return "\"$what\" in ${appName(s.packageName)}"
    }

    companion object {
        private const val STEP_MS = 500L
        private const val MEDIA_STEP_MS = 100L
        /** When phone_play presses play on a paused player: 2.5 s, or half the wait if that is shorter. */
        fun nudgeAfterMs(confirmMs: Long): Long = minOf(2_500L, confirmMs / 2)
        private const val MAX_LISTED = 10
        private const val MAX_PLAYLISTS = 50
        private const val NO_PLAYLISTS = "No playlists are saved yet. In YouTube or YouTube Music, open the playlist, tap Share and choose AI Hub."
        private val PHONE_NUMBER = Regex("^\\+?[0-9*#]{3,20}$")
        fun digits(number: String): String = number.replace(Regex("[\\s().-]"), "")
        fun appName(packageName: String): String =
            PlayApp.entries.firstOrNull { it.packageName == packageName }?.let { if (it == PlayApp.YOUTUBE) "YouTube" else "YouTube Music" } ?: packageName
    }
}

private fun kotlinx.serialization.json.JsonObjectBuilder.sessionJson(s: MediaSession) {
    put("media_app", s.packageName)
    put("title", s.title?.let(::JsonPrimitive) ?: JsonNull)
    put("artist", s.artist?.let(::JsonPrimitive) ?: JsonNull)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

