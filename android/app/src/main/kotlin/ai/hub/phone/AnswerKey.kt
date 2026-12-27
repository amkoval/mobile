package ai.hub.phone

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** The phone's own key for answers. */
interface AnswerSigner {
    /** The public key (DER, base64), made on first use. */
    fun publicKey(): String
    fun sign(payload: String): String
}

/**
 * A key made in the phone's security hardware, which never gives it out. It needs no unlocking to sign, because a
 * spoken answer comes while the phone is locked; what each way of answering may do is checked by the app and the hub.
 */
object KeystoreSigner : AnswerSigner {
    private const val ALIAS = "ai-hub-answers"
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    @Synchronized
    override fun publicKey(): String {
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
                generateKeyPair()
            }
        }
        return Base64.encodeToString(store.getCertificate(ALIAS).publicKey.encoded, Base64.NO_WRAP)
    }

    override fun sign(payload: String): String = Signature.getInstance("SHA256withECDSA").run {
        initSign(store.getKey(ALIAS, null) as PrivateKey)
        update(payload.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(sign(), Base64.NO_WRAP)
    }
}

/** The key that allows commands on the home computer. */
interface CommandSigner {
    /** The public key (DER, base64), made on first use. */
    fun publicKey(): String

    /** Asks for the fingerprint or PIN and signs [payload]. [then] comes on the main thread, with the signature or why there is none. */
    fun sign(activity: Activity, title: String, payload: String, then: (Result<String>) -> Unit)
}

/**
 * A second key in the security hardware, which signs once for each fingerprint or PIN. The hardware checks this itself,
 * so neither a tap by another app nor a spoken answer can allow a command.
 */
object KeystoreCommandSigner : CommandSigner {
    private const val ALIAS = "ai-hub-commands"
    private const val WAYS = Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    @Synchronized
    override fun publicKey(): String {
        if (Build.VERSION.SDK_INT < 30) throw IllegalStateException("Allowing commands needs Android 11 or newer.")
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setUserAuthenticationRequired(true)
                        // 0 seconds: every signature needs its own fingerprint or PIN.
                        .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                        .build(),
                )
                generateKeyPair()
            }
        }
        return Base64.encodeToString(store.getCertificate(ALIAS).publicKey.encoded, Base64.NO_WRAP)
    }

    override fun sign(activity: Activity, title: String, payload: String, then: (Result<String>) -> Unit) {
        fun fail(why: String) = then(Result.failure(IllegalStateException(why)))
        if (Build.VERSION.SDK_INT < 30) return fail("Allowing commands needs Android 11 or newer.")
        if (activity.getSystemService(KeyguardManager::class.java).isDeviceLocked) return fail("Unlock the phone first.")
        val signature = try {
            val key = store.getKey(ALIAS, null) as PrivateKey? ?: return fail("This phone has no key for commands. Make it at the end of this screen.")
            Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            // Android drops such a key for good when the screen lock is taken off.
            store.deleteEntry(ALIAS)
            Settings(activity).run { commandNumber = null; commandsApproved = false }
            return fail("The screen lock was changed, so the key for commands is gone. Make a new one at the end of this screen.")
        } catch (e: Exception) {
            return fail("The key for commands does not work: ${e.message ?: e.javaClass.simpleName}")
        }
        BiometricPrompt.Builder(activity).setTitle("Allow this command once?").setSubtitle(title).setAllowedAuthenticators(WAYS).build()
            .authenticate(
                BiometricPrompt.CryptoObject(signature), CancellationSignal(), activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = then(
                        runCatching {
                            result.cryptoObject.signature!!.run {
                                update(payload.toByteArray(Charsets.UTF_8))
                                Base64.encodeToString(sign(), Base64.NO_WRAP)
                            }
                        },
                    )

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = fail(errString?.toString() ?: "No fingerprint or PIN.")
                },
            )
    }
}
