package com.pycher.data.wallet

import android.content.Context
import android.util.Base64
import com.pycher.data.crypto.KeystoreCipher
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.walletDataStore: DataStore<Preferences> by preferencesDataStore(name = "pycher_wallet")

@Serializable
private data class StoredWallet(
    val address: String,
    val blob: String,
    val name: String = "",
    val backedUp: Boolean = false,
    val type: SecretType = SecretType.MNEMONIC, // legacy entries (no field) default to mnemonic
)

/** What a wallet's stored secret IS: a BIP-39 mnemonic (derive the key via BIP-44) or a raw private key
 *  (imported — used directly, with no seed phrase). */
@Serializable
enum class SecretType { MNEMONIC, PRIVATE_KEY }

/** A wallet's public projection: address + user-facing name (blank until set), whether its seed/key has
 *  ever been exported (best-effort "backed up" signal), and whether it has a seed phrase at all
 *  ([hasSeed] is false for private-key imports, which can't export a seed). */
data class WalletInfo(val address: String, val name: String, val backedUp: Boolean, val hasSeed: Boolean)

/** Thrown when the persisted wallet list exists but can't be parsed — must NOT be read as "empty". */
class WalletStoreCorruptException : IllegalStateException("Wallet data is unreadable")

/**
 * Persists ONE OR MORE wallets: each entry holds the public address + the AES-GCM-encrypted seed
 * ([KeystoreCipher]) base64-encoded; the [Keys.ACTIVE] pointer names the selected one. Generating a new
 * wallet ADDS to the list (never overwrites). Plaintext mnemonic bytes are zeroed after encryption;
 * the decrypted bytes from [loadSecret] must be zeroed by the caller.
 *
 * Migrates the legacy single-wallet layout ([OLD_BLOB]/[OLD_ADDRESS]) into the list on read, so an
 * existing wallet survives the upgrade — its seed stays decryptable (same Keystore key).
 */
class WalletSecretStore(context: Context, private val crypto: KeystoreCipher) {

    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    /** Encrypt + ADD [secret] (a mnemonic or raw private key per [type], zeroed afterwards) for [address]
     *  with [name], and make it active. */
    suspend fun save(secret: ByteArray, address: String, name: String, type: SecretType = SecretType.MNEMONIC, backedUp: Boolean = false) {
        val blob = Base64.encodeToString(crypto.encrypt(secret), Base64.NO_WRAP)
        secret.fill(0)
        appContext.walletDataStore.edit { prefs ->
            // read() throws (aborting this edit, committing nothing) if WALLETS is present but corrupt —
            // so a new wallet can never overwrite an unreadable list and orphan its funds.
            val list = read(prefs).toMutableList()
            list.removeAll { it.address.equals(address, ignoreCase = true) } // re-add if it already existed
            list += StoredWallet(address, blob, name, backedUp, type)
            prefs[Keys.WALLETS] = json.encodeToString(list)
            prefs[Keys.ACTIVE] = address
            prefs.remove(OLD_BLOB) // legacy single-wallet entry is now consolidated into WALLETS
            prefs.remove(OLD_ADDRESS)
        }
    }

    suspend fun wallets(): List<WalletInfo> =
        read(appContext.walletDataStore.data.first()).map { WalletInfo(it.address, it.name, it.backedUp, it.type == SecretType.MNEMONIC) }

    suspend fun hasWallet(): Boolean = wallets().isNotEmpty()

    /** Rename [address]'s wallet (no-op if not found). */
    suspend fun rename(address: String, name: String) {
        appContext.walletDataStore.edit { prefs ->
            val list = read(prefs).toMutableList()
            val i = list.indexOfFirst { it.address.equals(address, ignoreCase = true) }
            if (i >= 0) {
                list[i] = list[i].copy(name = name)
                prefs[Keys.WALLETS] = json.encodeToString(list)
            }
        }
    }

    /** Mark [address] as backed up (its seed/key was exported at least once). No-op if already set. */
    suspend fun markBackedUp(address: String) {
        appContext.walletDataStore.edit { prefs ->
            val list = read(prefs).toMutableList()
            val i = list.indexOfFirst { it.address.equals(address, ignoreCase = true) }
            if (i >= 0 && !list[i].backedUp) {
                list[i] = list[i].copy(backedUp = true)
                prefs[Keys.WALLETS] = json.encodeToString(list)
            }
        }
    }

    /** Remove [address]'s wallet (its encrypted seed). If it was the active wallet, the active pointer
     *  moves to the first remaining wallet, or is cleared when none remain. Returns the new active address
     *  (null if no wallets are left). The shared Keystore key is kept — other wallets may still need it;
     *  only [wipe] deletes it. */
    suspend fun delete(address: String): String? {
        var newActive: String? = null
        appContext.walletDataStore.edit { prefs ->
            // read() throws on a corrupt list (aborting this edit) rather than silently dropping wallets.
            val list = read(prefs).toMutableList()
            list.removeAll { it.address.equals(address, ignoreCase = true) }
            prefs[Keys.WALLETS] = json.encodeToString(list)
            prefs.remove(OLD_BLOB) // legacy single-wallet entry is now consolidated into WALLETS
            prefs.remove(OLD_ADDRESS)
            val current = prefs[Keys.ACTIVE]
            newActive = if (list.any { it.address.equals(current, ignoreCase = true) }) current else list.firstOrNull()?.address
            newActive?.let { prefs[Keys.ACTIVE] = it } ?: prefs.remove(Keys.ACTIVE)
        }
        return newActive
    }

