package ai.hub.preview

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Takes the link that the camera read from the code of the computer, and is gone before it is seen. The main window
 * gets no intent with the link, so Android cannot give it back after a rotation, a restart or from the recent apps.
 */
class LinkActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val link = intent.dataString
        val again = state != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        intent = Intent()
        if (link != null && !again) (application as PreviewApp).preview.offer(link)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}