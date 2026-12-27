package ai.hub.phone.sessions

import java.net.URI
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// What the platform supplies to Sessions. Android has a web view, files and the Keystore; a desktop app can start the
// same core with Node.

/** Runs the session core and carries its messages, without looking into them. */
interface CoreHost {
    /** Whether its core can connect to a daemon without a relay. A web view cannot: the daemon refuses web pages. */
    val direct: Boolean get() = true

    /** Starts a core that may reach [address] (such as `wss://relay.example:443`) and nothing else. */
    fun start(address: String, listener: Listener): Core

    interface Core {
        /** Hands over one message. Messages keep their order. */
        fun post(text: String)

        /** Ends the core. After this the listener hears nothing more. */
        fun end()
    }

    /** May be called on any thread, but in order. */
    interface Listener {
        fun said(text: String)
        fun ended(why: End)
    }

    enum class End {
        /** The core or its process is gone; it can be started again. */
        DIED,

        /** This device cannot run it, such as with a web view that is too old. */
        UNSUPPORTED,
    }
}

/** Keeps one secret, encrypted by the system. */
interface Vault {
    /** Null when there is none. Throws when it can no longer be read. */
    fun read(): String?
    fun write(secret: String?)
}

/** Texts by key, in the private storage of the app, outside any backup. A write is done when the call returns. */
interface Saved {
    fun all(): Map<String, String>
    fun write(key: String, value: String?)
    fun clear()
}

/** How to reach the computer: [link] is what the user gave, see [Target]. Nothing of it may be logged. */
@Serializable
internal class Access(val link: String, val password: String?, val clientId: String) {
    override fun toString() = "Access"
}

/**
 * What the app itself has to know of a pairing link or a direct address: which computer it is for, and the one address
 * the core connects to. [direct] is the address as the core wants it, null for a pairing link.
 */
internal class Target private constructor(val computer: String, val address: String, val direct: String?) {
    companion object {
        /** Null when it is neither. The core checks the rest of a pairing link. */
        fun parse(link: String): Target? = runCatching {
            val text = link.trim()
            if (text.startsWith("ws://") || text.startsWith("wss://")) direct(text) else paired(text)
        }.getOrNull()

        private fun paired(link: String): Target {
            val encoded = link.substringAfter("#offer=", "").trim()
            val offer = lenient.decodeFromString<Content>(String(Base64.getUrlDecoder().decode(encoded.trimEnd('=')), Charsets.UTF_8))
            require(offer.serverId.isNotEmpty())
            return Target(offer.serverId, address(if (offer.relay.useTls == true) "wss" else "ws", offer.relay.endpoint), null)
        }

        /** Such as `ws://127.0.0.1:6767`. A daemon answers under `/ws` only, so that part may be left out. */
        private fun direct(text: String): Target {
            val uri = URI(text)
            require(uri.rawPath in listOf("", "/", "/ws") && uri.rawQuery == null && uri.rawFragment == null)
            val address = address(uri.scheme, uri.rawAuthority.lowercase())
            return Target("$address/ws", address, "$address/ws")
        }

        /** Only an address: this text becomes a rule of the web view. */
        private fun address(scheme: String, endpoint: String): String {
            val address = URI("$scheme://$endpoint")
            require(address.host != null && address.rawAuthority == endpoint && address.rawUserInfo == null)
            require(endpoint.all { it.isLetterOrDigit() || it in ".-:[]" })
            return address.toString()
        }

        private val lenient = Json { ignoreUnknownKeys = true }
        private val LOOPBACK = setOf("127.0.0.1", "localhost", "[::1]")
    }

    /** Unencrypted only within the device itself. */
    val secure get() = address.startsWith("wss://") || URI(address).host in LOOPBACK

    @Serializable
    private class Content(val serverId: String, val relay: Relay)

    @Serializable
    private class Relay(val endpoint: String, val useTls: Boolean? = null)
}
