package ai.hub.phone.core

import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put

/** A YouTube or YouTube Music playlist the user saved under a name. [first] is a video to start with, when known. */
data class Playlist(val name: String, val id: String, val app: PlayApp, val first: String? = null) {
    /**
     * The link that plays it. Opening the playlist's own page plays nothing, so the link names a video in
     * the list; without one, the player picks where to start.
     */
    fun playUrl(firstVideo: String? = first): String {
        val host = if (app == PlayApp.YOUTUBE_MUSIC) "music.youtube.com" else "www.youtube.com"
        return "https://$host/watch?" + (firstVideo?.let { "v=$it&" } ?: "") + "list=$id"
    }
}

/** What YouTube says about a playlist: its title and first video. */
data class PlaylistInfo(val title: String?, val first: String?)

object Playlists {
    const val NAME_MAX = 60
    private val ID = Regex("[A-Za-z0-9_-]{2,100}")
    private val VIDEO = Regex("[A-Za-z0-9_-]{11}")
    private val LINK = Regex("https?://\\S+")
    private val HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")

    /** Words that say "a playlist of mine" rather than which one, as [ContactMatch.words] folds them. */
    private val FILLER = listOf("my", "the", "playlist", "play list", "list", "called", "named", "мій", "моя", "мой", "плейлист", "плейліст", "список")
        .flatMap(ContactMatch::words).toSet()

    /** The playlist in a shared text or pasted link, still without a name. */
    fun fromText(text: String): Playlist {
        val link = LINK.find(text)?.value ?: throw ActionError("There is no link in that text.")
        val uri = try { URI(link) } catch (e: Exception) { throw ActionError("That link cannot be read.") }
        val host = uri.host?.lowercase()
        if (host !in HOSTS) throw ActionError("Only YouTube and YouTube Music playlists can be saved.")
        val query = (uri.rawQuery ?: "").split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val id = query["list"]?.takeIf(ID::matches) ?: throw ActionError("That link is not a playlist. Open the playlist itself and share it.")
        val first = (if (host == "youtu.be") uri.path?.trim('/') else query["v"])?.takeIf(VIDEO::matches)
        return Playlist("", id, if (host == "music.youtube.com") PlayApp.YOUTUBE_MUSIC else PlayApp.YOUTUBE, first)
    }

    /** The saved playlists a spoken name fits; "my playlist" alone fits all of them. */
    fun find(saved: List<Playlist>, spoken: String): List<Playlist> {
        val words = ContactMatch.words(spoken)
        val wanted = words.filter { it !in FILLER }
        val contacts = saved.map { Contact(it.name, it.id, id = it.id) }
        fun match(query: List<String>) = ContactMatch.find(contacts, query.joinToString(" ")).mapNotNull { c -> saved.firstOrNull { it.id == c.id } }
        return match(words).ifEmpty { if (wanted.isEmpty()) saved else match(wanted) }
    }

    /** Adds a playlist; the same playlist saved before, or another under the same name, is replaced. */
    fun add(saved: List<Playlist>, new: Playlist): List<Playlist> {
        val name = new.name.trim().replace(Regex("\\s+"), " ").take(NAME_MAX)
        if (ContactMatch.words(name).isEmpty()) throw ActionError("Give the playlist a name.")
        return saved.filter { it.id != new.id && ContactMatch.fold(it.name) != ContactMatch.fold(name) } + new.copy(name = name)
    }

    /** Reads YouTube's public feed of a playlist; null for one it does not show, such as a private playlist. */
    fun parseFeed(xml: String): PlaylistInfo {
        val title = Regex("<title>([^<]*)</title>").find(xml.substringBefore("<entry>"))?.groupValues?.get(1)?.let(::unescape)?.trim()
        val first = Regex("<yt:videoId>([A-Za-z0-9_-]{11})</yt:videoId>").find(xml)?.groupValues?.get(1)
        return PlaylistInfo(title?.ifEmpty { null }, first)
    }

    private fun unescape(text: String) = text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    fun toJson(list: List<Playlist>): String = buildJsonArray {
        list.forEach { p -> add(buildJsonObject { put("name", p.name); put("id", p.id); put("app", p.app.wire); p.first?.let { put("first", it) } }) }
    }.toString()

    fun fromJson(text: String): List<Playlist> = try {
        Json.parseToJsonElement(text).jsonArray.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(key: String) = (o[key] as? JsonPrimitive)?.content
            Playlist(s("name") ?: return@mapNotNull null, s("id")?.takeIf(ID::matches) ?: return@mapNotNull null, PlayApp.parse(s("app")), s("first")?.takeIf(VIDEO::matches))
        }
    } catch (e: Exception) {
        emptyList()
    }
}
