package ai.hub.phone

import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import ai.hub.phone.core.PhoneCleanup
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AI Hub Admin, the app with the rights over other apps. It takes a few named requests from this app only, each kind
 * once the user has switched it on there, and asks the user itself before it stops or restricts anything.
 *
 * Only the app with the certificate of the build setting is Admin. Any other one with its name is sent nothing, and
 * nothing it offers is opened.
 */
object Admin {
    const val PACKAGE = "ai.hub.admin"
    const val NOT_GENUINE = "An app on this phone has the name of AI Hub Admin but not its signature. AI Hub does not use it. Uninstall it unless you know where it comes from."
    private const val AUTHORITY = "$PACKAGE.hub"

    /** The version of the requests and answers; Admin says which app is too old when it has another one. */
    private const val CONTRACT = 1

    /** Admin takes an answer for a minute. */
    private const val ANSWER_S = 60L
    private const val QUESTION = 4711
    private const val GONE = "AI Hub Admin is not on this phone, or not the genuine one."

    /** Only for these does Admin ask the user; a question for anything else is not shown. */
    private val confirmed = setOf("stop", "restrict")

    /** What Admin's certificate must be; empty means that there is no Admin yet. A test puts its own here. */
    @Volatile
    internal var certificate = BuildConfig.ADMIN_CERTIFICATE

    /** The provider call itself; a test puts its own here. */
    @Volatile
    var call: (Context, String, Bundle) -> Bundle? = { context, method, extras -> context.contentResolver.call(Uri.parse("content://$AUTHORITY"), method, null, extras) }

    private var screen = WeakReference<Activity>(null)

    @Volatile
    private var closed: CountDownLatch? = null

    /** The genuine Admin is on this phone. Checked before every use, as the app can be replaced at any time. */
    fun installed(context: Context) = certificate.isNotEmpty() && provider(context) == PACKAGE && signers(context) == listOf(certificate)

    /** An app has Admin's name but another certificate. Without a certificate to compare with, nothing can be said. */
    fun pretended(context: Context): Boolean {
        if (certificate.isEmpty()) return false
        val signers = signers(context)
        return signers != null && signers != listOf(certificate) || provider(context).let { it != null && it != PACKAGE }
    }

    private fun provider(context: Context) = context.packageManager.resolveContentProvider(AUTHORITY, 0)?.packageName

    /** Null when no app has this name. */
    private fun signers(context: Context): List<String>? {
        val manager = context.packageManager
        val signatures = try {
            if (Build.VERSION.SDK_INT >= 28) manager.getPackageInfo(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
            else @Suppress("DEPRECATION", "PackageManagerGetSignatures") manager.getPackageInfo(PACKAGE, PackageManager.GET_SIGNATURES).signatures
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        return signatures.orEmpty().map { signer -> MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) } }
    }

    /** Blocks, for a change also while the user answers Admin's question. */
    fun ask(context: Context, method: String, packages: List<String>): String {
        val first = request(context, method) { putStringArrayList("packages", ArrayList(packages)) }
        if (method !in confirmed) return first.json()
        @Suppress("DEPRECATION")
        val question = first.getParcelable<PendingIntent>("confirm") ?: return first.json()
        check(installed(context)) { GONE }
        putToUser(question)
        // Admin knows the user's answer; this app does not judge it.
        return request(context, method) { putString("request", first.getString("request")) }.json()
    }

    /** Whether Admin may update this app: its switch for that is on. */
    fun updates(context: Context) = installed(context) && runCatching { PhoneCleanup.mayUpdate(ask(context, "version", emptyList())) }.getOrDefault(false)

    private fun request(context: Context, method: String, fill: Bundle.() -> Unit): Bundle {
        check(installed(context)) { GONE }
        val answer = call(context, method, Bundle().apply { putInt("contract", CONTRACT); fill() }) ?: error("AI Hub Admin did not answer.")
        answer.getString("error")?.let { error(it) }
        return answer
    }

    private fun Bundle.json() = getString("json") ?: error("AI Hub Admin did not answer.")

    @Synchronized
    private fun putToUser(question: PendingIntent) {
        val done = CountDownLatch(1)
        closed = done
        Handler(Looper.getMainLooper()).post {
            val opened = runCatching {
                // Android 14 and later open another app's screen only when this one, which is in front, agrees.
                val options = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
                screen.get()!!.startIntentSenderForResult(question.intentSender, QUESTION, null, 0, 0, 0, options)
            }
            if (opened.isFailure) done.countDown()
        }
        done.await(ANSWER_S, TimeUnit.SECONDS)
    }

    /** [activity] is in front and can show Admin's question. */
    fun shownOn(activity: Activity) {
        screen = WeakReference(activity)
    }

    /** Admin's question is closed. The screen that asked may have been replaced meanwhile, for example by a rotation. */
    fun closed(requestCode: Int) {
        if (requestCode == QUESTION) closed?.countDown()
    }
}
