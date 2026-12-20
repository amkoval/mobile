package ai.hub.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Rings so that the user can find the phone. The app plays the alarm sound itself, on the alarm stream at full
 * volume: silent mode mutes calls and notifications, not alarms. A foreground service keeps it playing from the
 * background; the notification only shows "Found it".
 */
object FindPhone {
    internal const val ID = 44
    internal const val LIMIT_MS = 2 * 60_000L
    private val ALARM = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** Quiet itself: the service plays the sound. */
    fun channel(): NotificationChannel = NotificationChannel(HubApp.FIND, "Find my phone", NotificationManager.IMPORTANCE_HIGH).apply {
        description = "Shows \"Found it\" while the phone rings because you asked AI Hub to find it"
        setSound(null, null)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    }

    fun ring(context: Context) {
        val settings = Settings(context)
        val audio = context.getSystemService(AudioManager::class.java)
        if (settings.alarmVolume < 0) settings.alarmVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        // Where Android refuses it, the phone still rings at the volume of its alarms.
        runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        context.startForegroundService(Intent(context, RingService::class.java))
    }

    internal fun notification(context: Context): Notification {
        val found = PendingIntent.getBroadcast(context, 0, Intent(context, FoundReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context, HubApp.FIND)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("Here I am")
            .setContentText("AI Hub was asked to find this phone. Tap to stop.")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(found)
            .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_check), "Found it", found).build())
            .build()
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, RingService::class.java))
        restoreVolume(context)
    }

    /** Also when the app starts, in case it was ended while the phone rang. */
    fun restoreVolume(context: Context) {
        val settings = Settings(context)
        val before = settings.alarmVolume
        if (before < 0 || RingService.ringing) return
        runCatching { context.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, before, 0) }
        settings.alarmVolume = -1
    }

    internal fun player(context: Context): MediaPlayer? {
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) ?: return null
        return MediaPlayer().apply {
            setAudioAttributes(ALARM)
            setDataSource(context, sound)
            isLooping = true
            // Out of the phone's own speaker, also when headphones are connected somewhere else in the house.
            if (Build.VERSION.SDK_INT >= 28) {
                context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { setPreferredDevice(it) }
            }
            prepare()
        }
    }
}

/** Plays the alarm until "Found it", a stop from the hub, or two minutes. */
class RingService : Service() {
    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = FindPhone.notification(this)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(FindPhone.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(FindPhone.ID, notification)
        } catch (e: Exception) {
            WakeLog.add(this, "find my phone refused by Android: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        ringing = true
        if (player == null) {
            player = runCatching { FindPhone.player(this)?.apply { start() } }.onFailure { WakeLog.add(this, "find my phone could not play: ${it.message}") }.getOrNull()
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ FindPhone.stop(this) }, FindPhone.LIMIT_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        player?.run { runCatching { stop() }; release() }
        player = null
        getSystemService(Vibrator::class.java)?.cancel()
        ringing = false
        FindPhone.restoreVolume(this)
        super.onDestroy()
    }

    companion object {
        @Volatile
        var ringing = false
            private set
    }
}

/** The user tapped the ringing notification or its "Found it". */
class FoundReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = FindPhone.stop(context)
}
