package ai.hub.phone

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import ai.hub.phone.core.MediaCommand
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Test build of the music wake word: listens for "Hey Hub, stop" on the microphone while music plays,
 * pauses the playing media session when it hears it, and writes what happened to [WakeLog].
 * A foreground service of type microphone; Android lets it open the microphone only when started from
 * the app's screen or a tap on its notification, which is one of the things this build measures.
 */
class WakeWordService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null
    private val main = Handler(Looper.getMainLooper())
    private var hits = 0
    private var startedAt = 0L
    private var batteryAtStart: Int? = null
    private var silenced = false
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopListening("stopped by the user")
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        val via = intent?.getStringExtra(EXTRA_VIA) ?: "unknown"
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            WakeLog.add(this, "not started ($via): microphone permission missing")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification("Starting…"))
            }
        } catch (e: Exception) {
            WakeLog.add(this, "not started ($via): Android refused the microphone service: ${e.javaClass.simpleName}: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        hits = 0
        startedAt = SystemClock.elapsedRealtime()
        batteryAtStart = battery()
        val settings = Settings(this)
        WakeLog.add(this, "started ($via): source ${settings.wakeSource}, threshold ${settings.wakeThreshold}, battery ${batteryAtStart ?: "?"}%")
        worker = Thread({ listen(settings) }, "wake-word").also { it.start() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.join(2_000)
        super.onDestroy()
    }

    private fun stopListening(reason: String) {
        if (running) {
            val minutes = (SystemClock.elapsedRealtime() - startedAt) / 60_000.0
            WakeLog.add(this, "stopped: $reason; listened ${"%.1f".format(minutes)} min, heard $hits, battery ${batteryAtStart ?: "?"}% → ${battery() ?: "?"}%")
        }
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @android.annotation.SuppressLint("MissingPermission") // checked in onStartCommand
    private fun listen(settings: Settings) {
        val engine = try {
            WakeWordEngine(this, settings.wakeThreshold)
        } catch (e: Throwable) {
            WakeLog.add(this, "engine failed to load: ${e.javaClass.simpleName}: ${e.message}")
            main.post { stopListening("engine failed") }
            return
        }
        val source = if (settings.wakeSource == "VOICE_COMMUNICATION") MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minBuffer = AudioRecord.getMinBufferSize(WakeWordEngine.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(source, WakeWordEngine.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, CHUNK * 4))
        } catch (e: Exception) {
            WakeLog.add(this, "microphone failed: ${e.javaClass.simpleName}: ${e.message}")
            engine.release()
            main.post { stopListening("microphone failed") }
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            WakeLog.add(this, "microphone not available (state ${record.state})")
            record.release()
            engine.release()
            main.post { stopListening("microphone not available") }
            return
        }
        watchSilencing(record)
        record.startRecording()
        update("Listening for \"${WakeWordEngine.PHRASE}\"")
        val buffer = ShortArray(CHUNK)
        val samples = FloatArray(CHUNK)
        var lastHit = 0L
        var minuteStart = SystemClock.elapsedRealtime()
        var energy = 0.0
        var count = 0L
        var lastPlaying = SystemClock.elapsedRealtime()
        var lastPlaybackCheck = 0L
        try {
            while (running) {
                val n = record.read(buffer, 0, CHUNK)
                if (n <= 0) {
                    if (n < 0) WakeLog.add(this, "microphone read error $n")
                    SystemClock.sleep(50)
                    continue
                }
                for (i in 0 until n) {
                    val v = buffer[i] / 32768f
                    samples[i] = v
                    energy += (v * v).toDouble()
                }
                count += n
                val heard = engine.accept(if (n == CHUNK) samples else samples.copyOf(n))
                val now = SystemClock.elapsedRealtime()
                if (heard != null && now - lastHit > DEBOUNCE_MS) {
                    lastHit = now
                    hits++
                    onHeard()
                }
                if (now - minuteStart >= 60_000) {
                    val rms = sqrt(energy / maxOf(count, 1))
                    val db = if (rms > 0) 20 * log10(rms) else -120.0
                    WakeLog.add(this, "minute: level ${"%.0f".format(db)} dBFS, silenced $silenced, playing ${playingController() != null}, heard $hits so far")
                    minuteStart = now
                    energy = 0.0
                    count = 0
                }
                if (now - lastPlaybackCheck >= 5_000) {
                    lastPlaybackCheck = now
                    val sessions = mediaControllers()
                    if (sessions == null || sessions.any { it.playbackState?.state == PlaybackState.STATE_PLAYING }) lastPlaying = now
                    if (now - lastPlaying > STOP_AFTER_IDLE_MS) {
                        main.post { stopListening("nothing played for ${STOP_AFTER_IDLE_MS / 1000} s") }
                        break
                    }
                }
            }
        } finally {
            recordingCallback?.let { getSystemService(AudioManager::class.java).unregisterAudioRecordingCallback(it) }
            runCatching { record.stop() }
            record.release()
            engine.release()
        }
    }

    /** Pauses what plays and logs how long the pause took; optionally opens the Claude app. */
    private fun onHeard() {
        val heardAt = SystemClock.elapsedRealtime()
        val controller = playingController()
        val via: String
        if (controller != null) {
            controller.transportControls.pause()
            via = "session ${controller.packageName}"
        } else {
            AndroidDevice(this).mediaKey(MediaCommand.PAUSE)
            via = "media key"
        }
        var pausedMs: Long? = null
        while (SystemClock.elapsedRealtime() - heardAt < 2_000) {
            if (controller == null || controller.playbackState?.state != PlaybackState.STATE_PLAYING) {
                pausedMs = SystemClock.elapsedRealtime() - heardAt
                break
            }
            SystemClock.sleep(50)
        }
        WakeLog.add(this, "HEARD \"${WakeWordEngine.PHRASE}\" #$hits: paused via $via ${pausedMs?.let { "in $it ms" } ?: "(not confirmed in 2 s)"}")
        update("Heard it $hits time(s); listening")
        if (Settings(this).wakeOpenClaude) {
            val launch = packageManager.getLaunchIntentForPackage(CLAUDE)
            if (launch == null) {
                WakeLog.add(this, "Claude app not installed")
            } else {
                runCatching { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onSuccess { WakeLog.add(this, "opened the Claude app") }
                    .onFailure { WakeLog.add(this, "could not open Claude: ${it.message}") }
            }
        }
    }

    private fun watchSilencing(record: AudioRecord) {
        if (Build.VERSION.SDK_INT < 29) return
        val audio = getSystemService(AudioManager::class.java)
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId } ?: return
                if (mine.isClientSilenced != silenced) {
                    silenced = mine.isClientSilenced
                    WakeLog.add(this@WakeWordService, if (silenced) "SILENCED: another app took the microphone" else "microphone back")
                    update(if (silenced) "Microphone taken by another app" else "Listening for \"${WakeWordEngine.PHRASE}\"")
                }
            }
        }
        audio.registerAudioRecordingCallback(callback, main)
        recordingCallback = callback
    }

    private fun mediaControllers(): List<MediaController>? = try {
        getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(this, MediaListener::class.java))
    } catch (e: SecurityException) {
        null
    }

    private fun playingController(): MediaController? =
        mediaControllers()?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }

    private fun battery(): Int? =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, HubApp.WAKE)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("AI Hub listens for \"${WakeWordEngine.PHRASE}\"")
            .setContentText(text)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Stop", stop).build())
            .build()
    }

    private fun update(text: String) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) }
    }

    companion object {
        private const val TAG = "AiHubWake"
        const val ACTION_START = "ai.hub.phone.wake.START"
        const val ACTION_STOP = "ai.hub.phone.wake.STOP"
        const val EXTRA_VIA = "via"
        const val NOTIFICATION_ID = 4242
        const val OFFER_ID = 4243
        private const val CHUNK = 1_600 // 100 ms at 16 kHz
        private const val DEBOUNCE_MS = 3_000L
        private const val STOP_AFTER_IDLE_MS = 120_000L
        private const val CLAUDE = "com.anthropic.claude"

        /** Starts listening from the app's own screen. */
        fun start(context: Context, via: String) {
            val intent = Intent(context, WakeWordService::class.java).setAction(ACTION_START).putExtra(EXTRA_VIA, via)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "could not start", e)
                WakeLog.add(context, "not started ($via): ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, WakeWordService::class.java).setAction(ACTION_STOP))
        }

        /** After phone_play: a notification whose tap starts listening (a tap lets Android open the microphone). */
        fun offer(context: Context) {
            val tap = Intent(context, WakeWordService::class.java).setAction(ACTION_START).putExtra(EXTRA_VIA, "notification tap")
            val pending = PendingIntent.getForegroundService(context, 2, tap, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(context, HubApp.NOTICES)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Tap to listen for \"${WakeWordEngine.PHRASE}\"")
                .setContentText("Close Claude's voice mode first; saying it pauses the music.")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000L)
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(OFFER_ID, n) }
            WakeLog.add(context, "offered listening after phone_play")
        }
    }
}
