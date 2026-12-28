package ai.hub.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import ai.hub.phone.core.AppActivity
import ai.hub.phone.core.AppOutcome
import ai.hub.phone.core.AppResult
import ai.hub.phone.core.CleanupReport
import ai.hub.phone.core.PhoneApp
import ai.hub.phone.core.PhoneApps
import ai.hub.phone.core.PhoneCleanup

/**
 * Lists, stops and restricts the phone's apps through AI Hub Admin, or without it through AI Hub Test Host. They hold
 * the rights for it (wireless debugging, set up by the user); Android gives an ordinary app no way to do this. All
 * calls block.
 */
object PhoneControl {
    const val TEST_HOST = "ai.hub.testhost"
    const val TEST_HOST_APK = "https://github.com/amkoval/mobile/releases/download/test-host-android-latest/test-host.apk"
    private const val PERMISSION = "$TEST_HOST.permission.CLEANUP"
    const val TOO_OLD = "Update AI Hub Test Host. The one on this phone is too old for this."
    private const val PART_OF_ANDROID = "Part of Android"

    /** Asks the app with the rights for a method, with its app or its list of apps; a test puts its own here. */
    @Volatile
    var ask: (Context, String, String?, List<String>) -> String = { context, method, arg, packages ->
        // The genuine Admin's refusal is not a reason to go around it.
        if (Admin.installed(context)) Admin.ask(context, method, listOfNotNull(arg) + packages) else askTestHost(context, method, arg, packages)
    }

    /** The app to open, by its package, and its name. */
    fun helper(context: Context) = if (Admin.installed(context)) Admin.PACKAGE to "AI Hub Admin" else TEST_HOST to "AI Hub Test Host"

    private fun askTestHost(context: Context, method: String, arg: String?, packages: List<String>): String {
        val manager = context.packageManager
        val provider = manager.resolveContentProvider("$TEST_HOST.cleanup", PackageManager.GET_META_DATA)
        check(provider != null) { if (manager.getLaunchIntentForPackage(TEST_HOST) == null) "AI Hub Test Host is not installed on this phone." else TOO_OLD }
        // An older one would answer with its switch for stopping apps, which does not help here.
        check(method != "running" || provider.metaData?.containsKey(method) == true) { TOO_OLD }
        check(context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) { "Android does not let AI Hub use AI Hub Test Host. Install AI Hub again over this one." }
        val extras = Bundle().apply { putStringArrayList("packages", ArrayList(packages)) }
        val answer = context.contentResolver.call(Uri.parse("content://$TEST_HOST.cleanup"), method, arg, extras)
        answer?.getString("error")?.let { error(it) }
        return answer?.getString("json") ?: error("AI Hub Test Host did not answer.")
    }

    /** AI Hub's own background work is one entry of the list; the app itself is on the screen and stays. */
    private fun own(context: Context): PhoneApp {
        val works = listOfNotNull("listening".takeIf { WakeState.now.listening }, "hands-free mode".takeIf { DrivingService.running })
        return if (works.isEmpty()) PhoneApp(context.packageName, "AI Hub in the background", AppActivity.NONE)
        else PhoneApp(context.packageName, "AI Hub: ${works.joinToString(" and ")}", AppActivity.SERVICE)
    }

    fun apps(context: Context): List<PhoneApp> = PhoneCleanup.apps(ask(context, "state", null, emptyList())).filter { it.packageName != context.packageName } + own(context)

    /** Stops [wanted] as far as it still runs and is neither needed nor kept: the list on the screen may be old. */
    fun cleanUp(context: Context, wanted: Set<String>): CleanupReport {
        val settings = Settings(context)
        val apps = PhoneApps(apps(context), settings.keptApps)
        val (own, others) = apps.toStop.filter { it.packageName in wanted }.partition { it.packageName == context.packageName }
        val results = mutableListOf<AppResult>()
        // The others first: when the user declines or it fails, nothing at all is stopped.
        if (others.isNotEmpty()) results += PhoneCleanup.results(ask(context, "stop", null, others.map { it.packageName }), others)
        own.forEach { results += AppResult(it.packageName, it.label, AppOutcome.STOPPED, stopOwn(context)) }
        results += apps.kept.filter { it.running }.map { AppResult(it.packageName, it.label, AppOutcome.KEPT, "On your list") }
        results += apps.needed.filter { it.needed != PART_OF_ANDROID }.map { AppResult(it.packageName, it.label, AppOutcome.KEPT, it.needed) }
        return CleanupReport(System.currentTimeMillis(), results).also { settings.lastCleanup = it }
    }

    /** Stops one app, also one the user keeps out of [cleanUp]. What the phone needs stays, here and in the app with the rights. */
    fun stopOne(context: Context, packageName: String): AppResult {
        val app = apps(context).find { it.packageName == packageName && it.running } ?: return AppResult(packageName, packageName, AppOutcome.STOPPED, AppResult.NOT_RUNNING)
        app.needed?.let { return AppResult(packageName, app.label, AppOutcome.KEPT, it) }
        if (packageName == context.packageName) return AppResult(packageName, app.label, AppOutcome.STOPPED, stopOwn(context))
        return PhoneCleanup.results(ask(context, "stop", null, listOf(packageName)), listOf(app)).single()
    }

    private fun stopOwn(context: Context): String? {
        if (WakeState.now.listening) WakeWordService.stop(context)
        return if (DrivingService.running) DrivingService.park(context) else null
    }

    fun restrict(context: Context, packageName: String, on: Boolean) {
        PhoneCleanup.failure(ask(context, if (on) "restrict" else "unrestrict", packageName, emptyList()))?.let { error(it) }
    }

    /** Without the rights: apps with a lasting notification, then the AI apps on this phone. */
    fun byHand(context: Context): List<PhoneApp> {
        val packages = context.packageManager
        val lasting = MediaListener.lasting().orEmpty()
        return packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName && (it.packageName in lasting || it.packageName in PhoneCleanup.AI_APPS) }
            .map { PhoneApp(it.packageName, it.loadLabel(packages).toString(), if (it.packageName in lasting) AppActivity.SERVICE else AppActivity.NONE) }
            .sortedWith(compareBy({ it.activity }, { it.label.lowercase() }))
    }
}
