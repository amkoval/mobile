package ai.hub.app.host

import ai.hub.app.ui.AppState
import ai.hub.phone.app.About
import ai.hub.phone.app.AppHost
import ai.hub.phone.app.AskProblem
import ai.hub.phone.app.HubReading
import ai.hub.phone.app.InterfaceChoice
import ai.hub.phone.app.InterfaceSetting
import ai.hub.phone.app.Permission
import ai.hub.phone.app.Platform
import ai.hub.phone.app.Services
import ai.hub.phone.app.Unanswered
import ai.hub.phone.sessions.ClientType
import ai.hub.phone.sessions.CoreHost
import ai.hub.phone.sessions.PermissionRequest
import ai.hub.phone.sessions.Saved
import ai.hub.phone.sessions.Vault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the window says of this build. [newest]: the address of the newest one; null when it is updated in another way. [licences] blocks. */
class Build(val version: String, val newest: String?, val licences: () -> String)

/**
 * AI Hub Preview without its window: the app core, the hub it reads, and what the core may ask of this app.
 *
 * It is not a device of the hub yet: it reads with the phone key, and never registers, makes a key or answers there. So
 * what waits at the hub is answered in the AI Hub app. [openLink] opens an address outside the app; false: it cannot.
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
    }

    val app = AppHost(core, computer, saved, services, InterfaceSetting(saved, listOf(InterfaceChoice.Choice("compose", "Compose"))), platform, scope, clientType)

    /** The screens get only this, and it gets only the link. */
    val state = AppState(app)

    suspend fun openNewest() = build.newest != null && openLink(build.newest)

    fun reviewed() {
        reviewed.value = null
    }
}
