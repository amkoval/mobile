package ai.hub.phone.core

import kotlinx.serialization.json.JsonObject

/** A failure the chat app shows to the user. */
class ActionError(message: String) : Exception(message)

/**
 * One phone number of a contact. `id` groups the numbers of one person (Android's contact id);
 * `label` is "mobile", "home", "work" and so on, or the user's own label; `primary` is the
 * number the user marked as default.
 */
data class Contact(
    val name: String,
    val number: String,
    val label: String? = null,
    val primary: Boolean = false,
    val id: String? = null,
    val nicknames: List<String> = emptyList(),
)

data class Battery(val percent: Int?, val charging: Boolean?)

data class Volume(val level: Int, val max: Int)

/** One active media session on the phone, as Android's MediaSessionManager reports it. */
data class MediaSession(val packageName: String, val title: String?, val artist: String?, val playing: Boolean)

/** What the phone reports back for one command. */
data class Outcome(val ok: Boolean, val text: String, val data: JsonObject? = null)

enum class MediaCommand(val wire: String) {
    PLAY("play"), PAUSE("pause"), PLAY_PAUSE("play_pause"), NEXT("next"), PREVIOUS("previous"), STOP("stop");

    companion object {
        fun parse(value: String?): MediaCommand =
            entries.firstOrNull { it.wire == value } ?: throw ActionError("Unknown media command \"$value\".")
    }
}

enum class PlayApp(val wire: String, val packageName: String?) {
    YOUTUBE("youtube", "com.google.android.youtube"),
    YOUTUBE_MUSIC("youtube_music", "com.google.android.apps.youtube.music"),
    DEFAULT("default", null);

    companion object {
        fun parse(value: String?): PlayApp =
            if (value == null) YOUTUBE else entries.firstOrNull { it.wire == value } ?: throw ActionError("Unknown app \"$value\".")
    }
}

/** What Android does for the actions; the app implements it, tests fake it. */
interface Device {
    fun contacts(): List<Contact>
    fun placeCall(number: String)
    /** Opens a link, in `packageName` when given. */
    fun openUrl(url: String, packageName: String?)
    /** MEDIA_PLAY_FROM_SEARCH in the given app: plays the best match. */
    fun playFromSearch(query: String, packageName: String)
    fun mediaKey(command: MediaCommand)
    fun musicVolume(): Volume
    fun setMusicVolume(level: Int)
    fun battery(): Battery
    /** Rings loudly, also on silent, until [stopRinging], a tap on the phone or a time limit. */
    fun ring()
    fun stopRinging()
    /** The active media sessions, or null when the app has no notification access and cannot see them. */
    fun mediaSessions(): List<MediaSession>?
    /** The playlists the user saved in the app. */
    fun playlists(): List<Playlist> = emptyList()
    /** Title and first video of a playlist from YouTube; null when it does not say (private, or offline). */
    fun playlistInfo(id: String): PlaylistInfo? = null
}
