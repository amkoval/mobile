package ai.hub.phone

import android.service.notification.NotificationListenerService

/**
 * Does nothing itself: with notification access granted to it, Android lets the app read the active media
 * sessions, so phone_play and phone_status can say what actually plays.
 */
class MediaListener : NotificationListenerService()
