package ai.hub.phone

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import ai.hub.phone.core.PhoneCleanup
import ai.hub.phone.core.SelfUpdate
import java.io.File
import java.net.URI
import kotlin.concurrent.thread

/**
 * Installs a newer version of this app from its public release: twice a day when switched on, and on request. AI Hub
 * Admin does it when the user has switched that on there.
 */
object Updates {
    private const val JOB = 1
    private const val EVERY_MS = 12 * 3600_000L

    /** Follows the switch. */
    fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (!Settings(context).selfUpdate) return jobs.cancel(JOB)
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(JobInfo.Builder(JOB, ComponentName(context, UpdateJob::class.java)).setPeriodic(EVERY_MS).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build())
    }

    const val WITH_ADMIN = "Checking… If AI Hub Admin sends a notification, tap it to install."

    /** Blocks; returns what there is to say, and calls [withAdmin] before Admin takes over. Android ends the app when it replaces it. */
    @Synchronized
    fun check(context: Context, withAdmin: () -> Unit = {}): String {
        if (DrivingService.running || WakeState.now.listening) return "Not while the app is listening."
        if (Admin.updates(context)) {
            withAdmin()
            // One updater at a time: an installation of this app's own may still wait for the user.
            context.packageManager.packageInstaller.run { mySessions.forEach { runCatching { abandonSession(it.sessionId) } } }
            return runCatching { Admin.ask(context, "update_ai_hub", emptyList()) }.fold(PhoneCleanup::updated) { it.message ?: it.javaClass.simpleName }
        }
        if (!context.packageManager.canRequestPackageInstalls()) return "Allow \"Install unknown apps\" for AI Hub first."
        val apk = File(context.cacheDir, "update.apk")
        return try {
            val update = SelfUpdate(BuildConfig.UPDATE_SOURCE, BuildConfig.VERSION_CODE.toLong(), ::open).fetch(apk) ?: return "This is the newest version."
            install(context, apk)
            "Installing version ${update.versionName}…"
        } catch (e: Exception) {
            "No update: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            apk.delete()
        }
    }

    private fun open(url: String) = URI(url).toURL().openConnection().run {
        connectTimeout = 15_000
        readTimeout = 30_000
        useCaches = false
        getInputStream()
    }

    private fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Mutable: Android adds the result. The intent names the receiver, which is not exported.
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, Intent(context, InstallReceiver::class.java), flags or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            WakeLog.add(this, "update: ${Updates.check(this)}")
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}

/** Android's answer to an installation; when it wants the user's word, a notification leads to its question. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val question = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                val open = PendingIntent.getActivity(context, 1, question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val notification = Notification.Builder(context, HubApp.NOTICES).setSmallIcon(R.drawable.ic_mark).setContentTitle("Update AI Hub")
                    .setContentText("Tap to install the new version").setContentIntent(open).setAutoCancel(true).build()
                runCatching { context.getSystemService(NotificationManager::class.java).notify("update", 0, notification) }
            }
            else -> WakeLog.add(context, "update refused by Android (status $status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "no reason given"}")
        }
    }
}
