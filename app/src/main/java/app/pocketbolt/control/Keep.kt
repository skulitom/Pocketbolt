package app.pocketbolt.control

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import app.pocketbolt.BuildConfig
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * "Stop asking", kept over restarts and updates. A plain note of it in a file would be worth
 * nothing: agents run as the app's uid, and could write one. So it is a signature, with a key that
 * Android made and lets be used once each time the person shows their finger or types their PIN.
 * Whoever deletes the key or the signature only brings the questions back.
 */
object Keep {
    private const val ALIAS = "stop-asking"
    private const val PREF = "stopAsking"
    private const val STORE = "AndroidKeyStore"
    private val WORDS = "${BuildConfig.APPLICATION_ID}: agents with full access may use phone control without asking".toByteArray()

    private fun store() = KeyStore.getInstance(STORE).apply { load(null) }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Takes a moment: not for the main thread. */
    fun valid(ctx: Context): Boolean = try {
        val sealed = Base64.decode(prefs(ctx).getString(PREF, "")!!, Base64.NO_WRAP)
        val key = if (sealed.isEmpty()) null else store().getKey(ALIAS, null) as? PrivateKey
        if (key == null) false
        else {
            val i = KeyFactory.getInstance(key.algorithm, STORE).getKeySpec(key, KeyInfo::class.java)
            // Made here, so that nobody has another copy of it, and good for nothing without the person.
            fits(i.origin, i.isUserAuthenticationRequired, seconds(i)) &&
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(store().getCertificate(ALIAS).publicKey)
                    update(WORDS)
                    verify(sealed)
                }
        }
    } catch (_: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    private fun seconds(i: KeyInfo) = i.userAuthenticationValidityDurationSeconds

    internal fun fits(origin: Int, asks: Boolean, seconds: Int) = origin == KeyProperties.ORIGIN_GENERATED && asks && seconds <= 0

    fun forget(ctx: Context) {
        prefs(ctx).edit().remove(PREF).apply()
        try {
            store().deleteEntry(ALIAS)
        } catch (_: Exception) {
        }
    }

    /** Asks the person for their finger or PIN. [done]: null if it is kept now, or why not. */
    fun ask(a: Activity, done: (String?) -> Unit) {
        val how = Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
        val signature = try {
            store().deleteEntry(ALIAS)
            val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).run {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256).setUserAuthenticationRequired(true)
                        .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL).build(),
                )
                generateKeyPair()
            }
            Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private) }
        } catch (e: Exception) {
            return done("The phone needs a screen lock (a PIN, a pattern or a fingerprint) for this.")
        }
        BiometricPrompt.Builder(a).setTitle("Keep “Stop asking”")
            .setDescription("Agents in chats with full access may use phone control without asking, also after updates and restarts. Until you choose Ask again.")
            .setAllowedAuthenticators(how).setConfirmationRequired(true).build()
            .authenticate(
                BiometricPrompt.CryptoObject(signature), CancellationSignal(), a.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = done(
                        try {
                            signature.update(WORDS)
                            prefs(a).edit().putString(PREF, Base64.encodeToString(signature.sign(), Base64.NO_WRAP)).apply()
                            null
                        } catch (e: Exception) {
                            "The phone did not take it."
                        },
                    )

                    override fun onAuthenticationError(code: Int, why: CharSequence) = done(why.toString())
                },
            )
    }
}
