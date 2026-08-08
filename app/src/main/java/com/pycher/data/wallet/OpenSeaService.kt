package com.pycher.data.wallet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

@Serializable
private data class OsContract(val address: String, val chain: String)

@Serializable
private data class OsCollection(val name: String? = null, val contracts: List<OsContract> = emptyList(), val image_url: String? = null, val fees: List<OsFee> = emptyList())

/** A marketplace/creator fee OpenSea REQUIRES in a listing's consideration: [fee] percent to [recipient]. */
@Serializable
private data class OsFee(val fee: Double = 0.0, val recipient: String = "", val required: Boolean = false)

@Serializable
private data class OsContractRef(val collection: String? = null)

/** A collection fee resolved for a listing: basis points to a recipient (0.5% → 50 bps). */
data class ListingFee(val recipient: String, val bps: Long)

/** A mint target resolved from an OpenSea collection link: the on-chain [contract] on its (already
 *  validated, supported) [chain] + the collection [name]. */
data class MintTarget(val name: String, val contract: String, val chain: Chain)

/** Pull the collection slug out of an OpenSea link, or accept a bare slug. e.g.
 *  `https://opensea.io/collection/tester-943357313/overview` -> `tester-943357313`. */
fun openSeaSlug(linkOrSlug: String): String? {
    val s = linkOrSlug.trim()
    Regex("""collection/([^/?#\s]+)""").find(s)?.let { return it.groupValues[1] }
    return s.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains(' ') }
}

/**
 * Resolves an OpenSea collection slug to its on-chain contract via the OpenSea API v2. Privacy-safe for
 * the wallet posture: the request carries only the public collection slug and the user's OpenSea API key
 * — never the wallet address, seed or private key. Uses its own OkHttp client (NOT the backend stack).
 * The API key is required (the slug→contract endpoint is authenticated).
 */
class OpenSeaService {
    private val http = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .dns(com.pycher.data.network.AppDns)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    /** Resolve [slug] to its first contract + chain. [apiKey] is sent as X-API-KEY. */
    suspend fun resolve(slug: String, apiKey: String): Result<MintTarget> = withContext(Dispatchers.IO) {
        runCatching {
            require(apiKey.isNotBlank()) { "Add your OpenSea API key in Settings first." }
            val request = Request.Builder()
                .url("https://api.opensea.io/api/v2/collections/$slug")
                .header("accept", "application/json")
                .header("x-api-key", apiKey)
                .build()
            http.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    401, 403 -> error("OpenSea rejected the API key (${resp.code}). Check it in Settings.")
                    404 -> error("Collection not found on OpenSea for that link.")
                }
                if (!resp.isSuccessful) error("OpenSea API error ${resp.code}.")
                val col = json.decodeFromString<OsCollection>(body)
                val c = col.contracts.firstOrNull() ?: error("This collection has no contract listed on OpenSea.")
                val chain = chainFromOpenSea(c.chain)
                    ?: error("Minting on ${c.chain} isn't supported yet (Ethereum, Base, and Robinhood only).")
                MintTarget(name = col.name ?: slug, contract = c.address, chain = chain)
            }
        }
    }

    /** The collection's PROFILE IMAGE (its OpenSea icon) — the gallery's cover for a not-yet-revealed drop.
     *  Same authenticated endpoint as [resolve]; null when the collection has none. */
    suspend fun collectionImage(slug: String, apiKey: String): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            json.decodeFromString<OsCollection>(getCollection(slug, apiKey)).image_url?.takeIf { it.isNotBlank() }
        }
    }

    /** The collection slug for a contract on [chain] — needed to look up the required listing fees. */
    suspend fun contractSlug(chain: String, contract: String, apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.opensea.io/api/v2/chain/$chain/contract/$contract")
                .header("accept", "application/json").header("x-api-key", apiKey).build()
            http.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "OpenSea API error ${resp.code}." }
                json.decodeFromString<OsContractRef>(resp.body?.string().orEmpty()).collection ?: error("No collection for this contract.")
            }
        }
    }

    /** The REQUIRED listing fees for a collection (OpenSea marketplace fee + enforced creator fees), as basis
     *  points to each recipient — every one MUST be a consideration item or OpenSea rejects the order. */
    suspend fun listingFees(slug: String, apiKey: String): Result<List<ListingFee>> = withContext(Dispatchers.IO) {
        runCatching {
            json.decodeFromString<OsCollection>(getCollection(slug, apiKey)).fees
                .filter { it.required && it.recipient.isNotBlank() && it.fee > 0.0 }
                .map { ListingFee(it.recipient, Math.round(it.fee * 100.0)) } // percent → bps
        }
    }

    private fun getCollection(slug: String, apiKey: String): String {
        val req = Request.Builder()
            .url("https://api.opensea.io/api/v2/collections/$slug")
            .header("accept", "application/json").header("x-api-key", apiKey).build()
        return http.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "OpenSea API error ${resp.code}." }
            resp.body?.string().orEmpty()
        }
    }

    /** POST a signed Seaport listing to OpenSea. [chain] is the OpenSea chain identifier ("ethereum"/"base");
     *  [parameters] is the Seaport OrderComponents JSON; [signature] the 65-byte 0x-hex EIP-712 signature. Throws
     *  with OpenSea's error body on rejection (a mis-encoded order is refused here, never accepted). */
    suspend fun postListing(chain: String, parameters: JsonObject, signature: String, apiKey: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = Json.encodeToString(JsonObject.serializer(), kotlinx.serialization.json.buildJsonObject {
                put("parameters", parameters)
                put("signature", kotlinx.serialization.json.JsonPrimitive(signature))
                put("protocol_address", kotlinx.serialization.json.JsonPrimitive("0x0000000000000068F116a894984e2DB1123eB395"))
            })
            val req = Request.Builder()
                .url("https://api.opensea.io/api/v2/orders/$chain/seaport/listings")
                .header("accept", "application/json").header("x-api-key", apiKey)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                check(resp.isSuccessful) { "OpenSea rejected the listing (${resp.code}): ${body.take(300)}" }
            }
        }
    }
}
