package ai.hub.phone

import android.content.Context
import ai.hub.phone.core.Pairing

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

    var lastStatus: String
        get() = prefs.getString("last_status", "") ?: ""
        set(value) = prefs.edit().putString("last_status", value).apply()

    // Wake-word test ("Hey Hub, stop"): see WakeWordService.

    /** Microphone source: VOICE_RECOGNITION (default) or VOICE_COMMUNICATION (with the echo canceller). */
    var wakeSource: String
        get() = prefs.getString("wake_source", "VOICE_RECOGNITION") ?: "VOICE_RECOGNITION"
        set(value) = prefs.edit().putString("wake_source", value).apply()

    /** Detection threshold of the keyword spotter: lower hears more, and fires more by mistake. */
    var wakeThreshold: Float
        get() = prefs.getFloat("wake_threshold", 0.25f)
        set(value) = prefs.edit().putFloat("wake_threshold", value).apply()

    /** After the word: open the Claude app as well as pausing. */
    var wakeOpenClaude: Boolean
        get() = prefs.getBoolean("wake_open_claude", false)
        set(value) = prefs.edit().putBoolean("wake_open_claude", value).apply()

    /** After phone_play: offer "tap to listen" in a notification. */
    var wakeAfterPlay: Boolean
        get() = prefs.getBoolean("wake_after_play", true)
        set(value) = prefs.edit().putBoolean("wake_after_play", value).apply()
}