    suspend fun activeAddress(): String? {
        val prefs = appContext.walletDataStore.data.first()
        prefs[Keys.ACTIVE]?.let { return it }
        prefs[OLD_ADDRESS]?.let { return it } // migration
        return read(prefs).firstOrNull()?.address
    }

    suspend fun setActive(address: String) {
        appContext.walletDataStore.edit { it[Keys.ACTIVE] = address }
    }

    /** The persisted active chain name (non-secret wallet state), or null if never set. */
    suspend fun activeChainName(): String? = appContext.walletDataStore.data.first()[Keys.CHAIN]

    suspend fun setActiveChain(name: String) {
        appContext.walletDataStore.edit { it[Keys.CHAIN] = name }
    }

    /** The user's OpenSea API key (encrypted at rest), or null if unset. A legacy plaintext value (pre-encryption
     *  install) fails to decrypt -> null -> the user re-enters it once. */
    // NOTE: the Keystore decrypt/encrypt below is a native crypto op (getEntry can hit the TEE/StrongBox) — run it on
    // Dispatchers.IO, NOT the caller's dispatcher. These are read from the ViewModel on viewModelScope (Main) when the
    // More/Mint screens open, so decrypting on the caller thread janks that navigation. withContext keeps it off Main.
    suspend fun openSeaApiKey(): String? = withContext(Dispatchers.IO) {
        appContext.walletDataStore.data.first()[Keys.OPENSEA_KEY]?.let { crypto.decryptString(it) }
    }

    suspend fun setOpenSeaApiKey(key: String) = withContext(Dispatchers.IO) {
        appContext.walletDataStore.edit { it[Keys.OPENSEA_KEY] = crypto.encryptString(key) }
        Unit
    }

    /** The user's Alchemy API key (encrypted at rest), or null if unset. Legacy plaintext -> null -> re-enter. */
    suspend fun alchemyApiKey(): String? = withContext(Dispatchers.IO) {
        appContext.walletDataStore.data.first()[Keys.ALCHEMY_KEY]?.let { crypto.decryptString(it) }
    }

    suspend fun setAlchemyApiKey(key: String) = withContext(Dispatchers.IO) {
        appContext.walletDataStore.edit { it[Keys.ALCHEMY_KEY] = crypto.encryptString(key) }
        Unit
    }

    /** Decrypt [address]'s secret (mnemonic or private key) along with its [SecretType]; the caller MUST
     *  zero the returned bytes. Null if not found. */
    suspend fun loadSecret(address: String): Pair<ByteArray, SecretType>? {
        val w = read(appContext.walletDataStore.data.first())
            .firstOrNull { it.address.equals(address, ignoreCase = true) } ?: return null
        return crypto.decrypt(Base64.decode(w.blob, Base64.NO_WRAP)) to w.type
    }

    /** Forget ALL wallets: clear the store and delete the Keystore key. */
    suspend fun wipe() {
        appContext.walletDataStore.edit { it.clear() }
        crypto.deleteKey()
    }

    /**
     * Current wallets, falling back to the migrated legacy single-wallet entry. CRITICAL: a present
     * but UNPARSEABLE [Keys.WALLETS] value must NOT be treated as "no wallets" — that would let a
     * subsequent [save] overwrite (orphan) real funds. We throw instead, so callers surface an error
     * and [save] aborts its transaction rather than clobbering an unreadable list.
     */
    private fun read(prefs: Preferences): List<StoredWallet> {
        prefs[Keys.WALLETS]?.let { stored ->
            return runCatching { json.decodeFromString<List<StoredWallet>>(stored) }
                .getOrElse { throw WalletStoreCorruptException() }
        }
        val oldBlob = prefs[OLD_BLOB]
        val oldAddr = prefs[OLD_ADDRESS]
        return if (oldBlob != null && oldAddr != null) listOf(StoredWallet(oldAddr, oldBlob)) else emptyList()
    }

    private object Keys {
        val WALLETS = stringPreferencesKey("wallets_json")
        val ACTIVE = stringPreferencesKey("active_wallet")
        val CHAIN = stringPreferencesKey("active_chain")
        val OPENSEA_KEY = stringPreferencesKey("opensea_api_key")
        val ALCHEMY_KEY = stringPreferencesKey("alchemy_api_key")
    }

    private companion object {
        val OLD_BLOB = stringPreferencesKey("wallet_seed_blob")
        val OLD_ADDRESS = stringPreferencesKey("wallet_address")
    }
}
