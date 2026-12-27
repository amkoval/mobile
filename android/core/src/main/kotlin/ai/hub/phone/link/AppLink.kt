package ai.hub.phone.link

/**
 * All that an interface gets of the app: texts, each one message of session-core/contract/app/v1.schema.json. Nothing
 * else of this module may be used by interface code; ArchitectureTest checks it.
 */
interface AppLink {
    /** Hands over one `AppCommand`. May be called on any thread; messages keep their order. */
    fun say(text: String)

    /**
     * From now on [ear] gets each `AppEvent`, in order and on a background thread; the first message to [say] is then
     * `attach`. One window listens at a time. Close the result with the window.
     */
    fun listen(ear: (String) -> Unit): AutoCloseable
}
