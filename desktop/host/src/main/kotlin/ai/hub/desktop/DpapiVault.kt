package ai.hub.desktop

import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.Vault
import java.io.File
import java.io.IOException

/** One secret in [file], encrypted by Windows for this user. */
class DpapiVault(private val file: File) : Vault {
    override fun read(): String? = if (file.exists()) String(UserProtection.unprotect(file.readBytes())) else null

    override fun write(secret: String?) {
        if (secret == null) {
            if (!file.delete() && file.exists()) throw IOException("The saved pairing could not be deleted.")
            return
        }
        file.parentFile.mkdirs()
        FileSaved.replace(file, UserProtection.protect(secret.toByteArray()))
    }
}
