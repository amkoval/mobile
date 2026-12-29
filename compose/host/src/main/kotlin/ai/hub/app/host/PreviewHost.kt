package ai.hub.app.host

import ai.hub.app.ui.AppState
import ai.hub.app.ui.Look
import ai.hub.phone.app.About
import ai.hub.phone.app.AppHost
import ai.hub.phone.app.AskProblem
import ai.hub.phone.app.HubReading
import ai.hub.phone.app.InterfaceChoice
import ai.hub.phone.app.InterfaceSetting
import ai.hub.phone.app.Microphone
import ai.hub.phone.app.Permission
import ai.hub.phone.app.PhoneLink
import ai.hub.phone.app.Platform
import ai.hub.phone.app.SecretClipboard
import ai.hub.phone.app.SecretCopy
import ai.hub.phone.app.Services
import ai.hub.phone.app.Unanswered
import ai.hub.phone.sessions.ClientType
import ai.hub.phone.sessions.Configured
import ai.hub.phone.sessions.CoreHost
import ai.hub.phone.sessions.PermissionRequest
import ai.hub.phone.sessions.Saved
import ai.hub.phone.sessions.Vault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A picture of squares, [size] on each side. */
class Code(val size: Int, val dark: (x: Int, y: Int) -> Boolean)

/** The code for the phone, and what the user has to know of it. [code]: null when there is nothing a phone could use. */
class PhoneCode(val code: Code?, val notes: List<String>)

/** A link that was opened or pasted, and waits for the user. */
sealed interface Offered {
    class Usable(val link: PhoneLink) : Offered
    class Refused(val why: String) : Offered
}

/** What is connected now and would be replaced. [hub]: its address. [sameComputer]: null when there is none. */
class Replaced(val hub: String?, val sameComputer: Boolean?)

/** What the window says of this build. [newest]: the address of the newest one; null when it is updated in another way. [licences] blocks. */
class Build(val version: String, val newest: String?, val licences: () -> String)

/**
 * AI Hub Preview without its window: the app core, the hub it reads, and what the core may ask of this app.
 *
 * It is not a device of the hub yet: it reads with the phone key, and never registers, makes a key or answers there. So
 * what waits at the hub is answered in the AI Hub app. [openLink] opens an address outside the app; false: it cannot.
 * [draw] makes a QR code of a text; null: this app shows none. [interfaces]: those that can draw it here, the standard one first.
 * [microphone]: null when this app cannot dictate. [clipboard]: null when this app cannot copy the link of its connections.
 */
class PreviewHost(
    core: CoreHost,
    computer: Vault,
    hub: Vault,
    saved: Saved,
    val platform: Platform,
    clientType: ClientType,
    scope: CoroutineScope,
    val build: Build,
    private val draw: ((String) -> Code)? = null,
    private val microphone: Microphone? = null,
    interfaces: List<InterfaceChoice.Choice> = listOf(COMPOSE),
    clipboard: SecretClipboard? = null,
    private val openLink: suspend (String) -> Boolean,
) {
    val hub = HubAccess(hub)

    private val reviewed = MutableStateFlow<About.Session?>(null)

    /** The request of a session that the requester has to decide on now, in the window of the host. */
    val review: StateFlow<About.Session?> = reviewed.asStateFlow()

    private val services = object : Services {
        override val hub = HubReading { this@PreviewHost.hub.client() }

        override suspend fun open(link: String) {
            if (!openLink(link)) throw Unanswered(AskProblem.FAILED)
        }

        override suspend fun review(about: About) {
            if (about !is About.Session || about.request.route != PermissionRequest.Route.HERE) throw Unanswered(AskProblem.UNAVAILABLE)
            reviewed.value = about
        }

        override suspend fun permission(permission: Permission): Boolean = throw Unanswered(AskProblem.UNAVAILABLE)

        override val microphone get() = this@PreviewHost.microphone
    }

    /** Which interface draws the window. */
    val setting = InterfaceSetting(saved, interfaces)

    val app = AppHost(core, computer, saved, services, setting, platform, scope, clientType)

    /** The screens get only this, and it gets only the link. */
    val state = AppState(app, canDictate = microphone != null)

    /** One after the other, so that the newest is the one that stays. */
    private val writer = Dispatchers.IO.limitedParallelism(1)

    /** Beside the texts of the core, which does not get it. */
    val look = Look(saved.all()[LOOK]) { text -> scope.launch(writer) { runCatching { saved.write(LOOK, text) } } }

    val showsPhoneCode get() = draw != null

    /** Made anew each time, and kept nowhere. */
    suspend fun phoneCode(): PhoneCode = link("code").let { (link, notes) -> PhoneCode(link?.let { draw?.invoke(it.text()) }, notes) }

    private val copy = clipboard?.let { SecretCopy(it, scope) }

    val copiesLink get() = copy != null

    /** Puts the link that [phoneCode] draws on the clipboard for a minute. Says what the user has to know of it, and never the link. */
    suspend fun copyLink(): List<String> {
        val (link, notes) = link("link")
        if (link == null || copy == null) return notes
        return if (copy.copy(link.text())) listOf(COPIED) + notes else listOf("The link was not copied. The clipboard did not take it.")
    }

    /** What another device of the user can connect to, or null, and what is not in it. [name]: what it is called there. */
    private suspend fun link(name: String): Pair<PhoneLink?, List<String>> {
        val hub = hub.access()
        val computer = app.access()
        val notes = listOfNotNull(
            "AI Hub is not in the $name: its address works only on this computer.".takeIf { hub != null && !PhoneLink.fits(hub) },
            "The computer is not in the $name: it is connected by an address that works only here. Connect it with the pairing link of Paseo, to add it.".takeIf { computer != null && !PhoneLink.fits(computer) },
        )
        return try {
            PhoneLink.of(hub?.takeIf(PhoneLink::fits), computer?.takeIf(PhoneLink::fits)) to notes
        } catch (error: PhoneLink.Refused) {
            null to notes.ifEmpty { listOf("No $name can be made. ${error.message}") }
        }
    }

    private val offeredState = MutableStateFlow<Offered?>(null)

    /** Only in memory: it is gone when the app ends. */
    val offered: StateFlow<Offered?> = offeredState.asStateFlow()

    /** Shows what the link would connect. Nothing changes before [accept]. */
    fun offer(text: String) {
        offeredState.value = try {
            Offered.Usable(PhoneLink.read(text.trim()))
        } catch (refused: PhoneLink.Refused) {
            Offered.Refused(refused.message)
        }
    }

    /** Not one that came after [which]. */
    fun withdraw(which: Offered?) {
        offeredState.compareAndSet(which, null)
    }

    suspend fun replaced(link: PhoneLink) = Replaced(hub.address(), link.computer?.let { app.pairedWith(it.link) })

    /** Null when all is saved, otherwise what is not. */
    suspend fun accept(link: PhoneLink): String? {
        link.hub?.let { fresh -> hub.save(fresh)?.let { return "AI Hub was not connected. $it" } }
        state.reload()
        val done = link.computer?.let { app.configure(it.link, it.password) } ?: Configured.DONE
        return if (done == Configured.DONE) null else "The computer was not connected. It could not be saved."
    }

    suspend fun openNewest() = build.newest != null && openLink(build.newest)

    fun reviewed() {
        reviewed.value = null
    }

    companion object {
        private val COPIED = "Copied. Paste it within ${SecretCopy.KEPT.inWholeSeconds} seconds: then it is taken off the clipboard."

        val COMPOSE = InterfaceChoice.Choice("compose", "Compose")
        private const val LOOK = "host:look"
    }
}
