package ai.hub.phone

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaMetadata
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.util.Log
import ai.hub.phone.core.HandBack
import ai.hub.phone.core.MediaCommand
import ai.hub.phone.core.WakeDebounce
import ai.hub.phone.core.WakeWords
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Test build of the music wake word: listens on the microphone while music plays for "Hey Hub, stop",
 * "pause", "play", "next" and "previous", runs them on the media session, confirms with a short tone and
 * writes what happened to [WakeLog]. A foreground service of type microphone; Android lets it open the
 * microphone only when started from the app's screen or a tap on its notification.
 *
 * When another app (an assistant's voice mode) takes the microphone, Android silences this one; the
 * service keeps the microphone open and goes on by itself when the other app lets go. It stops after
 * [STOP_AFTER_IDLE_MS] in which nothing played and the microphone was not taken.
 */
class WakeWordService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null
    private val main = Handler(Looper.getMainLooper())
    /** Commands run here, so the microphone keeps being read while one waits for the player. */
    private val commands: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "wake-command") }
    private val debounce = WakeDebounce(DEBOUNCE_MS)
    @Volatile private var hits = 0
    private var startedAt = 0L
    private var batteryAtStart: Int? = null
    @Volatile private var silenced = false
    @Volatile private var recordSessionId = -1
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopListening(STOPPED_BY_USER)
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        val via = intent?.getStringExtra(EXTRA_VIA) ?: "unknown"
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            WakeLog.add(this, "not started ($via): microphone permission missing")
            WakeState.set(false, "The microphone is not allowed")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            // The microphone type exists from Android 11; Android 10 refuses a type it does not know.
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification("Starting…"))
            }
        } catch (e: Exception) {
            WakeLog.add(this, "not started ($via): Android refused the microphone service: ${e.javaClass.simpleName}: ${e.message}")
            WakeState.set(false, "Android refused the microphone; see Logs")
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        WakeState.set(true, "Starting…")
        hits = 0
        startedAt = SystemClock.elapsedRealtime()
        batteryAtStart = battery()
        val settings = Settings(this)
        WakeLog.add(
            this,
            "started ($via): source ${settings.wakeSource}, threshold ${settings.wakeThreshold}, tone ${if (settings.wakeTone) "on" else "off"}, " +
                "hand back ${settings.wakeHandBack.label}, battery ${batteryAtStart ?: "?"}%",
        )
        worker = Thread({ listen(settings) }, "wake-word").also { it.start() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        if (WakeState.now.listening) WakeState.set(false, "")
        worker?.join(2_000)
        commands.shutdownNow()
        super.onDestroy()
    }

    private fun stopListening(reason: String) {
        if (running) {
            val minutes = (SystemClock.elapsedRealtime() - startedAt) / 60_000.0
            WakeLog.add(this, "stopped: $reason; listened ${"%.1f".format(minutes)} min, heard $hits, battery ${batteryAtStart ?: "?"}% → ${battery() ?: "?"}%")
        }
        running = false
        WakeState.set(false, if (reason == STOPPED_BY_USER) "" else "Stopped: $reason")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Opens and starts the microphone, or returns null (and logs why when [report]). */
    @android.annotation.SuppressLint("MissingPermission") // checked in onStartCommand
    private fun openMicrophone(settings: Settings, report: Boolean): AudioRecord? {
        val source = if (settings.wakeSource == "VOICE_COMMUNICATION") MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minBuffer = AudioRecord.getMinBufferSize(WakeWordEngine.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(source, WakeWordEngine.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, CHUNK * 4))
        } catch (e: Exception) {
            if (report) WakeLog.add(this, "microphone failed: ${e.javaClass.simpleName}: ${e.message}")
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            if (report) WakeLog.add(this, "microphone not available (state ${record.state})")
            record.release()
            return null
        }
        recordSessionId = record.audioSessionId
        try {
            record.startRecording()
        } catch (e: Exception) {
            if (report) WakeLog.add(this, "microphone did not start: ${e.javaClass.simpleName}: ${e.message}")
            record.release()
            return null
        }
        return record
    }

    private fun closeMicrophone(record: AudioRecord) {
        runCatching { record.stop() }
        record.release()
    }

    private fun listen(settings: Settings) {
        val engine = try {
            WakeWordEngine(this, settings.wakeThreshold)
        } catch (e: Throwable) {
            WakeLog.add(this, "engine failed to load: ${e.javaClass.simpleName}: ${e.message}")
            main.post { stopListening("engine failed") }
            return
        }
        var record: AudioRecord? = openMicrophone(settings, report = true)
        if (record == null) {
            engine.release()
            main.post { stopListening("microphone not available") }
            return
        }
        watchSilencing()
        update("Listening for \"${WakeWordEngine.PHRASE}\"")
        val buffer = ShortArray(CHUNK)
        val samples = FloatArray(CHUNK)
        var minuteStart = SystemClock.elapsedRealtime()
        var energy = 0.0
        var count = 0L
        var lastActive = SystemClock.elapsedRealtime()
        var lastPlaybackCheck = 0L
        var lastReadError = 0
        var lastReopen = 0L
        var reopenReported = false
        try {
            while (running) {
                val now = SystemClock.elapsedRealtime()
                // Idle stop: nothing played for a while. Being silenced by an assistant does not count as idle.
                if (now - lastPlaybackCheck >= 5_000) {
                    lastPlaybackCheck = now
                    val sessions = mediaControllers()
                    if (silenced || sessions == null || sessions.any { it.playbackState?.state == PlaybackState.STATE_PLAYING }) lastActive = now
                    if (now - lastActive > STOP_AFTER_IDLE_MS) {
                        main.post { stopListening("nothing played for ${STOP_AFTER_IDLE_MS / 60_000} min") }
                        break
                    }
                }
                if (now - minuteStart >= 60_000) {
                    val rms = sqrt(energy / maxOf(count, 1))
                    val db = if (rms > 0) 20 * log10(rms) else -120.0
                    WakeLog.add(this, "minute: level ${"%.0f".format(db)} dBFS, silenced $silenced, playing ${playingController() != null}, heard $hits so far")
                    minuteStart = now
                    energy = 0.0
                    count = 0
                }

                // A dead microphone (the audio server restarted, or an older Android took it away): open it again every 5 s.
                val mic = record
                if (mic == null) {
                    if (now - lastReopen >= 5_000) {
                        lastReopen = now
                        record = openMicrophone(settings, report = !reopenReported)
                        if (record != null) {
                            WakeLog.add(this, "microphone reopened")
                            reopenReported = false
                        } else if (!reopenReported) {
                            WakeLog.add(this, "microphone could not be reopened; retrying every 5 s")
                            reopenReported = true
                        }
                    }
                    SystemClock.sleep(200)
                    continue
                }
                val n = mic.read(buffer, 0, CHUNK)
                if (n <= 0) {
                    if (n < 0 && n != lastReadError) WakeLog.add(this, "microphone read error $n")
                    if (n < 0) lastReadError = n
                    if (n == AudioRecord.ERROR_DEAD_OBJECT) {
                        closeMicrophone(mic)
                        record = null
                    }
                    SystemClock.sleep(50)
                    continue
                }
                if (lastReadError != 0) {
                    WakeLog.add(this, "microphone reads again")
                    lastReadError = 0
                }
                for (i in 0 until n) {
                    val v = buffer[i] / 32768f
                    samples[i] = v
                    energy += (v * v).toDouble()
                }
                count += n
                val heard = engine.accept(if (n == CHUNK) samples else samples.copyOf(n)) ?: continue
                val command = WakeWords.command(heard)
                if (command == null) {
                    WakeLog.add(this, "heard an unknown keyword \"$heard\"; ignored")
                } else if (silenced) {
                    // The other app is the one listening now, and it confirms itself.
                    WakeLog.add(this, "heard \"${WakeWords.spoken(heard)}\" while silenced; ignored")
                } else if (debounce.accept(command, now)) {
                    hits++
                    lastActive = now
                    val number = hits
                    runCatching { commands.execute { runCommand(heard, command, number, now) } }
                }
            }
        } finally {
            recordingCallback?.let { getSystemService(AudioManager::class.java).unregisterAudioRecordingCallback(it) }
            record?.let { closeMicrophone(it) }
            engine.release()
        }
    }

    private class Done(val confirmed: Boolean, val text: String)

    /** Runs one heard command on the media session, logs it, confirms it with a tone and maybe hands back. */
    private fun runCommand(keyword: String, command: MediaCommand, number: Int, heardAt: Long) {
        val done = try {
            when (command) {
                MediaCommand.PAUSE, MediaCommand.STOP -> pause(heardAt)
                MediaCommand.PLAY -> play(heardAt)
                MediaCommand.NEXT, MediaCommand.PREVIOUS -> skip(command, heardAt)
                MediaCommand.PLAY_PAUSE -> Done(false, "is not a wake word command")
            }
        } catch (e: Exception) {
            Done(false, "failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        val spoken = WakeWords.spoken(keyword)
        WakeLog.add(this, "HEARD \"$spoken\" #$number: ${command.wire} ${done.text}")
        update("Last: \"$spoken\" ${if (done.confirmed) "done" else "not confirmed"}; listening")
        val settings = Settings(this)
        // While another app has the microphone, it is the one talking to the user: no tone of ours.
        if (settings.wakeTone && !silenced) tone(done.confirmed)
        if (WakeWords.handsBack(command)) handBack(settings.wakeHandBack)
    }

    private fun pause(heardAt: Long): Done {
        val controller = playingController()
        if (controller != null) controller.transportControls.pause() else AndroidDevice(this).mediaKey(MediaCommand.PAUSE)
        val via = controller?.let { "session ${it.packageName}" } ?: "media key"
        if (controller == null && mediaControllers() == null) return Done(false, "via $via (cannot confirm: no notification access)")
        val ms = waitFor(heardAt, 2_000) {
            if (controller != null) controller.playbackState?.state != PlaybackState.STATE_PLAYING else playingController() == null
        }
        return if (ms != null) Done(true, "paused via $via in $ms ms") else Done(false, "via $via (not confirmed in 2 s)")
    }

    private fun play(heardAt: Long): Done {
        playingController()?.let { return Done(true, "already playing in ${it.packageName}") }
        val sessions = mediaControllers()
        // The list is sorted by priority: the first paused session is the most recent one.
        val controller = sessions?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED }
        if (controller != null) controller.transportControls.play() else AndroidDevice(this).mediaKey(MediaCommand.PLAY)
        val via = controller?.let { "session ${it.packageName}" } ?: "media key"
        if (sessions == null) return Done(false, "via $via (cannot confirm: no notification access)")
        val ms = waitFor(heardAt, 3_000) {
            if (controller != null) controller.playbackState?.state == PlaybackState.STATE_PLAYING else playingController() != null
        }
        return if (ms != null) Done(true, "playing via $via in $ms ms") else Done(false, "via $via (not playing after 3 s)")
    }

    private fun skip(command: MediaCommand, heardAt: Long): Done {
        val controller = playingController() ?: mediaControllers()?.firstOrNull()
        val before = title(controller)
        if (controller == null) {
            AndroidDevice(this).mediaKey(command)
        } else if (command == MediaCommand.NEXT) {
            controller.transportControls.skipToNext()
        } else {
            controller.transportControls.skipToPrevious()
        }
        val via = controller?.let { "session ${it.packageName}" } ?: "media key"
        if (controller == null && mediaControllers() == null) return Done(false, "via $via (cannot confirm: no notification access)")
        var after: String? = null
        val ms = waitFor(heardAt, 3_000) {
            val now = title(controller ?: mediaControllers()?.firstOrNull())
            after = now
            now != null && now != before
        }
        return if (ms != null) {
            Done(true, "via $via in $ms ms: \"${before ?: "?"}\" → \"${after ?: "?"}\"")
        } else {
            val hint = if (command == MediaCommand.PREVIOUS) "; the player may have restarted the track" else ""
            Done(false, "via $via (title still \"${before ?: "?"}\" after 3 s$hint)")
        }
    }

    private fun title(controller: MediaController?): String? = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)

    /** Polls [check] until [timeoutMs] after [since]; returns the milliseconds from [since], or null. */
    private fun waitFor(since: Long, timeoutMs: Long, check: () -> Boolean): Long? {
        while (SystemClock.elapsedRealtime() - since < timeoutMs) {
            val ok = try { check() } catch (e: Exception) { false }
            if (ok) return SystemClock.elapsedRealtime() - since
            SystemClock.sleep(50)
        }
        return null
    }

    /** A short beep when the command took effect; a low tone when it could not be confirmed. */
    private fun tone(confirmed: Boolean) {
        try {
            val generator = ToneGenerator(AudioManager.STREAM_MUSIC, TONE_VOLUME)
            if (confirmed) generator.startTone(ToneGenerator.TONE_PROP_BEEP, 150) else generator.startTone(ToneGenerator.TONE_PROP_NACK, 300)
            main.postDelayed({ runCatching { generator.release() } }, 800)
        } catch (e: Exception) {
            WakeLog.add(this, "tone failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** After stop or pause: opens the chosen assistant so the user can talk to it. */
    private fun handBack(choice: HandBack) {
        if (choice == HandBack.NONE) return
        val overlay = if (AndroidSettings.canDrawOverlays(this)) "yes" else "no"
        main.post {
            try {
                val opened = when (choice) {
                    HandBack.CHATGPT, HandBack.CLAUDE -> {
                        // An explicit launcher intent needs no package visibility; it fails when the app is not installed.
                        val pkg = choice.packageName ?: ""
                        startActivity(
                            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                        )
                        "the ${choice.label} app"
                    }
                    else -> try {
                        startActivity(Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "the default assistant (voice command)"
                    } catch (e: ActivityNotFoundException) {
                        startActivity(Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "the default assistant (assist)"
                    }
                }
                WakeLog.add(this, "handed back: opened $opened (display over other apps: $overlay)")
            } catch (e: ActivityNotFoundException) {
                WakeLog.add(this, "hand back to ${choice.label} failed: not installed or no such app (display over other apps: $overlay)")
            } catch (e: Exception) {
                WakeLog.add(this, "hand back to ${choice.label} failed: ${e.javaClass.simpleName}: ${e.message} (display over other apps: $overlay)")
            }
        }
    }

    /** Follows whether Android silences this microphone because another app (an assistant) took it. */
    private fun watchSilencing() {
        if (Build.VERSION.SDK_INT < 29) return
        val audio = getSystemService(AudioManager::class.java)
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == recordSessionId } ?: return
                if (mine.isClientSilenced != silenced) {
                    silenced = mine.isClientSilenced
                    WakeLog.add(this@WakeWordService, if (silenced) "SILENCED: another app took the microphone; waiting" else "microphone back")
                    update(if (silenced) "Microphone taken by another app; waiting" else "Listening for \"${WakeWordEngine.PHRASE}\"")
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
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("AI Hub listens for \"Hey Hub\" commands")
            .setContentText(text)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Stop", stop).build())
            .build()
    }

    private fun update(text: String) {
        // A command can finish after listening stopped; its notification would then stay behind.
        if (!running) return
        WakeState.set(true, text)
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
        /** Stops after this long with nothing playing and the microphone not taken by another app. */
        private const val STOP_AFTER_IDLE_MS = 10 * 60_000L
        private const val TONE_VOLUME = 80
        private const val STOPPED_BY_USER = "stopped by the user"

        /** Starts listening from the app's own screen. */
        fun start(context: Context, via: String) {
            val intent = Intent(context, WakeWordService::class.java).setAction(ACTION_START).putExtra(EXTRA_VIA, via)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "could not start", e)
                WakeLog.add(context, "not started ($via): ${e.javaClass.simpleName}: ${e.message}")
                WakeState.set(false, "Could not start; see Logs")
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, WakeWordService::class.java).setAction(ACTION_STOP))
        }

        /** Offers listening once music was started, when the user wants that and the microphone is allowed. */
        fun offerAfterPlay(context: Context) {
            val allowed = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (allowed && Settings(context).wakeAfterPlay && !WakeState.now.listening) offer(context)
        }

        /** After phone_play: a notification whose tap starts listening (a tap lets Android open the microphone). */
        fun offer(context: Context) {
            val tap = Intent(context, WakeWordService::class.java).setAction(ACTION_START).putExtra(EXTRA_VIA, "notification tap")
            val pending = PendingIntent.getForegroundService(context, 2, tap, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(context, HubApp.NOTICES)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle("Tap to listen for \"Hey Hub\" commands")
                .setContentText("Say \"Hey Hub\" and stop, pause, play, next or previous. It waits while an assistant uses the microphone.")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000L)
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(OFFER_ID, n) }
            WakeLog.add(context, "offered listening after phone_play")
        }
    }
}
