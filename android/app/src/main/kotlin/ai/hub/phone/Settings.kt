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
}
