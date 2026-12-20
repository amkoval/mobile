package ai.hub.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import ai.hub.phone.core.ActionError

/**
 * Rings so that the user can find the phone. Android itself plays the sound, as an alarm that repeats until the
 * notification goes: that works on silent and from the background, where the app may not play anything.
 */
object FindPhone {
    private const val ID = 44
    private const val LIMIT_MS = 2 * 60_000L
    private const val INSISTENT = Notification.FLAG_INSISTENT

    fun channel(): NotificationChannel = NotificationChannel(HubApp.FIND, "Find my phone", NotificationManager.IMPORTANCE_HIGH).apply {
        description = "Rings loudly when you ask AI Hub to find the phone"
        setSound(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        )
        enableVibration(true)
        vibrationPattern = longArrayOf(0, 800, 400, 800, 400)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    }

    fun ring(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(HubApp.FIND)?.importance == NotificationManager.IMPORTANCE_NONE) {
            throw ActionError("The phone cannot ring: notifications of AI Hub are off in Android's settings.")
        }
        val settings = Settings(context)
        val audio = context.getSystemService(AudioManager::class.java)
        if (settings.alarmVolume < 0) settings.alarmVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        // Where Android refuses it, the phone still rings at the volume of its alarms.
        runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        manager.notify(ID, notification(context))
    }

    internal fun notification(context: Context): Notification {
        val found = PendingIntent.getBroadcast(context, 0, Intent(context, FoundReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context, HubApp.FIND)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("Here I am")
            .setContentText("AI Hub was asked to find this phone")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setTimeoutAfter(LIMIT_MS)
            .setContentIntent(found)
            .setDeleteIntent(found)
            .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_check), "Found it", found).build())
            .build()
            .apply { flags = flags or INSISTENT }
    }

    fun stop(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID)
        restoreVolume(context)
    }

    /** Also when the app starts, in case it was ended while the phone rang. */
    fun restoreVolume(context: Context) {
        val settings = Settings(context)
        val before = settings.alarmVolume
        if (before < 0) return
        runCatching { context.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, before, 0) }
        settings.alarmVolume = -1
    }
}

/** The user tapped or swiped the ringing notification, or its time was up. */
class FoundReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = FindPhone.stop(context)
}
