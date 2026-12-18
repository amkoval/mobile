package ai.hub.phone

import android.content.Context
import ai.hub.phone.core.HandBack
import ai.hub.phone.core.Pairing
import ai.hub.phone.core.Playlist
import ai.hub.phone.core.Playlists

/** Hub URL and phone key, in the app's private storage. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("ai-hub", Context.MODE_PRIVATE)

    var pairing: Pairing?
        get() {
            val url = prefs.getString("hub_url", null) ?: return null
            val key = prefs.getString("phone_key", null) ?: return null
            return runCatching { Pairing(url, key) }.getOrNull()
        }
        set(value) {
            prefs.edit().putString("hub_url", value?.hubUrl).putString("phone_key", value?.key).apply()
        }

    /** The user's playlists, by the names they are asked for. */
    var playlists: List<Playlist>
        get() = Playlists.fromJson(prefs.getString("playlists", null) ?: "[]")
        set(value) = prefs.edit().putString("playlists", Playlists.toJson(value)).apply()

    var lastStatus: String
        get() = prefs.getString("last_status", "") ?: ""
        set(value) = prefs.edit().putString("last_status", value).apply()

    // Wake-word test ("Hey Hub, stop" and the other commands): see WakeWordService.

    /** Microphone source: VOICE_RECOGNITION (default) or VOICE_COMMUNICATION (with the echo canceller). */
    var wakeSource: String
        get() = prefs.getString("wake_source", "VOICE_RECOGNITION") ?: "VOICE_RECOGNITION"
        set(value) = prefs.edit().putString("wake_source", value).apply()

    /** Detection threshold of the keyword spotter: lower hears more, and fires more by mistake. */
    var wakeThreshold: Float
        get() = prefs.getFloat("wake_threshold", 0.25f)
        set(value) = prefs.edit().putFloat("wake_threshold", value).apply()

    /** After "stop" or "pause": which assistant to open (the old "open Claude" switch on means Claude). */
    var wakeHandBack: HandBack
        get() = HandBack.fromStored(prefs.getString("wake_hand_back", null), prefs.getBoolean("wake_open_claude", false))
        set(value) = prefs.edit().putString("wake_hand_back", value.wire).remove("wake_open_claude").apply()

    /** A short tone after a command: one for done, another for not confirmed. */
    var wakeTone: Boolean
        get() = prefs.getBoolean("wake_tone", true)
        set(value) = prefs.edit().putBoolean("wake_tone", value).apply()

    /** After phone_play: offer "tap to listen" in a notification. */
    var wakeAfterPlay: Boolean
        get() = prefs.getBoolean("wake_after_play", true)
        set(value) = prefs.edit().putBoolean("wake_after_play", value).apply()
}
