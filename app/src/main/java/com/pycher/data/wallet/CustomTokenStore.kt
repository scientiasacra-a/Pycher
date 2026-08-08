package com.pycher.data.wallet

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A user-added ERC-20, scoped to the [chain] it lives on. Nothing secret — just the address + the metadata we
 *  read once (symbol/decimals) so the token can be picked in the Multisender without re-reading the chain. */
@Serializable
data class CustomToken(val chain: String, val symbol: String, val name: String, val contract: String, val decimals: Int)

private val Context.customTokenDataStore: DataStore<Preferences> by preferencesDataStore(name = "pycher_custom_tokens")

/** Persists tokens the user adds by contract address (a JSON list in a plain DataStore). */
class CustomTokenStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val key = stringPreferencesKey("tokens")

    /** The custom tokens on [chain], as [Erc20Token]s ready for the asset picker. */
    fun tokens(chain: Chain): Flow<List<Erc20Token>> = context.customTokenDataStore.data.map { prefs ->
        decode(prefs[key]).filter { it.chain == chain.name }
            .map { Erc20Token(it.symbol, it.name, it.contract, it.decimals, "", CUSTOM_TOKEN_COLOR) }
    }

    /** Add [token] on [chain]; no-op if that contract is already curated or already stored for the chain
     *  (case-insensitive) — so a curated address can't be persisted as an invisible, un-removable duplicate. */
    suspend fun add(chain: Chain, token: Erc20Token) = mutate { list ->
        val known = erc20TokensFor(chain).any { it.contract.equals(token.contract, ignoreCase = true) } ||
            list.any { it.chain == chain.name && it.contract.equals(token.contract, ignoreCase = true) }
        if (known) list
        else list + CustomToken(chain.name, token.symbol, token.name, token.contract, token.decimals)
    }

    suspend fun remove(chain: Chain, contract: String) = mutate { list ->
        list.filterNot { it.chain == chain.name && it.contract.equals(contract, ignoreCase = true) }
    }

    // NonCancellable so a back-gesture right after "Add" can't cancel the commit mid-flight (see WalletGroupStore).
    private suspend fun mutate(transform: (List<CustomToken>) -> List<CustomToken>) = withContext(NonCancellable) {
        context.customTokenDataStore.edit { prefs -> prefs[key] = json.encodeToString(transform(decode(prefs[key]))) }
    }

    private fun decode(raw: String?): List<CustomToken> =
        raw?.let { r -> runCatching { json.decodeFromString<List<CustomToken>>(r) }.getOrNull() } ?: emptyList()
}
