package ai.hub.phone.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PlaylistsTest {
    private val workout = Playlist("Workout", "PLworkout_1", PlayApp.YOUTUBE_MUSIC)
    private val evening = Playlist("Вечір", "PLevening-2", PlayApp.YOUTUBE, "aaaaaaaaaaa")
    private val saved = listOf(workout, evening)

    private fun device(lists: List<Playlist>, info: PlaylistInfo? = null): Device {
        val base = FakeDevice()
        fake = base
        return object : Device by base {
            override fun playlists() = lists
            override fun playlistInfo(id: String) = info
        }
    }
    private var fake = FakeDevice()

    private fun play(device: Device, name: String) = Actions(device, confirmMs = 1_000, sleep = {}).run("phone_play", buildJsonObject { put("playlist", name) })

    @Test fun readsSharedLinks() {
        assertEquals(Playlist("", "PLabc_12-3", PlayApp.YOUTUBE), Playlists.fromText("Look: https://youtube.com/playlist?list=PLabc_12-3&si=xyz"))
        assertEquals(PlayApp.YOUTUBE_MUSIC, Playlists.fromText("https://music.youtube.com/playlist?list=PLabc&si=x").app)
        assertEquals("abcdefghijk", Playlists.fromText("https://www.youtube.com/watch?v=abcdefghijk&list=PLabc").first)
        assertEquals("abcdefghijk", Playlists.fromText("https://youtu.be/abcdefghijk?list=PLabc").first)
    }

    @Test fun refusesWhatIsNotAPlaylist() {
        for (text in listOf("no link", "https://youtu.be/abcdefghijk", "https://example.com/playlist?list=PLabc", "https://youtube.com/playlist?list=a%26b%20c")) {
            assertFailsWith<ActionError>(text) { Playlists.fromText(text) }
        }
    }

    @Test fun findsBySpokenName() {
        assertEquals(listOf(workout), Playlists.find(saved, "my workout playlist"))
        assertEquals(listOf(workout), Playlists.find(saved, "work out".replace(" ", "")))
        assertEquals(listOf(evening), Playlists.find(saved, "мій плейлист вечір"))
        assertEquals(saved, Playlists.find(saved, "my playlist"))
        assertEquals(emptyList(), Playlists.find(saved, "my jazz playlist"))
    }

    @Test fun addingReplacesTheSameListOrName() {
        assertEquals(listOf("Вечір", "Gym"), Playlists.add(saved, workout.copy(name = " Gym ")).map { it.name })
        assertEquals(listOf("Вечір", "workout"), Playlists.add(saved, Playlist("workout", "PLother", PlayApp.YOUTUBE)).map { it.name })
        assertFailsWith<ActionError> { Playlists.add(saved, workout.copy(name = " ! ")) }
    }

    @Test fun storesAndReadsBack() {
        assertEquals(saved, Playlists.fromJson(Playlists.toJson(saved)))
        assertEquals(emptyList(), Playlists.fromJson("broken"))
    }

    @Test fun readsTheFeed() {
        val xml = "<feed><title>Rock &amp; Roll</title><entry><yt:videoId>abcdefghijk</yt:videoId><title>Song</title></entry><entry><yt:videoId>zzzzzzzzzzz</yt:videoId></entry></feed>"
        assertEquals(PlaylistInfo("Rock & Roll", "abcdefghijk"), Playlists.parseFeed(xml))
        assertEquals(PlaylistInfo(null, null), Playlists.parseFeed(""))
    }

    @Test fun playsFromTheFirstSongOfTheList() {
        val device = device(saved, PlaylistInfo("x", "bbbbbbbbbbb"))
        fake.sessionSteps = listOf(emptyList(), listOf(MediaSession("com.google.android.apps.youtube.music", "Song", "Band", true)))
        val out = play(device, "workout")
        assertTrue(out.ok, out.text)
        assertEquals(listOf("open https://music.youtube.com/watch?v=bbbbbbbbbbb&list=PLworkout_1 com.google.android.apps.youtube.music"), fake.did)
        assertTrue(out.text.startsWith("Started the playlist \"Workout\". Playing now: \"Song - Band\""), out.text)
    }

    @Test fun withoutTheFeedUsesWhatItKnows() {
        play(device(saved), "вечір")
        assertEquals(listOf("open https://www.youtube.com/watch?v=aaaaaaaaaaa&list=PLevening-2 com.google.android.youtube"), fake.did)
        play(device(saved), "workout")
        assertEquals(listOf("open https://music.youtube.com/watch?list=PLworkout_1 com.google.android.apps.youtube.music"), fake.did)
    }

    @Test fun asksOrExplainsInsteadOfGuessing() {
        val several = play(device(saved), "my playlist")
        assertFalse(several.ok)
        assertTrue("Workout" in several.text && "Вечір" in several.text, several.text)
        assertTrue("Saved playlists: Workout, Вечір" in play(device(saved), "jazz").text)
        assertTrue("No playlists are saved" in play(device(emptyList()), "jazz").text)
        assertTrue(fake.did.isEmpty())
        assertTrue(play(device(listOf(workout)), "my playlist").ok)
    }

    @Test fun listsThem() {
        val out = Actions(device(saved)).run("phone_playlists", buildJsonObject { })
        assertEquals("Saved playlists: Workout, Вечір.", out.text)
    }
}
