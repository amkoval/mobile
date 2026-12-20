package ai.hub.phone

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.MediaStore
import android.view.KeyEvent
import ai.hub.phone.core.ActionError
import ai.hub.phone.core.Battery
import ai.hub.phone.core.Contact
import ai.hub.phone.core.Device
import ai.hub.phone.core.MediaCommand
import ai.hub.phone.core.MediaSession
import ai.hub.phone.core.Playlist
import ai.hub.phone.core.PlaylistInfo
import ai.hub.phone.core.Playlists
import ai.hub.phone.core.Volume
import java.net.HttpURLConnection
import java.net.URL

/** The actions on Android itself: no Termux, Tasker or root needed. */
class AndroidDevice(private val context: Context) : Device {
    private val audio = context.getSystemService(AudioManager::class.java)

    override fun contacts(): List<Contact> {
        val resolver = context.contentResolver
        val nicknames = HashMap<String, MutableList<String>>()
        val nickColumns = arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.CommonDataKinds.Nickname.NAME)
        resolver.query(
            ContactsContract.Data.CONTENT_URI, nickColumns,
            "${ContactsContract.Data.MIMETYPE} = ?", arrayOf(ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE), null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val nick = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                nicknames.getOrPut(id) { mutableListOf() } += nick
            }
        }
        val out = mutableListOf<Contact>()
        val columns = arrayOf(
            Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY, Phone.IS_PRIMARY, Phone.CONTACT_ID,
        )
        resolver.query(Phone.CONTENT_URI, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                val id = c.getString(6)
                out += Contact(
                    name = name,
                    number = number,
                    label = label(c.getInt(2), c.getString(3)),
                    primary = c.getInt(4) != 0 || c.getInt(5) != 0,
                    id = id,
                    nicknames = id?.let { nicknames[it] }.orEmpty(),
                )
            }
        }
        return out
    }

    private fun label(type: Int, custom: String?): String? = when (type) {
        Phone.TYPE_MOBILE -> "mobile"
        Phone.TYPE_HOME -> "home"
        Phone.TYPE_WORK -> "work"
        Phone.TYPE_WORK_MOBILE -> "work mobile"
        Phone.TYPE_MAIN -> "main"
        Phone.TYPE_CUSTOM -> custom?.takeIf { it.isNotBlank() }?.lowercase()
        Phone.TYPE_OTHER -> "other"
        else -> null
    }

    override fun placeCall(number: String) {
        start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))
    }

    override fun openUrl(url: String, packageName: String?) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { packageName?.let { setPackage(it) } }
        try {
            start(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            // The app is not installed: let Android choose.
            if (packageName == null) throw ActionError("No app on the phone opens $url.")
            start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    override fun playFromSearch(query: String, packageName: String) {
        try {
            start(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(packageName).putExtra(android.app.SearchManager.QUERY, query))
        } catch (e: android.content.ActivityNotFoundException) {
            throw ActionError("YouTube Music is not installed on the phone.")
        }
    }

    override fun mediaKey(command: MediaCommand) {
        val code = when (command) {
            MediaCommand.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaCommand.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaCommand.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaCommand.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaCommand.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaCommand.STOP -> KeyEvent.KEYCODE_MEDIA_STOP
        }
        // Goes to the active media session, as a headset button would.
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    override fun musicVolume() = Volume(audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))

    override fun setMusicVolume(level: Int) {
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
    }

    override fun ring() = FindPhone.ring(context)

    override fun stopRinging() = FindPhone.stop(context)

    override fun battery(): Battery {
        val bm = context.getSystemService(BatteryManager::class.java)
        val percent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
        return Battery(percent, bm.isCharging)
    }

    override fun mediaSessions(): List<MediaSession>? {
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
        val controllers = try {
            manager.getActiveSessions(ComponentName(context, MediaListener::class.java))
        } catch (e: SecurityException) {
            return null // no notification access
        }
        return controllers.map { c ->
            val meta = c.metadata
            MediaSession(
                packageName = c.packageName,
                title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE),
                artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST),
                playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
            )
        }
    }

    override fun playlists(): List<Playlist> = Settings(context).playlists

    override fun playlistInfo(id: String): PlaylistInfo? = try {
        val connection = URL("https://www.youtube.com/feeds/videos.xml?playlist_id=" + Uri.encode(id)).openConnection() as HttpURLConnection
        connection.connectTimeout = 3_000
        connection.readTimeout = 3_000
        try {
            if (connection.responseCode == 200) Playlists.parseFeed(connection.inputStream.bufferedReader().use { it.readText() }) else null
        } finally {
            connection.disconnect()
        }
    } catch (e: java.io.IOException) {
        null
    }

    private fun start(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
