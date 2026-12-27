package ai.hub.app.host

import ai.hub.phone.core.HubClient
import ai.hub.phone.core.Pairing
import ai.hub.phone.sessions.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The address and key of the hub, for reading only. Nothing is told to the hub when it is saved. */
class HubAccess(private val vault: Vault) {
    private var known = false
    private var pairing: Pairing? = null

    /** Blocks: the vault is read the first time. A pairing that cannot be read any more counts as none. */
    @Synchronized
    private fun pairing(): Pairing? {
        if (!known) {
            pairing = runCatching {
                vault.read()?.let { text -> Json.parseToJsonElement(text).jsonObject.let { Pairing(it.getValue("url").jsonPrimitive.content, it.getValue("key").jsonPrimitive.content) } }
            }.getOrNull()
            known = true
        }
        return pairing
    }

    fun client(): HubClient? = pairing()?.let(::HubClient)

    /** The address it reads from; null without one. */
    suspend fun address(): String? = withContext(Dispatchers.IO) { pairing()?.hubUrl }

    /** With its key, for the window of the host only. */
    suspend fun access(): Pairing? = withContext(Dispatchers.IO) { pairing() }

    suspend fun save(fresh: Pairing): String? = withContext(Dispatchers.IO) { keep(fresh) }

    /** [address]: that of the hub, or a whole pairing link, which has the key in it. Null when it is saved, otherwise what is wrong. */
    suspend fun save(address: String, key: String): String? = withContext(Dispatchers.IO) {
        val text = address.trim()
        val fresh = try {
            if (text.startsWith("aihub:")) Pairing.fromLink(text) else Pairing(Pairing.normalize(text), key.trim())
        } catch (error: IllegalArgumentException) {
            return@withContext error.message ?: "This is not a pairing link."
        } catch (_: java.net.URISyntaxException) {
            return@withContext "This is not a pairing link."
        }
        keep(fresh)
    }

    suspend fun forget(): String? = withContext(Dispatchers.IO) { keep(null) }

    @Synchronized
    private fun keep(fresh: Pairing?): String? {
        try {
            vault.write(fresh?.let { buildJsonObject { put("url", it.hubUrl); put("key", it.key) }.toString() })
        } catch (_: Exception) {
            return "It could not be saved."
        }
        pairing = fresh
        known = true
        return null
    }
}
