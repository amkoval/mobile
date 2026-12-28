package ai.hub.phone

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import ai.hub.phone.core.Answers
import ai.hub.phone.core.Inbox
import ai.hub.phone.core.InboxItem
import ai.hub.phone.core.ItemKind
import ai.hub.phone.core.Via
import kotlin.concurrent.thread

/**
 * One notification for each permission and each sign-in code that waits. Allow needs the phone unlocked; a high-risk one can only be
 * opened, so that its full text is on the screen. Questions and kept messages arrive as a notice and are answered in the inbox.
 */
object Asks {
    private const val TAG = "ask"

    fun show(context: Context, inbox: Inbox, alert: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val ids = inbox.waiting.filter { it.asks || it.kind == ItemKind.CODE }.associateBy { it.key.hashCode() }
        val shown = manager.activeNotifications.filter { it.tag == TAG }.map { it.id }.toSet()
        (shown - ids.keys).forEach { manager.cancel(TAG, it) }
        // While driving, the voice asks; the notification only keeps it at hand.
        val quiet = !alert || DrivingService.running
        for ((id, item) in ids) if (id !in shown) runCatching { manager.notify(TAG, id, build(context, item, quiet)) }
    }

    internal fun build(context: Context, item: InboxItem, quiet: Boolean): Notification {
        val channel = if (quiet) HubApp.CHANNEL else HubApp.ASKS
        // A notification cuts a long text, so a command says where all of it is.
        val body = if (item.confirm) "Open this to read all of it and to allow or deny it.\n${item.text}" else item.text
        val builder = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(item.title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(InboxActivity.open(context))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_mark).setContentTitle("A request waits for you").build())
        item.expiresAtMs?.let { builder.setTimeoutAfter((it - System.currentTimeMillis()).coerceAtLeast(1_000)) }
        if (item.asks && !item.highRisk && Settings(context).keyApproved) {
            // Before Android 12 a button cannot ask for the unlock, so there it only refuses.
            if (Build.VERSION.SDK_INT >= 31) builder.addAction(button(context, item, true).setAuthenticationRequired(true).build())
            builder.addAction(button(context, item, false).build())
        }
        return builder.build()
    }

    private fun button(context: Context, item: InboxItem, allow: Boolean): Notification.Action.Builder {
        val name = if (allow) "Allow" else "Deny"
        // The address makes each button's intent its own; without it Android would reuse the first one.
        val intent = Intent(context, AnswerReceiver::class.java).setAction(name).setData(Uri.fromParts("ask", item.key, null)).putExtra(AnswerReceiver.KEY, item.key)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(Icon.createWithResource(context, if (allow) R.drawable.ic_check else R.drawable.ic_stop), name, pending)
    }

    /** Says what became of an answer, for a few seconds. */
    fun tell(context: Context, text: String) {
        val done = Notification.Builder(context, HubApp.CHANNEL).setSmallIcon(R.drawable.ic_mark).setContentTitle("AI Hub").setContentText(text)
            .setAutoCancel(true).setTimeoutAfter(10_000).build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify("answered", 0, done) }
    }
}

/** The Allow and Deny buttons, and "I'm parked" of hands-free mode. */
class AnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending: PendingResult? = goAsync()
        thread {
            try {
                Asks.tell(app, if (intent.action == PARKED) DrivingService.park(app) else answer(app, intent.getStringExtra(KEY), intent.action == "Allow"))
            } finally {
                pending?.finish()
            }
        }
    }

    private fun answer(app: Context, key: String?, allow: Boolean): String {
        val item = Hub.cached(app)?.waiting?.firstOrNull { it.key == key } ?: return "This request is no longer open."
        return Hub.send(app, Answers.decision(item, allow, Via.TAP, System.currentTimeMillis())).second
    }

    companion object {
        const val KEY = "key"
        const val PARKED = "parked"
    }
}
