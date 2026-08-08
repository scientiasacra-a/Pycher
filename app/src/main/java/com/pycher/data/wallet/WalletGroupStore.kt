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

/** A named group (category) of wallets — [members] holds wallet ADDRESSES exactly as [WalletInfo.address]
 *  stores them. Just labels: nothing here is secret, and a member address whose wallet was deleted is simply
 *  ignored wherever groups are read against the live wallet list. */
@Serializable
data class WalletGroup(val name: String, val members: Set<String> = emptySet())

private val Context.walletGroupDataStore: DataStore<Preferences> by preferencesDataStore(name = "pycher_wallet_groups")

/** Persists the user's wallet groups (a JSON list in a plain DataStore). Groups exist to make picking wallets
 *  fast on the Mint form — one tap selects a whole group — and are managed on the Categories screen. */
class WalletGroupStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val key = stringPreferencesKey("groups")

    val groups: Flow<List<WalletGroup>> = context.walletGroupDataStore.data.map { decode(it[key]) }

    /** Create a group named [name] (trimmed). No-op when blank or a group with that name already exists
     *  (case-insensitive), so a double-tap can't create dupes. */
    suspend fun add(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        mutate { list -> if (list.any { it.name.equals(trimmed, ignoreCase = true) }) list else list + WalletGroup(trimmed) }
    }

    suspend fun remove(name: String) {
        mutate { list -> list.filterNot { it.name == name } }
    }

    /** Add [addresses] to the group named [name] (idempotent — only ADDS, never removes). Used when new wallets
     *  are created into a chosen category. No-op for an empty set or a name no group has. */
    suspend fun addMembers(name: String, addresses: Collection<String>) {
        if (addresses.isEmpty()) return
        mutate { list -> list.map { if (it.name != name) it else it.copy(members = it.members + addresses) } }
    }

    /** Add [address] to (or drop it from) the group named [name]. */
    suspend fun toggleMember(name: String, address: String) {
        mutate { list ->
            list.map {
                if (it.name != name) it
                else it.copy(members = if (address in it.members) it.members - address else it.members + address)
            }
        }
    }

    // NonCancellable: callers launch writes from screen scopes, and a back-gesture right after a tap would
    // otherwise cancel the DataStore commit mid-flight — silently losing the toggle the user just made.
    private suspend fun mutate(transform: (List<WalletGroup>) -> List<WalletGroup>) = withContext(NonCancellable) {
        context.walletGroupDataStore.edit { prefs -> prefs[key] = json.encodeToString(transform(decode(prefs[key]))) }
    }

    // Labels only — an undecodable blob just starts the list fresh (no quarantine ceremony like the task store).
    private fun decode(raw: String?): List<WalletGroup> =
        raw?.let { r -> runCatching { json.decodeFromString<List<WalletGroup>>(r) }.getOrNull() } ?: emptyList()
}
