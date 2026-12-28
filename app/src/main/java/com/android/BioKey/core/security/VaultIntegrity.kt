package com.android.BioKey.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Hardware-backed HMAC-SHA256 integrity tag for BioKey's persisted vault state ([SecurityVault]).
 *
 * Detects silent tampering or partial file corruption in `biokey_vault` SharedPreferences: every
 * vault save computes an HMAC over canonical security fields under an Android Keystore key that
 * never leaves the keystore. On load, a mismatched tag fails closed and logs a tamper record in
 * [ProtectionGaps].
 */
object VaultIntegrity {

    private const val KEY_ALIAS = "biokey_vault_integrity_hmac"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val SIGN_TRIES = 3
    private const val SIGN_RETRY_MS = 100L

    enum class Verification {
        VALID,
        TAMPERED,
        /** Keystore is unavailable on this environment (e.g. unit test sandbox without a hook): do not false-fail. */
        UNAVAILABLE
    }

    /** Computes HMAC-SHA256 over [payload]. Replaced in tests when Keystore isn't present. */
    @VisibleForTesting
    internal var hmac: (payload: ByteArray, createIfMissing: Boolean) -> ByteArray? = ::keystoreHmac


    @VisibleForTesting
    internal fun restoreHooksForTests() {
        hmac = ::keystoreHmac
    }

    /** Builds a deterministic UTF-8 payload covering every security-sensitive vault setting. */
    fun canonicalPayload(
        selected: Set<String>,
        profilesJson: String,
        globalEnabled: Boolean,
        timeoutMode: String,
        biometricOnly: Boolean,
        selfProtection: Boolean,
        autoSort: Boolean,
        keyguardCamera: Boolean,
        discreetCover: Boolean,
        schedulesHeld: Boolean = false
    ): ByteArray = buildString {
        append("v4|")
        append(selected.sorted().joinToString(","))
        append('|').append(profilesJson)
        append('|').append(globalEnabled)
        append('|').append(timeoutMode)
        append('|').append(biometricOnly)
        append('|').append(selfProtection)
        append('|').append(autoSort)
        append('|').append(keyguardCamera)
        append('|').append(discreetCover)
        // Only when held, so what earlier versions signed still verifies.
        if (schedulesHeld) append("|held")
    }.toByteArray(Charsets.UTF_8)

    /** Whether the phone has a Keystore at all (the JVM tests run on doesn't). */
    @VisibleForTesting
    internal var keystoreExists: () -> Boolean = { java.security.Security.getProvider(ANDROID_KEYSTORE) != null }

    /**
     * Signs [payload] and returns Base64 MAC, or null if the Keystore can't be reached. It can fail
     * for a moment (busy, restarting), so it is asked a few times. Never on the main thread.
     */
    fun sign(payload: ByteArray): String? {
        repeat(SIGN_TRIES) { attempt ->
            runCatching { hmac(payload, true) }.getOrNull()?.let { return Base64.getEncoder().encodeToString(it) }
            if (attempt < SIGN_TRIES - 1 && keystoreExists()) Thread.sleep(SIGN_RETRY_MS)
        }
        return null
    }

    /**
     * Verifies [storedMac] against [payload]. A missing MAC on a v4 vault when a Keystore key
     * already exists counts as tampered (someone stripped the tag).
     */
    fun verify(payload: ByteArray, storedMac: String?): Verification {
        val computed = runCatching { hmac(payload, false) }.getOrNull() ?: return Verification.UNAVAILABLE
        if (storedMac.isNullOrBlank()) return Verification.TAMPERED
        val expected = runCatching { Base64.getDecoder().decode(storedMac) }.getOrNull() ?: return Verification.TAMPERED
        return if (MessageDigest.isEqual(computed, expected)) Verification.VALID else Verification.TAMPERED
    }

    private fun keystoreHmac(payload: ByteArray, createIfMissing: Boolean): ByteArray? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val key = (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
            if (!createIfMissing) return null
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE)
            gen.init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
            gen.generateKey()
        }
        return Mac.getInstance("HmacSHA256").run {
            init(key)
            doFinal(payload)
        }
    }
}
