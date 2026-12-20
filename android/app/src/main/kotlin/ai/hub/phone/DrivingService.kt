package ai.hub.phone

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import ai.hub.phone.core.Answers
import ai.hub.phone.core.DrivingTalk
import ai.hub.phone.core.Inbox

/**
 * Hands-free mode: reads notices and requests aloud and takes "yes", "no" and "later". Started by a tap in the app,
 * which Android needs for the microphone, and ended by "I'm parked" or by the hub after 4 hours.
 */
class DrivingService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var voice: AndroidVoice
    private lateinit var talk: DrivingTalk

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        voice = AndroidVoice(this)
        talk = DrivingTalk(voice, { voice.deaf == null }, System::currentTimeMillis) { Hub.send(this, it).second }
        thread = HandlerThread("driving").apply { start() }
        worker = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val parked = PendingIntent.getBroadcast(this, 0, Intent(this, AnswerReceiver::class.java).setAction(AnswerReceiver.PARKED), PendingIntent.FLAG_IMMUTABLE)
        val button = Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop), "I'm parked", parked)
        if (Build.VERSION.SDK_INT >= 31) button.setAuthenticationRequired(true)
        val notification = Notification.Builder(this, HubApp.WAKE)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("Hands-free mode")
            .setContentText("Reads aloud what needs you")
            .setContentIntent(InboxActivity.open(this))
            .setOngoing(true)
            .addAction(button.build())
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(ID, notification)
        } catch (e: Exception) {
            WakeLog.add(this, "hands-free mode refused by Android: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (current == null) {
            current = this
            work { Hub.cached(this)?.let(talk::begin) }
            worker.postDelayed(look, LOOK_MS)
        }
        return START_NOT_STICKY
    }

    /** In case a push is lost; what is new then reaches [changed]. */
    private val look = object : Runnable {
        override fun run() {
            Hub.refresh(this@DrivingService)
            worker.postDelayed(this, LOOK_MS)
        }
    }

    private fun work(what: () -> Unit) {
        worker.post {
            // The screen may be off; the phone must not fall asleep in the middle of a sentence.
            val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ai-hub:driving")
            awake.acquire(5 * 60_000L)
            try {
                what()
            } catch (e: Exception) {
                WakeLog.add(this, "hands-free: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                voice.rest()
                if (awake.isHeld) awake.release()
            }
        }
    }

    override fun onDestroy() {
        if (current == this) current = null
        worker.removeCallbacksAndMessages(null)
        thread.quitSafely()
        voice.close()
        super.onDestroy()
    }

    companion object {
        private const val ID = 43
        private const val LOOK_MS = 3 * 60_000L

        @Volatile
        private var current: DrivingService? = null
        val running: Boolean get() = current != null

        /** Call from a screen, after the hub has switched hands-free mode on. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, DrivingService::class.java))
        }

        /** Stops speaking at once, then tells the hub. Blocks; returns what to show. */
        fun park(context: Context): String {
            context.stopService(Intent(context, DrivingService::class.java))
            val (ok, text) = Hub.send(context, Answers.handsFree(false, System.currentTimeMillis()))
            val waiting = Hub.cached(context)?.waiting?.size ?: 0
            return if (!ok) "The phone has stopped, but the hub does not know yet. $text" else if (waiting == 0) text else "$text $waiting waiting for you."
        }

        /** New things are read out; when the hub has ended the mode, so does the phone. */
        fun changed(inbox: Inbox) {
            current?.run { work { if (inbox.handsFree(System.currentTimeMillis())) talk.handle(inbox) else stopSelf() } }
        }

        fun notice(title: String, text: String) {
            current?.run { work { talk.notice(title, text) } }
        }
    }
}
