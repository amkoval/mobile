package ai.hub.desktop

import ai.hub.phone.app.PhoneLink
import ai.hub.phone.core.Pairing
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.Phase
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.google.zxing.BinaryBitmap
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.RGBLuminanceSource
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** The phone is connected by a code. All addresses and keys are invented. */
@OptIn(ExperimentalTestApi::class)
class PhoneTest {
    private val hub = Pairing("https://hub.example", "invented-key-of-the-test-only-0001")
    private val computer = PhoneLink.Computer(offer("srv_one"), "invented password")

    /** As long as a real one. */
    private fun offer(server: String) = "https://app.example/#offer=" + Base64.getUrlEncoder().withoutPadding().encodeToString(
        """{"v":2,"serverId":"$server","daemonPublicKeyB64":"${"A".repeat(43)}=","relay":{"endpoint":"relay.example:443","useTls":true}}""".toByteArray(),
    )

    private fun DesktopComposeUiTest.code() = onAllNodesWithContentDescription("The code for your phone")
    private fun DesktopComposeUiTest.shown() = code().fetchSemanticsNodes().isNotEmpty()

    private fun Preview.pair() = runBlocking {
        host.app.phase.first { it != Phase.Loading }
        assertNull(host.hub.save(this@PhoneTest.hub))
        assertEquals(Configured.DONE, host.app.configure(this@PhoneTest.computer.link, this@PhoneTest.computer.password))
    }

    @Test
    fun showsTheCodeAfterTheWarningAndNotForLong() = Preview.run(1100, 1000, connect = false) { app ->
        app.has("Connections")
        onNodeWithText("Connections").performClick()
        app.has("Not connected. The sessions need it.")
        onNodeWithText("Connect your phone").assertDoesNotExist()
        onNodeWithText("Close").performClick()

        app.pair()
        onNodeWithText("Connections").performClick()
        app.has("Connect your phone")
        onNodeWithText("Connect your phone").performClick()
        app.has("let nobody photograph it")
        assertFalse(shown())
        app.picture("phone-warning")
        onNodeWithText("Show the code").performClick()
        app.until("the code") { shown() }

        // A camera reads from the picture what the phone then takes.
        val image = code().onFirst().captureToImage().toAwtImage()
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        val text = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, pixels)))).text
        assertEquals(PhoneLink.of(hub, computer).text(), text)
        assertEquals(hub, PhoneLink.read(text).hub)
        app.picture("phone-code")
        app.dark = true
        app.picture("phone-code-dark")

        mainClock.advanceTimeBy(110_000)
        assertTrue(shown())
        mainClock.advanceTimeBy(11_000)
        app.until("the code is gone") { !shown() }
        app.has("The code is hidden again.")
        app.picture("phone-hidden-dark")

        // A short look elsewhere, and a longer one.
        onNodeWithText("Show the code").performClick()
        app.until("the code") { shown() }
        app.focused = false
        mainClock.advanceTimeBy(4_000)
        app.focused = true
        mainClock.advanceTimeBy(10_000)
        assertTrue(shown())
        app.focused = false
        mainClock.advanceTimeBy(6_000)
        app.until("the code is gone") { !shown() }
        app.focused = true
        mainClock.advanceTimeBy(1_000)
        assertFalse(shown())

        // The window does not remember it.
        onNodeWithText("Show the code").performClick()
        app.until("the code") { shown() }
        onNodeWithText("Close").performClick()
        onNodeWithText("Connections").performClick()
        app.has("Connect your phone")
        assertFalse(shown())
        assertTrue(listOf(hub.key, computer.link, "invented password", PhoneLink.SCHEME).none { it in app.saved() })
    }

    @Test
    fun copiesTheLinkOnlyAfterTheWarningAndNeverShowsIt() = Preview.run(1100, 1000, connect = false) { app ->
        app.pair()
        app.has("Connections")
        onNodeWithText("Connections").performClick()
        app.has("Copy link")
        onNodeWithText("Copy link").performScrollTo().performClick()
        app.has("It is only for your own devices")
        app.picture("link-warning")
        assertNull(app.copied)
        onNodeWithText("Cancel").performClick()
        app.gone("It is only for your own devices")
        assertNull(app.copied)

        onNodeWithText("Copy link").performScrollTo().performClick()
        onNodeWithText("Copy").performScrollTo().performClick()
        app.has("Paste it within 60 seconds")
        assertEquals(PhoneLink.of(hub, computer).text(), app.copied)
        app.gone(PhoneLink.SCHEME)
        app.gone(hub.key)
        app.picture("link-copied")
        assertTrue(listOf(hub.key, computer.link, "invented password", PhoneLink.SCHEME).none { it in app.saved() })

        app.hasClipboard = false
        onNodeWithText("Copy link").performScrollTo().performClick()
        onNodeWithText("Copy").performScrollTo().performClick()
        app.has("The link was not copied.")
    }

    @Test
    fun leavesOutWhatAPhoneCannotReach() = Preview.run(1100, 1000, connect = false) { app ->
        runBlocking {
            app.host.app.phase.first { it != Phase.Loading }
            assertNull(app.host.hub.save(hub))
            assertEquals(Configured.DONE, app.host.app.configure("ws://127.0.0.1:1", null))
        }
        val some = runBlocking { app.host.phoneCode() }
        assertTrue(some.code != null && some.notes.single().startsWith("The computer is not in the code"))
        val none = runBlocking {
            assertNull(app.host.hub.save(app.hub, ""))
            app.host.phoneCode()
        }
        assertNull(none.code)
        assertEquals(2, none.notes.size)
    }

    @Test
    fun savesNothingBeforeConnect() = Preview.run(412, 860, connect = false) { app ->
        fun kept() = runBlocking { app.host.hub.access() to app.host.app.access()?.let { it.link to it.password } }
        val nothing: Pair<Pairing?, Pair<String, String?>?> = null to null
        val link = PhoneLink.of(hub, computer).text()
        app.has("Connections")

        app.host.offer(link)
        app.has("Connect this device?")
        app.has("hub.example")
        app.has("A computer with Paseo")
        app.gone("This replaces")
        assertEquals(nothing, kept())
        onNodeWithText("Cancel").performClick()
        app.gone("Connect this device?")
        assertEquals(nothing, kept())

        app.host.offer(link)
        app.has("Connect this device?")
        onNodeWithText("Connect").performClick()
        app.gone("Connect this device?")
        assertEquals(hub to (computer.link to computer.password), kept())

        // The camera may only show the text, so it can be pasted too.
        val other = PhoneLink.of(Pairing("https://other.example", hub.key), PhoneLink.Computer(offer("srv_two"), null)).text()
        onNodeWithText("Connections").performClick()
        app.has("A computer is paired.")
        onAllNodes(hasSetTextAction())[0].performTextInput(other)
        onAllNodesWithText("Connect")[0].performScrollTo().performClick()
        app.has("This replaces the connection to hub.example.")
        app.has("This replaces the computer that is connected now")
        app.picture("narrow-offer")
        app.dark = true
        app.picture("narrow-offer-dark")
        assertEquals(hub to (computer.link to computer.password), kept())
        onAllNodesWithText("Connect")[onAllNodesWithText("Connect").fetchSemanticsNodes().lastIndex].performClick()
        app.has("Reads the objectives from https://other.example")
        assertEquals(offer("srv_two") to null, kept().second)

        app.host.offer("$other&more=1")
        app.has("This code cannot be used.")
        onNodeWithText("Cancel").assertDoesNotExist()
        assertEquals("https://other.example", kept().first?.hubUrl)
    }
}