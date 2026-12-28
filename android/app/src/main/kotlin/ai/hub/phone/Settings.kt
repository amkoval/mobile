package ai.hub.phone

import android.content.Context
import ai.hub.phone.core.CleanupReport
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

    /** The hub's last inbox, as it came. */
    var inbox: String?
        get() = prefs.getString("inbox", null)
        set(value) = prefs.edit().putString("inbox", value).apply()

    /** Why the last look at the inbox failed, or null. */
    var inboxError: String?
        get() = prefs.getString("inbox_error", null)
        set(value) = prefs.edit().putString("inbox_error", value).apply()

    /** The code of this phone's answer key, once it was handed in. */
    var keyCode: String?
        get() = prefs.getString("key_code", null)
        set(value) = prefs.edit().putString("key_code", value).apply()

    /** The user approved this phone's answer key. Only for the screens: the hub checks every answer itself. */
    var keyApproved: Boolean
        get() = prefs.getBoolean("key_approved", false)
        set(value) = prefs.edit().putBoolean("key_approved", value).apply()

    /** The number of this phone's key for commands, once it was handed in; its first 8 characters are the code to approve. */
    var commandNumber: String?
        get() = prefs.getString("command_number", null)
        set(value) = prefs.edit().putString("command_number", value).apply()

    /** The user approved this phone's key for commands. Only for the screens, as [keyApproved]. */
    var commandsApproved: Boolean
        get() = prefs.getBoolean("commands_approved", false)
        set(value) = prefs.edit().putBoolean("commands_approved", value).apply()

    /** Until when this phone gives a code to a sign-in, by the number of the key on the card the user allowed. */
    var codeKeys: Map<String, Long>
        get() = prefs.getStringSet("code_keys", null).orEmpty().associate { it.substringBefore(' ') to it.substringAfter(' ').toLong() }.filterValues { it > System.currentTimeMillis() }
        set(value) = prefs.edit().putStringSet("code_keys", value.map { "${it.key} ${it.value}" }.toSet()).apply()

    /** The version the hub last named. */
    var hubVersion: String?
        get() = prefs.getString("hub_version", null)
        set(value) = prefs.edit().putString("hub_version", value).apply()

    /** The alarm volume to go back to after the phone was rung, or -1. */
    var alarmVolume: Int
        get() = prefs.getInt("alarm_volume", -1)
        set(value) = prefs.edit().putInt("alarm_volume", value).apply()

    /** Apps a phone cleanup leaves running, by package. */
    var keptApps: Set<String>
        get() = prefs.getStringSet("kept_apps", null).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("kept_apps", value).apply()

    /** The user has seen what a phone cleanup does. */
    var cleanupExplained: Boolean
        get() = prefs.getBoolean("cleanup_explained", false)
        set(value) = prefs.edit().putBoolean("cleanup_explained", value).apply()

    /** What the last phone cleanup did. */
    var lastCleanup: CleanupReport?
        get() = prefs.getString("last_cleanup", null)?.let(CleanupReport::parse)
        set(value) = prefs.edit().putString("last_cleanup", value?.toJson()).apply()

    /** Install new versions of the app without being asked. */
    var selfUpdate: Boolean
        get() = prefs.getBoolean("self_update", false)
        set(value) = prefs.edit().putBoolean("self_update", value).apply()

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
