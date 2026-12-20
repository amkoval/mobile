package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class FakeDevice : Device {
    val did = mutableListOf<String>()
    override fun ring() { did += "ring" }
    override fun stopRinging() { did += "quiet" }
    var contactList = listOf(
        Contact("Anna", "+380 50 111-22-33"),
        Contact("Anna Maria", "+380501112244"),
        Contact("Bob Smith", "+1 (555) 010-0000"),
        Contact("Bob Smith", "+15550100000"),
        Contact("Bob Stone", "+15550109999"),
    )
    var volume = Volume(7, 15)

    override fun contacts() = contactList
    override fun placeCall(number: String) { did += "call $number" }
    override fun openUrl(url: String, packageName: String?) { did += "open $url ${packageName ?: "-"}" }
    override fun playFromSearch(query: String, packageName: String) { did += "search $query $packageName" }
    override fun mediaKey(command: MediaCommand) { did += "media ${command.wire}" }
    override fun musicVolume() = volume
    override fun setMusicVolume(level: Int) { did += "volume $level" }
    override fun battery() = Battery(81, false)
    /** What mediaSessions() returns on each call; the last entry repeats. Null: no notification access. */
    var sessionSteps: List<List<MediaSession>?> = listOf(emptyList())
    var sessionCalls = 0
    override fun mediaSessions(): List<MediaSession>? = sessionSteps[minOf(sessionCalls++, sessionSteps.size - 1)]
}

private fun args(vararg pairs: Pair<String, Any>): JsonObject = buildJsonObject {
    for ((k, v) in pairs) when (v) {
        is String -> put(k, v)
        is Number -> put(k, v)
        else -> error("type")
    }
}

class ActionsTest {
    private val device = FakeDevice()
    private val actions = Actions(device, confirmMs = 2_000, sleep = {})
    private val yt = "com.google.android.youtube"

    @Test fun callsANumberWithoutFormatting() {
        val out = actions.run("phone_call", args("number" to "+380 (50) 123-45-67"))
        assertTrue(out.ok, out.text)
        assertEquals(listOf("call +380501234567"), device.did)
    }

    @Test fun exactContactNameWinsOverPartialMatches() {
        val out = actions.run("phone_call", args("contact" to "anna"))
        assertTrue(out.ok, out.text)
        assertEquals("Calling Anna (+380501112233).", out.text)
        assertEquals(JsonPrimitive("Anna"), out.data!!["contact"])
    }

    @Test fun sameNumberTwiceIsOneMatch() {
        val out = actions.run("phone_call", args("contact" to "Bob Smith"))
        assertTrue(out.ok, out.text)
        assertEquals(listOf("call +15550100000"), device.did)
    }

    @Test fun severalNumbersAskWhichOne() {
        val out = actions.run("phone_call", args("contact" to "bob"))
        assertFalse(out.ok)
        assertTrue(out.text.startsWith("Several numbers match \"bob\""), out.text)
        assertTrue(device.did.isEmpty())
    }

    @Test fun refusesWhatIsNotANumberAndUnknownContacts() {
        assertFalse(actions.run("phone_call", args("number" to "call;rm")).ok)
        assertEquals("No contact matches \"Zed\".", actions.run("phone_call", args("contact" to "Zed")).text)
        assertFalse(actions.run("phone_call", args()).ok)
        assertTrue(device.did.isEmpty())
    }

    @Test fun opensLinksInYouTubeByDefaultAndRefusesOtherSchemes() {
        assertTrue(actions.run("phone_play", args("url" to "https://youtu.be/abc")).ok)
        assertFalse(actions.run("phone_play", args("url" to "intent://evil")).ok)
        assertEquals(listOf("open https://youtu.be/abc com.google.android.youtube"), device.did)
    }

    @Test fun queriesSearchYouTubeOrPlayInMusic() {
        actions.run("phone_play", args("query" to "lo fi beats"))
        actions.run("phone_play", args("query" to "Okean Elzy", "app" to "youtube_music"))
        actions.run("phone_play", args("query" to "x", "app" to "default"))
        assertEquals(
            listOf(
                "open https://www.youtube.com/results?search_query=lo+fi+beats com.google.android.youtube",
                "search Okean Elzy com.google.android.apps.youtube.music",
                "open https://www.youtube.com/results?search_query=x -",
            ),
            device.did,
        )
    }

    private fun song(title: String, playing: Boolean = true) = MediaSession("com.google.android.apps.youtube.music", title, "Artist", playing)

    @Test fun pauseIsConfirmedByThePlayer() {
        device.sessionSteps = listOf(listOf(song("One")), listOf(song("One")), listOf(song("One", playing = false)))
        val out = actions.run("phone_media", args("command" to "pause"))
        assertTrue(out.ok, out.text)
        assertEquals("Paused \"One - Artist\" in YouTube Music.", out.text)
        assertEquals(JsonPrimitive(true), out.data!!["confirmed"])
        assertEquals(JsonPrimitive(false), out.data!!["playing"])
    }

    @Test fun pauseThatDoesNotTakeIsAFailure() {
        device.sessionSteps = listOf(listOf(song("One")))
        val out = actions.run("phone_media", args("command" to "pause"))
        assertFalse(out.ok, out.text)
        assertTrue(out.text.contains("still plays"), out.text)
    }

