package ai.hub.phone.app

import ai.hub.phone.core.Pairing
import ai.hub.phone.sessions.Target
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What the app on the computer hands to the one on the phone, as a link in a QR code: how to reach the hub and the
 * computer. Whoever has it can do the same as the phone, so nothing of it may be logged or kept.
 *
 * `aihub-preview://connect#v=1&hub=…&key=…&computer=…&password=…`, each value percent-encoded. It is all in the
 * fragment, since Android writes the rest of a link that is opened into the log of the system.
 */
class PhoneLink private constructor(val hub: Pairing?, val computer: Computer?) {
    /** [link]: a pairing link of Paseo that goes through its relay. */
    class Computer(val link: String, val password: String?) {
        override fun toString() = "Computer"
    }

    /** [message] is for the user, and has nothing of the link in it. */
    class Refused(override val message: String) : Exception(message)

    override fun toString() = "PhoneLink"

    fun text(): String = "$START#" + listOfNotNull(
        "v" to VERSION, hub?.let { "hub" to it.hubUrl }, hub?.let { "key" to it.key }, computer?.let { "computer" to it.link }, computer?.password?.let { "password" to it },
    ).joinToString("&") { (name, value) -> "$name=" + URLEncoder.encode(value, "UTF-8") }

    companion object {
        /** Its own, since `aihub:` belongs to the AI Hub app. */
        const val SCHEME = "aihub-preview"
        private const val START = "$SCHEME://connect"
        private const val VERSION = "1"

        /** What a phone can still read easily from a screen. */
        private const val LONGEST = 1200
        private val NAMES = setOf("v", "hub", "key", "computer", "password")

        /** Whether [text] wants to be such a link, right or wrong. */
        fun claims(text: String) = text.trim().startsWith("$SCHEME:", ignoreCase = true)

        /** Another device can only use an encrypted address. */
        fun fits(hub: Pairing): Boolean = runCatching { URI(hub.hubUrl) }.getOrNull()?.let { uri ->
            uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && Pairing.normalize(hub.hubUrl) == hub.hubUrl &&
                hub.key.all { it in '!'..'~' }
        } == true

        /** Not the address of a computer that only works on itself. */
        fun fits(computer: Computer): Boolean = Target.parse(computer.link)?.let { it.direct == null && it.address.startsWith("wss://") } == true &&
            computer.password?.let { it.isNotEmpty() && it.none(Char::isISOControl) } != false

        /** Throws [Refused], also when it would be too long to read. */
        fun of(hub: Pairing?, computer: Computer?): PhoneLink {
            if (hub == null && computer == null) throw Refused("There is nothing in it to connect.")
            if (hub?.let(::fits) == false || computer?.let(::fits) == false) throw Refused("It has an address without encryption, or one that cannot be used.")
            return PhoneLink(hub, computer).also { if (it.text().length > LONGEST) throw Refused(TOO_LONG) }
        }

        /** Refuses whatever is not exactly as above. */
        fun read(text: String): PhoneLink {
            if (text.length > LONGEST) throw Refused(TOO_LONG)
            if (!text.startsWith("$START#")) throw Refused(BROKEN)
            val parts = text.substringAfter('#').split('&').map { it.split('=') }
            if (parts.any { it.size != 2 }) throw Refused(BROKEN)
            val fields = parts.associate { (name, value) -> name to (runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull() ?: throw Refused(BROKEN)) }
            if (fields["v"] != VERSION) throw Refused("It is from another version of AI Hub Preview. Update the app on both devices.")
            if (fields.size != parts.size || !NAMES.containsAll(fields.keys)) throw Refused(BROKEN)
            if (("hub" in fields) != ("key" in fields) || ("password" in fields && "computer" !in fields)) throw Refused(BROKEN)
            val hub = fields["hub"]?.let { address ->
                runCatching { Pairing(address, fields.getValue("key")) }.getOrNull() ?: throw Refused("It has an address without encryption, or a wrong key.")
            }
            return of(hub, fields["computer"]?.let { Computer(it, fields["password"]) })
        }

        private const val BROKEN = "It is damaged, or not from AI Hub Preview."
        private const val TOO_LONG = "It is too long."
    }
}