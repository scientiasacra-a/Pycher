package com.pycher.data.wallet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** USD spot price + 24h change for one token. */
@Serializable
data class TokenPrice(
    val usd: Double? = null,
    @SerialName("usd_24h_change") val change24h: Double? = null,
)

/**
 * Fetches live USD prices from CoinGecko's free public API. Privacy-safe: the request carries only
 * CoinGecko coin IDs (e.g. "ethereum", "usd-coin") — never the wallet address, seed or private key — so
 * it stays consistent with the wallet's non-custodial, key-never-leaves-the-device posture. Uses its own
 * OkHttp client (NOT the authenticated backend stack). Failures degrade to an empty map; prices are
 * always optional in the UI.
 */
class PriceService {
    private val http = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .dns(com.pycher.data.network.AppDns)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    // Short-TTL cache of the last SUCCESSFUL fetch, keyed by the id set. CoinGecko's free API rate-limits hard, and
    // portfolio() re-prices on init / wallet switch / chain switch / pull-to-refresh / after every send — without this
    // a few toggles hit HTTP 429 and blank every USD value. Balances are exact + unaffected; only pricing is briefly
    // reused (≤ CACHE_TTL_MS), which is fine for a wallet.
    @Volatile private var cache: Cached? = null
    private class Cached(val key: String, val atMs: Long, val prices: Map<String, TokenPrice>)

    /** USD price + 24h change keyed by CoinGecko id. Serves a ≤ [CACHE_TTL_MS]-old cached result for the same id set;
     *  otherwise fetches. Empty on any failure (never throws). */
    suspend fun prices(ids: List<String>): Map<String, TokenPrice> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyMap()
        val key = ids.distinct().sorted().joinToString(",")
        cache?.takeIf { it.key == key && System.currentTimeMillis() - it.atMs < CACHE_TTL_MS }?.let { return@withContext it.prices }
        runCatching {
            val url = "https://api.coingecko.com/api/v3/simple/price?ids=$key&vs_currencies=usd&include_24hr_change=true"
            val request = Request.Builder().url(url).header("Accept", "application/json").build()
            http.newCall(request).execute().use { resp ->
                val body = resp.body?.string()
                if (resp.isSuccessful && body != null) json.decodeFromString<Map<String, TokenPrice>>(body)
                    .also { cache = Cached(key, System.currentTimeMillis(), it) } // cache only a successful fetch
                else emptyMap()
            }
        }.getOrElse { emptyMap() }
    }

    private companion object { const val CACHE_TTL_MS = 45_000L }
}
