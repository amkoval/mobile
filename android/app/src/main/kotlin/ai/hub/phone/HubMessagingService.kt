package ai.hub.phone

import android.app.NotificationManager
import android.os.Build
import android.util.Log
import android.app.Notification
import ai.hub.phone.core.Actions
import ai.hub.phone.core.Commands
import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Received
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives the hub's high-priority data pushes, runs the command and posts the result back.
 * FCM calls this on a background thread and keeps the app awake for it.
 */
class HubMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val settings = Settings(this)
        val pairing = settings.pairing ?: return
        when (val received = Commands.parse(message.data, System.currentTimeMillis())) {
            is Received.Ignore -> return
            is Received.Notice -> {
                notice(received)
                DrivingService.notice(received.title, received.text)
                // A kept message is in the inbox now: show it there and in the widget.
                if (received.waiting) Hub.refresh(this)
            }
            is Received.InboxChanged -> Hub.refresh(this, alert = received.urgent)
            is Received.Expired -> {
                Log.i(TAG, "skipped expired command ${received.id}")
                settings.lastStatus = "Skipped a command that arrived too late"
            }
            is Received.Run -> {
                val command = received.command
                val outcome = Actions(AndroidDevice(this)).run(command.tool, command.args)
                // A visible notice keeps FCM from demoting the app's high-priority pushes.
                show(command.id, outcome.text)
                settings.lastStatus = "${command.tool}: ${outcome.text}"
                if (command.tool == "phone_play" && outcome.ok) WakeWordService.offerAfterPlay(this)
                try {
                    HubClient(pairing).postResult(command.id, outcome)
                } catch (e: Exception) {
                    Log.w(TAG, "could not post the result", e)
                }
            }
        }
    }

    override fun onNewToken(token: String) {
        val pairing = Settings(this).pairing ?: return
        try {
            HubClient(pairing).register(token, deviceName(), BuildConfig.VERSION_NAME)
        } catch (e: Exception) {
            Log.w(TAG, "could not register the new token", e)
        }
    }

    private fun notice(n: Received.Notice) {
        val nm = getSystemService(NotificationManager::class.java)
        val open = if (n.waiting) InboxActivity.open(this) else android.app.PendingIntent.getActivity(
            this, 0, android.content.Intent(this, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, HubApp.NOTICES)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setStyle(Notification.BigTextStyle().bigText(n.text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(n.id.hashCode(), notification) }
    }

    private fun show(id: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        val notification = Notification.Builder(this, HubApp.CHANNEL)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("AI Hub")
            .setContentText(text)
            .setAutoCancel(true)
            .setTimeoutAfter(15_000)
            .build()
        runCatching { nm.notify(id.hashCode(), notification) }
    }

    companion object {
        private const val TAG = "AiHub"
        fun deviceName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    }
}