    @Test fun nextWaitsForANewTitle() {
        device.sessionSteps = listOf(listOf(song("One")), listOf(song("One")), listOf(song("Two")))
        val out = actions.run("phone_media", args("command" to "next"))
        assertTrue(out.ok, out.text)
        assertEquals("Playing now: \"Two - Artist\" in YouTube Music.", out.text)
    }

    @Test fun playThatDoesNotStartIsAFailure() {
        device.sessionSteps = listOf(listOf(song("One", playing = false)))
        assertFalse(actions.run("phone_media", args("command" to "play")).ok)
    }

    @Test fun mediaWithoutNotificationAccessIsNotChecked() {
        device.sessionSteps = listOf(null)
        val out = actions.run("phone_media", args("command" to "pause"))
        assertTrue(out.ok, out.text)
        assertTrue(out.text.contains("Not checked"), out.text)
    }

    @Test fun mediaVolumeAndStatus() {
        assertTrue(actions.run("phone_media", args("command" to "next")).ok)
        assertFalse(actions.run("phone_media", args("command" to "explode")).ok)
        assertEquals("Media volume set to 8 of 15.", actions.run("phone_volume", args("percent" to 50)).text)
        assertEquals("Media volume set to 15 of 15.", actions.run("phone_volume", args("percent" to 150)).text)
        assertEquals(listOf("media next", "volume 8", "volume 15"), device.did)
        assertEquals("Phone is online, battery 81% (not charging), nothing playing.", actions.run("phone_status", args()).text)
    }

    @Test fun ringsUntilStopped() {
        assertTrue(actions.run("phone_find", args()).ok)
        assertTrue(actions.run("phone_find", args("action" to "stop")).ok)
        assertTrue(!actions.run("phone_find", args("action" to "explode")).ok)
        assertEquals(listOf("ring", "quiet"), device.did)
    }

    @Test fun unknownToolAndMissingPermissionAreReported() {
        assertTrue(actions.run("phone_fly", args()).text.contains("update the app"))
        val denied = Actions(object : Device by device {
            override fun placeCall(number: String) = throw SecurityException("CALL_PHONE")
        })
        val out = denied.run("phone_call", args("number" to "+380501234567"))
        assertFalse(out.ok)
        assertTrue(out.text.contains("permission is missing"), out.text)
    }

    @Test fun playConfirmsTheNewSongPlays() {
        val old = MediaSession(yt, "Old song", "X", true)
        val new = MediaSession(yt, "Boulevard of Broken Dreams", "Green Day", true)
        device.sessionSteps = listOf(listOf(old), listOf(old), listOf(new))
        val out = actions.run("phone_play", args("url" to "https://www.youtube.com/watch?v=Soa3gO7tL-c"))
        assertTrue(out.ok, out.text)
        assertTrue(out.text.endsWith("Playing now: \"Boulevard of Broken Dreams - Green Day\" in YouTube."), out.text)
        assertEquals(JsonPrimitive(true), out.data!!["playing"])
    }

    @Test fun playSaysWhenNothingPlays() {
        device.sessionSteps = listOf(listOf(MediaSession(yt, "Song", null, false)))
        val out = actions.run("phone_play", args("url" to "https://youtu.be/abc"))
        assertTrue(out.text.contains("Not playing after 2 s"), out.text)
        assertEquals(JsonPrimitive(false), out.data!!["playing"])
    }

    @Test fun playPressesPlayOnceWhenThePlayerStaysPaused() {
        val paused = MediaSession(yt, "Boulevard of Broken Dreams", "Green Day", false)
        // Paused for the first 3 looks (0, 0.5, 1 s); the play key at 1 s (half of 2 s) starts it.
        device.sessionSteps = listOf(listOf(paused), listOf(paused), listOf(paused), listOf(paused), listOf(paused.copy(playing = true)))
        val out = actions.run("phone_play", args("url" to "https://www.youtube.com/watch?v=Soa3gO7tL-c"))
        assertTrue(out.text.endsWith("Playing now: \"Boulevard of Broken Dreams - Green Day\" in YouTube."), out.text)
        assertEquals(1, device.did.count { it == "media play" })
    }

    @Test fun playNeverPressesPlayForAnotherApp() {
        device.sessionSteps = listOf(listOf(MediaSession("com.spotify.music", "Other", null, false)))
        actions.run("phone_play", args("url" to "https://youtu.be/abc"))
        assertFalse(device.did.contains("media play"))
    }

    @Test fun sameSongAgainCountsAsPlayingAtTheEnd() {
        device.sessionSteps = listOf(listOf(MediaSession(yt, "Song", null, true)))
        val out = actions.run("phone_play", args("url" to "https://youtu.be/abc"))
        assertTrue(out.text.endsWith("Playing now: \"Song\" in YouTube."), out.text)
    }

    @Test fun withoutNotificationAccessPlaybackIsNotChecked() {
        device.sessionSteps = listOf(null)
        val out = actions.run("phone_play", args("url" to "https://youtu.be/abc"))
        assertTrue(out.ok)
        assertTrue(out.text.contains("allow notification access"), out.text)
        assertEquals(kotlinx.serialization.json.JsonNull, out.data!!["playing"])
        assertTrue(actions.run("phone_status", args()).text.contains("media unknown"))
    }

    @Test fun statusSaysWhatPlays() {
        device.sessionSteps = listOf(listOf(MediaSession(yt, "Song", "Band", true)))
        val out = actions.run("phone_status", args())
        assertEquals("Phone is online, battery 81% (not charging), playing \"Song - Band\" in YouTube.", out.text)
    }
}
