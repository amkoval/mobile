package ai.hub.phone.app

import ai.hub.phone.core.Pairing
import java.net.URLEncoder
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneLinkTest {
    private val key = "invented+key/with=signs&more"
    private val hub = Pairing("https://hub.example", key)

    private fun offer(endpoint: String = "relay.example:443", tls: Boolean = true) =
        "https://app.example/#offer=" + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"v":2,"serverId":"srv_x","daemonPublicKeyB64":"AAAA","relay":{"endpoint":"$endpoint","useTls":$tls}}""".toByteArray())

    private fun escaped(text: String) = URLEncoder.encode(text, "UTF-8")
    private fun refused(text: String) = assertFailsWith<PhoneLink.Refused>(text) { PhoneLink.read(text) }.message

    @Test
    fun comesBackAsItWas() {
        val text = PhoneLink.of(hub, PhoneLink.Computer(offer(), "pass & wörd +1 %")).text()
        // Android writes what is before the "#" into its log.
        assertEquals("aihub-preview://connect", text.substringBefore('#'))
        assertTrue(text.length < 500, "${text.length}")
        val back = PhoneLink.read(text)
        assertEquals(hub, back.hub)
        assertEquals(offer(), back.computer!!.link)
        assertEquals("pass & wörd +1 %", back.computer.password)
        assertEquals("PhoneLink Computer", "$back ${back.computer}")

        assertNull(PhoneLink.read(PhoneLink.of(hub, null).text()).computer)
        val only = PhoneLink.read(PhoneLink.of(null, PhoneLink.Computer(offer(), null)).text())
        assertNull(only.hub)
        assertNull(only.computer!!.password)
    }

    @Test
    fun refusesWhatIsNotExactlyThat() {
        val good = "aihub-preview://connect#v=1&hub=${escaped("https://hub.example")}&key=${escaped(key)}"
        assertEquals(hub, PhoneLink.read(good).hub)

        assertTrue("another version" in refused(good.replace("v=1", "v=2")))
        assertTrue("another version" in refused(good.replace("v=1&", "")))
        for (bad in listOf(
            "$good&more=1", "$good&hub=${escaped("https://other.example")}", "$good&", "$good&v", good.replace("key=", "Key="), "$good%", "$good%zz", "$good&password=x",
            good.substringBefore("&key"), "aihub-preview://connect#v=1", "aihub-preview://connect", "aihub-preview://connect?v=1#v=1", good.replace("connect#", "other#"), good.replace("aihub-preview:", "aihub:"), " $good", "",
        )) refused(bad)

        assertEquals("It is too long.", refused("$good&password=" + "x".repeat(1200)))
        assertEquals("It is too long.", assertFailsWith<PhoneLink.Refused> { PhoneLink.of(hub, PhoneLink.Computer(offer(), "x".repeat(1200))) }.message)
        // It does not repeat what it refused.
        assertFalse("example" in refused("$good&more=1"))
    }

    @Test
    fun refusesAddressesThatAreNotEncryptedOrMisleading() {
        fun withHub(address: String, key: String = this.key) = "aihub-preview://connect#v=1&hub=${escaped(address)}&key=${escaped(key)}"
        for (address in listOf("http://hub.example", "http://127.0.0.1:3000", "https://hub.example@evil.example", "https://", "https://hub.example?x=1", "https://hub.example#x", "https://hub.example/mcp", "file:///x", "hub.example")) refused(withHub(address))
        refused(withHub("https://hub.example", "short"))
        refused(withHub("https://hub.example", "invented key with a\nline break"))

        fun withComputer(link: String) = "aihub-preview://connect#v=1&computer=${escaped(link)}"
        PhoneLink.read(withComputer(offer()))
        for (link in listOf(offer(tls = false), offer("127.0.0.1:6767", tls = false), "ws://127.0.0.1:6767", "wss://computer.example", "https://app.example/", offer("user@relay.example:443"))) refused(withComputer(link))
        refused(withComputer(offer()) + "&password=")
        refused(withComputer(offer()) + "&password=a%0Ab")
        assertFalse(PhoneLink.fits(Pairing("http://127.0.0.1:3000", key)))
        assertFalse(PhoneLink.fits(PhoneLink.Computer("ws://127.0.0.1:6767", null)))
    }

    @Test
    fun knowsWhatClaimsToBeOne() {
        assertTrue(PhoneLink.claims(" aihub-preview://connect#v=9"))
        assertFalse(PhoneLink.claims("aihub://pair?url=x"))
        assertFalse(PhoneLink.claims("https://hub.example"))
    }
}