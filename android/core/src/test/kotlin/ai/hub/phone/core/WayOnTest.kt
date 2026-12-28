package ai.hub.phone.core

import ai.hub.phone.core.WayOn.Go
import ai.hub.phone.core.WayOn.Goal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The reasons are the exact texts of AI Hub Test Host 0.1.118 and of AI Hub Admin of the same source. */
class WayOnTest {
    private val host = "AI Hub Test Host"
    private val admin = "AI Hub Admin"

    private fun stop(reason: String, helper: String = host) = WayOn.of(reason, helper, Goal.STOP)

    private fun check(way: WayOn, title: String, go: Go = Go.HELPER) {
        assertEquals(title, way.title)
        assertEquals(go, way.go)
        assertNull(way.message)
        assertTrue(way.button in way.steps.joinToString(), "the steps name the button")
    }

    @Test
    fun pairs() {
        check(stop("Wireless debugging: pair with wireless debugging in $host"), "Pair your phone once to stop apps")
        check(stop("Wireless debugging: the phone has forgotten the pairing; pair again in $host"), "Pair your phone again to stop apps")
        check(WayOn.of("Wireless debugging: pair with wireless debugging in $host", host, Goal.LOOK), "Pair your phone once to see what runs")
        val way = stop("Wireless debugging in $admin: pair with wireless debugging in $admin", admin)
        check(way, "Pair your phone once to stop apps")
        assertFalse(host in way.toString())
        assertTrue("notification from $admin." in way.steps[3])
    }

    @Test
    fun turnsWirelessDebuggingOnWithoutPairing() {
        val off = "wireless debugging is off or the phone is not on Wi-Fi; turn it on in the developer options"
        for (way in listOf(stop("Wireless debugging: $off"), stop("Wireless debugging in $admin: $off", admin))) {
            check(way, "Turn on wireless debugging to stop apps")
            assertFalse(way.steps.any { "pair" in it.lowercase() })
            assertTrue(way.notes.any { "restart" in it })
        }
    }

    @Test
    fun namesTheSwitchThatIsOff() {
        val stops = stop("Phone cleanup is off. In $host turn on \"Let AI Hub stop other apps\".")
        check(stops, "Turn on \"Let AI Hub stop other apps\"")
        assertEquals("Under \"System tab of AI Hub\", turn on \"Let AI Hub stop other apps\".", stops.steps[1])
        check(WayOn.of("AI Hub may not see what runs. In $host turn on \"Let AI Hub see what runs\".", host, Goal.LOOK), "Turn on \"Let AI Hub see what runs\"")

        val see = "This is off. In $admin turn on \"See what runs\"."
        assertEquals("Under \"AI Hub may\", turn on \"See what runs\".", WayOn.of(see, admin, Goal.LOOK).steps[1])
        assertEquals("Under \"AI Hub may\", turn on \"See what runs\". Also turn on \"Stop and restrict apps\".", stop(see, admin).steps[1])
    }

    @Test
    fun installsOrUpdates() {
        check(stop("$host is not installed on this phone."), "Install $host to stop apps", Go.DOWNLOAD)
        check(stop("Update $host. The one on this phone is too old for this."), "Update $host to stop apps")
        check(stop("Update $admin. The one on this phone is too old for this AI Hub.", admin), "Update $admin to stop apps")
        check(stop("Update AI Hub. The one on this phone is too old for this $admin.", admin), "Update AI Hub to stop apps", Go.OWN_UPDATE)
    }

    @Test
    fun neverHidesAnotherReason() {
        val connection = listOf("Wireless debugging: wireless debugging did not answer", "Wireless debugging: could not connect to wireless debugging: pair with wireless debugging in x", "$host did not answer.")
        val others = listOf("Android did not say which apps run.", "Android does not let AI Hub use $host. Install AI Hub again over this one.", "wireless debugging is offline", "")
        for (reason in connection + others) {
            val way = stop(reason)
            assertEquals(if (reason in connection) reason.removePrefix("Wireless debugging: ").replaceFirstChar(Char::uppercase) else reason, way.message)
            assertEquals(Go.AGAIN, way.go)
            assertEquals(reason in connection, way.steps.any { "Wi-Fi" in it }, reason)
        }
    }
}
