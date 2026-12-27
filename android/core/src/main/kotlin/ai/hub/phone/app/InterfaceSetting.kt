package ai.hub.phone.app

import ai.hub.phone.sessions.Saved

/**
 * Which interface draws the window. The setting belongs to the host: the core and the modules work the same with each.
 * A new choice takes effect when the window opens again. [choices] are those of this build, the standard one first.
 */
class InterfaceSetting(private val saved: Saved, private val choices: List<InterfaceChoice.Choice>) {
    private var now = stored()

    /** The one to open a window with, asked each time one opens. */
    @Synchronized
    fun opening(): String = stored().also { now = it }

    @Synchronized
    fun state() = InterfaceChoice(choices, now, stored())

    /** False when this build does not have it. */
    @Synchronized
    fun choose(id: String): Boolean {
        if (choices.none { it.id == id }) return false
        saved.write(KEY, id)
        return true
    }

    private fun stored(): String = saved.all()[KEY]?.takeIf { id -> choices.any { it.id == id } } ?: choices.first().id

    companion object {
        /** Beside the texts of [AppHost], which does not give it to the core. */
        const val KEY = AppHost.OWN + "interface"
    }
}
