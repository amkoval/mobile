package ai.hub.phone.core

import java.net.URI
import java.net.URLDecoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * The code a sign-in on the home computer waits for. The card the user allows names the number of a one-time key.
 * Only a request with that same key gets a code, sealed so that nobody but the home computer can read it.
 */
object SignInCode {
    /** How long an allowed card may be followed by its request for the code. */
    const val VALID_MS = 20 * 60_000L

    // The home computer puts outside text behind "| ", so no command can write this line.
    private val KEY_LINE = Regex("^Code key: ([0-9a-f]{64})$", RegexOption.MULTILINE)
    private val CODE = Regex("[\\x21-\\x7e]{10,300}")
    private const val PAGE = "https://accounts.google.com/o/oauth2/auth?"
    private val EXPECTED = mapOf(
        "response_type" to "code",
        "client_id" to "32555940559.apps.googleusercontent.com",
        "redirect_uri" to "https://sdk.cloud.google.com/authcode.html",
        "code_challenge_method" to "S256",
    )

    /** The number of the key named on a command's card, or null. */
    fun keyOn(card: InboxItem): String? = if (card.confirm && card.intact) KEY_LINE.findAll(card.text).singleOrNull()?.groupValues?.get(1) else null

    /** The number of the key that [item] wants the code sealed for, or null. */
    fun keyOf(item: InboxItem): String? = runCatching {
        MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(item.publicKey!!)).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** Google's own page for its command line program, and nothing else. */
    fun linkOk(url: String?): Boolean = runCatching {
        val uri = URI(url!!)
        val fields = uri.rawQuery.split("&").map { it.split("=", limit = 2).map { part -> URLDecoder.decode(part, "UTF-8") } }
        url.startsWith(PAGE) && uri.rawFragment == null && fields.map { it[0] }.toSet().size == fields.size &&
            EXPECTED.all { (name, value) -> fields.any { it[0] == name && it.getOrNull(1) == value } }
    }.getOrDefault(false)

    fun valid(code: String) = CODE.matches(code)

    fun seal(item: InboxItem, code: String): String {
        require(valid(code)) { "This is not a whole code." }
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(item.publicKey!!)))
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        // Said in full: by default Java and Android use SHA-1 for a part of it.
        cipher.init(Cipher.ENCRYPT_MODE, key, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
        return Base64.getEncoder().encodeToString(cipher.doFinal(code.toByteArray(Charsets.UTF_8)))
    }
}
