package ai.hub.phone

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast

/** Each thing Android has to allow, with a green check mark once it is granted. */
class PermissionsActivity : Activity() {
    private val rows = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = column()
        column.addView(titleBar("Permissions"))
        column.gap(16)
        val card = card()
        ACCESS.forEachIndexed { index, access ->
            val end = FrameLayout(this)
            val row = row(access.name, text(access.why, 13f, Palette.muted), end) { ask(index, access) }
            rows += {
                val granted = access.granted(this)
                end.removeAllViews()
                end.addView(
                    if (granted) icon(R.drawable.ic_check, Palette.green, 28)
                    else text("Allow", 14f, bold = true).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(8), dp(16), dp(8)); background = rounded(0xFF5B4BE0.toInt(), 18) },
                    FrameLayout.LayoutParams(if (granted) dp(28) else FrameLayout.LayoutParams.WRAP_CONTENT, if (granted) dp(28) else FrameLayout.LayoutParams.WRAP_CONTENT),
                )
                row.contentDescription = "${access.name}, ${if (granted) "allowed" else "not allowed"}. ${access.why}"
            }
            card.addView(row)
        }
        column.addView(card)
        show(column)
    }

    override fun onResume() {
        super.onResume()
        rows.forEach { it() }
    }

    private fun ask(index: Int, access: Access) {
        if (access.runtime != null && !access.granted(this)) requestPermissions(arrayOf(access.runtime), index)
        else openSettings(access)
    }

    private fun openSettings(access: Access) {
        // The battery dialog does nothing once granted; the app's settings page shows it instead.
        val intent = if (access.granted(this) && access.name == "Unrestricted battery") Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) else access.open(this)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "This phone has no settings page for that.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        rows.forEach { it() }
        // Refused for good: Android shows no dialog any more, only the settings page helps.
        val refused = grantResults.firstOrNull() == PackageManager.PERMISSION_DENIED
        if (refused && !shouldShowRequestPermissionRationale(permissions[0])) ACCESS.getOrNull(requestCode)?.let(::openSettings)
    }
}
