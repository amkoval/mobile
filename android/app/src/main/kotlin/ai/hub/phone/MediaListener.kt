package ai.hub.phone

import android.app.Notification
import android.service.notification.NotificationListenerService

/**
 * With notification access granted to it, Android lets the app read the active media sessions, so phone_play and
 * phone_status can say what actually plays, and the System screen can name the apps that work in the background.
 */
class MediaListener : NotificationListenerService() {
    override fun onListenerConnected() {
        current = this
    }

    override fun onListenerDisconnected() {
        current = null
    }

    override fun onDestroy() {
        current = null
        super.onDestroy()
    }

    companion object {
        private const val LASTING = Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_ONGOING_EVENT

        @Volatile
        private var current: MediaListener? = null

        /** Apps with a lasting notification, or null without notification access. Reads no notification's text. */
        fun lasting(): Set<String>? = current?.let { listener ->
            runCatching { listener.activeNotifications.filter { it.notification.flags and LASTING != 0 }.map { it.packageName }.toSet() }.getOrNull()
        }
    }
}
