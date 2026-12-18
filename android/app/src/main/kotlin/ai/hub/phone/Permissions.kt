package ai.hub.phone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings

/** One thing Android has to allow: [runtime] is the permission to ask for, else [open] shows the settings page. */
class Access(
    val name: String,
    val why: String,
    val runtime: String? = null,
    val granted: (Context) -> Boolean = { it.checkSelfPermission(runtime!!) == PackageManager.PERMISSION_GRANTED },
    val open: (Activity) -> Intent = { Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri(it)) },
)

private fun appUri(context: Context) = Uri.parse("package:${context.packageName}")

/** Everything the app's actions need, in the order the screen shows it. */
val ACCESS: List<Access> = buildList {
    add(Access("Microphone", "Hear \"Hey Hub\" while music plays", Manifest.permission.RECORD_AUDIO))
    add(
        Access(
            "Notification access", "See what plays, to confirm commands",
            granted = { AndroidDevice(it).mediaSessions() != null },
            open = { Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS) },
        ),
    )
    add(
        Access(
            "Display over other apps", "Open the player or dialer from the background",
            granted = { AndroidSettings.canDrawOverlays(it) },
            open = { Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, appUri(it)) },
        ),
    )
    add(
        Access(
            "Unrestricted battery", "Receive commands while the phone sleeps",
            granted = { it.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(it.packageName) },
            open = { Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, appUri(it)) },
        ),
    )
    add(Access("Phone calls", "Place the calls you ask for", Manifest.permission.CALL_PHONE))
    add(Access("Contacts", "Find a number by name", Manifest.permission.READ_CONTACTS))
    if (Build.VERSION.SDK_INT >= 33) add(Access("Notifications", "Show messages and the listening controls", Manifest.permission.POST_NOTIFICATIONS))
}
