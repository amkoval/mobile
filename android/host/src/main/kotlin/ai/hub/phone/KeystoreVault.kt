package ai.hub.phone

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import ai.hub.phone.sessions.FileSaved
import ai.hub.phone.sessions.Vault
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One secret in [file], encrypted with a key that never leaves the Android Keystore. */
class KeystoreVault(private val file: File, private val alias: String = "ai-hub-paseo") : Vault {
    val filled get() = file.exists()

    override fun read(): String? {
        if (!filled) return null
        val bytes = file.readBytes()
        val key = checkNotNull(key()) { "The key is gone." }
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    }

    override fun write(secret: String?) {
        if (secret == null) {
            file.delete()
            store().deleteEntry(alias)
            return
        }
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, runCatching { key() }.getOrNull() ?: newKey())
        file.parentFile?.mkdirs()
        FileSaved.replace(file, cipher.iv + cipher.doFinal(secret.toByteArray()))
    }

    private fun store() = KeyStore.getInstance(STORE).apply { load(null) }
    private fun key() = store().getKey(alias, null) as SecretKey?

    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
        init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        generateKey()
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
