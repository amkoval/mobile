package ai.hub.phone

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

/** Starts Firebase from the values in firebase.properties (no google-services plugin). */
class HubApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (FirebaseApp.getApps(this).isEmpty() && BuildConfig.FIREBASE_APP_ID.isNotEmpty()) {
            FirebaseApp.initializeApp(
                this,
                FirebaseOptions.Builder()
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                    .build(),
            )
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "AI Hub commands", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows each command from AI Hub for a few seconds"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(NOTICES, "AI Hub notifications", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Messages from AI Hub, such as a finished task or a reminder"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(WAKE, "AI Hub wake word", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while AI Hub listens for \"Hey Hub, stop\""
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(ASKS, "AI Hub requests", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Permissions that wait for you, with Allow and Deny"
            },
        )
        // The first channel played the sound itself, which silent mode mutes.
        nm.deleteNotificationChannel("find")
        nm.createNotificationChannel(FindPhone.channel())
        FindPhone.restoreVolume(this)
        Updates.schedule(this)
    }

    companion object {
        const val ASKS = "asks"
        const val FIND = "find-alarm"
        const val WAKE = "wake"
        const val CHANNEL = "commands"
        const val NOTICES = "notices"
    }
}
