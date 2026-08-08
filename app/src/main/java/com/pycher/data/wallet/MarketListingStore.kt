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
import java.math.BigInteger

/** A consideration line, persisted so the exact order can be reconstructed for an on-chain cancel. */
@Serializable
data class StoredConsideration(val itemType: Int, val token: String, val identifier: String, val amount: String, val recipient: String)

/** A listing the app created — every field of the signed Seaport order (so [Seaport.cancelCalldata] can rebuild it
 *  byte-for-byte) plus the human [priceWei]/[endTime] for the gallery's "Listed" state. Keyed CHAIN:contract:tokenId. */
@Serializable
data class StoredListing(
    val chainName: String,
    val nftContract: String,
    val tokenId: String,
    val offerer: String,
    val consideration: List<StoredConsideration>,
    val startTime: Long,
    val endTime: Long,
    val salt: String,
    val counter: String,
    val chainId: Long,
    val priceWei: String,
    // orderType/zone default to FULL_OPEN + zero so listings stored before restricted-order support decode unchanged.
    val orderType: Int = Seaport.ORDER_TYPE_FULL_OPEN,
    val zone: String = Seaport.ZERO_ADDRESS,
) {
    val key: String get() = "$chainName:${nftContract.lowercase()}:$tokenId"

    /** Rebuild the exact [Seaport.Order] to cancel (SAME orderType/zone, or the cancel would target a different hash). */
    fun toOrder() = Seaport.Order(
        offerer = offerer, nftContract = nftContract, tokenId = BigInteger(tokenId),
        consideration = consideration.map { Seaport.Consideration(it.itemType, it.token, BigInteger(it.identifier), BigInteger(it.amount), it.recipient) },
        startTime = startTime, endTime = endTime, salt = BigInteger(salt), counter = BigInteger(counter), chainId = chainId,
        orderType = orderType, zone = zone,
    )
}

fun Seaport.Order.stored(chain: Chain, priceWei: BigInteger) = StoredListing(
    chainName = chain.name, nftContract = nftContract, tokenId = tokenId.toString(), offerer = offerer,
    consideration = consideration.map { StoredConsideration(it.itemType, it.token, it.identifier.toString(), it.amount.toString(), it.recipient) },
    startTime = startTime, endTime = endTime, salt = salt.toString(), counter = counter.toString(), chainId = chainId, priceWei = priceWei.toString(),
    orderType = orderType, zone = zone,
)

private val Context.marketDataStore: DataStore<Preferences> by preferencesDataStore(name = "pycher_market_listings")

/** Persists the listings the app created, so an NFT shows "Listed" and can be cancelled with the exact order. */
class MarketListingStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val key = stringPreferencesKey("listings")

    /** Active listings keyed CHAIN:contract:tokenId. */
    val listings: Flow<Map<String, StoredListing>> = context.marketDataStore.data.map { decode(it[key]) }

    suspend fun put(l: StoredListing) = mutate { it + (l.key to l) }
    suspend fun remove(listingKey: String) = mutate { it - listingKey }

    private suspend fun mutate(transform: (Map<String, StoredListing>) -> Map<String, StoredListing>) =
        withContext(NonCancellable) {
            context.marketDataStore.edit { prefs -> prefs[key] = json.encodeToString(transform(decode(prefs[key]))) }
        }

    private fun decode(raw: String?): Map<String, StoredListing> =
        raw?.let { r -> runCatching { json.decodeFromString<Map<String, StoredListing>>(r) }.getOrNull() } ?: emptyMap()
}
