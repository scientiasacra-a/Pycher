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

/** One resolved NFT, cached per mint task so the gallery renders INSTANTLY on revisit instead of re-reading the
 *  receipt + tokenURI + metadata every time. Display data only — nothing secret, nothing fund-moving. */
@Serializable
data class CachedNft(
    val chainName: String,
    val contract: String,
    val tokenId: String,
    val collection: String = "",
    val title: String,
    val imageUrl: String? = null,
    val owner: String? = null,
    val mintedAt: Long = 0L,
)

private val Context.nftCacheDataStore: DataStore<Preferences> by preferencesDataStore(name = "pycher_nft_cache")

/** Persists resolved gallery entries keyed by the mint task's id (a JSON map in a plain DataStore). A mint with no
 *  entry hasn't been resolved yet (or failed last time) — the gallery retries it; empty results are never stored. */
class NftCacheStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val key = stringPreferencesKey("resolved")
    private val iconsKey = stringPreferencesKey("icons")

    val cache: Flow<Map<String, List<CachedNft>>> = context.nftCacheDataStore.data.map { decode(it[key]) }

    /** Collection icons (OpenSea profile images), keyed "CHAIN:contract" — covers for unrevealed drops. */
    val icons: Flow<Map<String, String>> = context.nftCacheDataStore.data.map { prefs ->
        prefs[iconsKey]?.let { r -> runCatching { json.decodeFromString<Map<String, String>>(r) }.getOrNull() } ?: emptyMap()
    }

    suspend fun putIcon(collectionKey: String, url: String) = withContext(NonCancellable) {
        context.nftCacheDataStore.edit { prefs ->
            val cur = prefs[iconsKey]?.let { r -> runCatching { json.decodeFromString<Map<String, String>>(r) }.getOrNull() } ?: emptyMap()
            prefs[iconsKey] = json.encodeToString(cur + (collectionKey to url))
        }
    }

    /** Store [nfts] as the resolved result for mint task [taskId] (overwrites). */
    suspend fun put(taskId: String, nfts: List<CachedNft>) = mutate { it + (taskId to nfts) }

    /** Drop entries whose task no longer exists (cleared history), so the cache can't grow unbounded. */
    suspend fun retainOnly(taskIds: Set<String>) = mutate { m -> m.filterKeys { it in taskIds } }

    // NonCancellable so leaving the tab right after a resolve can't cancel the commit mid-flight.
    private suspend fun mutate(transform: (Map<String, List<CachedNft>>) -> Map<String, List<CachedNft>>) =
        withContext(NonCancellable) {
            context.nftCacheDataStore.edit { prefs -> prefs[key] = json.encodeToString(transform(decode(prefs[key]))) }
        }

    private fun decode(raw: String?): Map<String, List<CachedNft>> =
        raw?.let { r -> runCatching { json.decodeFromString<Map<String, List<CachedNft>>>(r) }.getOrNull() } ?: emptyMap()
}
