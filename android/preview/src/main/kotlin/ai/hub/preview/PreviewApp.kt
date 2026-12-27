package ai.hub.preview

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import ai.hub.app.host.Build
import ai.hub.app.host.PreviewHost
import ai.hub.phone.KeystoreVault
import ai.hub.phone.WebViewHost
import ai.hub.phone.app.Platform
import ai.hub.phone.sessions.ClientType
import ai.hub.phone.sessions.FileSaved
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher

class PreviewApp : Application() {
    /** One for the whole process, so the core outlives a window that Android makes anew. */
    val preview by lazy {
        // Android leaves this directory out of backups and of the transfer to a new phone.
        val folder = File(noBackupFilesDir, "preview")
        val worker = Executors.newSingleThreadExecutor { thread(start = false, isDaemon = true, name = "app", block = it::run) }
        PreviewHost(
            WebViewHost(this, "app-core"),
            KeystoreVault(File(folder, "computer"), "ai-hub-preview-computer"),
            KeystoreVault(File(folder, "hub"), "ai-hub-preview-hub"),
            FileSaved(File(folder, "saved")),
            Platform.ANDROID, ClientType.MOBILE, CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher()),
            Build(packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown", NEWEST) {
                listOf("LIBRARIES.txt", "session-core/NOTICES.txt").joinToString("\n") { name -> assets.open(name).bufferedReader().use { it.readText() } }
            },
            openLink = ::open,
        )
    }

    private fun open(link: String): Boolean = try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private companion object {
        /** Replaced by each build of main (.github/workflows/preview-android.yml). */
        const val NEWEST = "https://github.com/amkoval/mobile/releases/download/ai-hub-preview-android-latest/ai-hub-preview.apk"
    }
}
