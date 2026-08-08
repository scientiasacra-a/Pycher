package com.pycher.data.crypto

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A hardware-backed Android Keystore AES-256-GCM cipher (StrongBox / TEE when available), keyed by [alias] — the
 * app's at-rest encryption for every on-device secret: the wallet seed (default alias), the auth bearer token,
 * and the OpenSea/Alchemy API keys (separate aliases). The key is non-exportable + device-bound; this is the
 * at-rest encryption, NOT a backup — the only recoverable wallet backup is the seed phrase the user writes down.
 *
 * No `setUserAuthenticationRequired`: the key can never become orphaned (which would make the ciphertext
 * permanently undecryptable). The biometric gate is therefore APP-LEVEL ([com.pycher.ui.components], not bound
 * to this key) — see that gate for the rationale.
 *
 * Jetpack Security (`EncryptedSharedPreferences`) is intentionally NOT used — it was deprecated in 2025 and has
 * open crash bugs.
 */
class KeystoreCipher(context: Context, private val alias: String = DEFAULT_ALIAS) {

    private val appContext = context.applicationContext
    private val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** `iv(12) || ciphertext(+16B GCM tag)`. The provider generates a fresh IV per call — never reused. */
    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    fun decrypt(blob: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, blob, 0, IV_BYTES))
        return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    /** Encrypt a String to a Base64 blob suitable for DataStore (for non-seed secrets: the auth token, API keys). */
    fun encryptString(plain: String): String =
        android.util.Base64.encodeToString(encrypt(plain.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)

    /** Inverse of [encryptString]. Returns null on any failure — a legacy PLAINTEXT value (pre-encryption install)
     *  or a corrupt blob fails the GCM tag / Base64 decode, so the caller treats it as absent (re-login / re-enter). */
    fun decryptString(blob: String): String? =
        runCatching { String(decrypt(android.util.Base64.decode(blob, android.util.Base64.NO_WRAP)), Charsets.UTF_8) }.getOrNull()

    fun deleteKey() {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    // @Synchronized so a get-or-generate is atomic: two concurrent encrypts on a fresh install (e.g. a wallet save +
    // an API-key save) can't BOTH miss the alias and each generateKey — the second generate would overwrite the
    // first's key, orphaning the seed/blob it just encrypted. Serialized, the second call sees the existing key.
    @Synchronized
    private fun key(): SecretKey {
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return try {
            generate(strongBox = hasStrongBox())
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false)
        }
    }

    private fun generate(strongBox: Boolean): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            val spec = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
            if (strongBox) spec.setIsStrongBoxBacked(true)
            init(spec.build())
        }.generateKey()

    private fun hasStrongBox(): Boolean =
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_ALIAS = "pycher_wallet_key_v1" // stable — changing it would orphan the encrypted seed
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}
