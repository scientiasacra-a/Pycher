package com.pycher.data.wallet

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import java.math.BigInteger

// ERC-721 read selectors — keccak256(sig)[:4], hand-encoded like every other eth_call in the app (no web3j
// FunctionEncoder/TypeReference, which R8 strips in release builds).
private const val TOKEN_URI_SELECTOR = "0xc87b56dd" // tokenURI(uint256)
private const val OWNER_OF_SELECTOR = "0x6352211e"  // ownerOf(uint256)

/** Sanity cap on a decoded tokenURI/metadata string — a real URI is a few hundred chars. */
private const val MAX_URI_CHARS = 4_096

/** One minted NFT for the gallery: where it lives, which token, and the display bits (best-effort — [title] falls
 *  back to "collection #id" when the metadata can't be read, [imageUrl] / [owner] may be null). */
data class MintedNft(
    val chain: Chain,
    val contract: String,
    val tokenId: BigInteger,
    /** The collection's display name (the mint task's name) — groups the gallery's top level. */
    val collection: String,
    val title: String,
    val imageUrl: String?,
    /** The CURRENT owner (ownerOf) — may differ from the minting wallet after an auto-forward/manual move. */
    val owner: String?,
    val mintedAt: Long,
)

/**
 * Resolves the NFTs a recorded mint produced — receipt → minted token IDs (Transfer logs, via [mintedTokenIds]) →
 * on-chain tokenURI/ownerOf → metadata JSON (name/image) over plain HTTP. READ-ONLY and best-effort by design:
 * any failure just degrades the card (no image / fallback title); nothing here can move funds.
 */
class NftGallery(private val tx: TxEngine, http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    // Metadata requests use the shared app DNS resolver too.
    private val metaHttp: OkHttpClient = http.newBuilder()
        .callTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
        .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
        .dns(com.pycher.data.network.AppDns)
        .build()

    // Log only the first few resolve failures per process — enough to diagnose via About → Copy diagnostics
    // without flooding the breadcrumb ring.
    private val logged = java.util.concurrent.atomic.AtomicInteger()

    /** Every NFT the successful mint [txHash] minted to [minter] on [contract] — empty on any read failure.
     *  [receiptWaitMs] > 0 POLLS for the receipt that long (a just-fired mint may not be indexed yet) instead of
     *  the single-shot read an old mint gets. */
    suspend fun forMint(chain: Chain, contract: String, minter: String, txHash: String, collection: String, mintedAt: Long, receiptWaitMs: Long = 0L): List<MintedNft> =
        withContext(Dispatchers.IO) {
            runCatching {
                val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
                val receipt = if (receiptWaitMs > 0) tx.awaitReceipt(clients, txHash, receiptWaitMs)
                else tx.readWithFallback(clients) { c ->
                    c.ethGetTransactionReceipt(txHash).send().checked().transactionReceipt.orElse(null)
                }
                receipt ?: return@runCatching emptyList()
                val tokenIds = mintedTokenIds(receipt.logs, contract, minter)
                coroutineScope {
                    tokenIds.map { id ->
                        async {
                            val uri = runCatching { readString(clients, contract, TOKEN_URI_SELECTOR + uintWord(id)) }.getOrNull()
                            val owner = runCatching { readAddress(clients, contract, OWNER_OF_SELECTOR + uintWord(id)) }.getOrNull()
                            if (uri == null && logged.incrementAndGet() <= 5) {
                                com.pycher.CrashLogger.breadcrumb("nft: no tokenURI for $contract #$id (unrevealed?)")
                            }
                            val meta = uri?.let { u ->
                                runCatching { fetchMetadata(u, id) }
                                    .onFailure { e ->
                                        if (logged.incrementAndGet() <= 5) {
                                            com.pycher.CrashLogger.breadcrumb("nft: metadata failed #$id ${e.javaClass.simpleName}: ${e.message?.take(120)}")
                                        }
                                    }.getOrNull()
                            }
                            MintedNft(
                                chain = chain, contract = contract, tokenId = id,
                                collection = collection,
                                title = meta?.first ?: "$collection #$id",
                                imageUrl = meta?.second,
                                owner = owner,
                                mintedAt = mintedAt,
                            )
                        }
                    }.map { it.await() }
                }
            }.getOrDefault(emptyList())
        }

    /** The CURRENT owner of one token (null on a revert/read failure) — for the cheap owner re-check the gallery
     *  runs on refresh so a forwarded/moved NFT's label stays truthful without re-fetching its metadata. */
    suspend fun ownerOf(chain: Chain, contract: String, tokenId: BigInteger): String? = withContext(Dispatchers.IO) {
        runCatching { readAddress(tx.broadcastClientsFor(chain.rpcUrl, chain), contract, OWNER_OF_SELECTOR + uintWord(tokenId)) }.getOrNull()
    }

    /** GET (or inline-decode) the token metadata at [uri] → (name, imageUrl). An ipfs:// URI is tried on EVERY
     *  gateway in [IPFS_GATEWAYS] until one answers (public gateways rate-limit and stall constantly — one bad
     *  gateway must not blank the whole gallery), and the image URL is then resolved through the SAME gateway
     *  that just proved alive. Throws only when every route fails — the caller treats that as "no metadata". */
    private fun fetchMetadata(uri: String, tokenId: BigInteger): Pair<String?, String?> {
        val resolved = uri.replace("{id}", tokenId.toString()) // ERC-1155-style {id} templates
        var gateway = IPFS_GATEWAYS.first()
        val body = when {
            // Inline metadata (data: URI) — some contracts embed the JSON directly, no fetch needed.
            resolved.startsWith("data:application/json;base64,") ->
                String(Base64.decode(resolved.substringAfter("base64,"), Base64.DEFAULT), Charsets.UTF_8)
            resolved.startsWith("data:application/json,") -> resolved.substringAfter("data:application/json,")
            resolved.startsWith("ipfs://") -> {
                val path = resolved.removePrefix("ipfs://").removePrefix("ipfs/")
                var last: Throwable? = null
                IPFS_GATEWAYS.firstNotNullOfOrNull { g ->
                    runCatching { httpGet(g + path) }.onSuccess { gateway = g }.onFailure { last = it }.getOrNull()
                } ?: throw (last ?: IllegalStateException("all IPFS gateways failed"))
            }
            else -> httpGet(resolved)
        }
        val obj = json.parseToJsonElement(body).jsonObject
        val name = obj["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val image = (obj["image"] ?: obj["image_url"])?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        return name to image?.let { ipfsToHttp(it, gateway) }
    }

    private fun httpGet(url: String): String =
        metaHttp.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code} $url" }
            resp.body?.string().orEmpty()
        }

    /** eth_call returning a dynamic ABI `string` (offset word + length word + UTF-8 data). */
    private fun readString(clients: List<org.web3j.protocol.Web3j>, to: String, data: String): String? {
        val hex = ethCallHex(clients, to, data) ?: return null
        val body = hex.removePrefix("0x")
        if (body.length < 128) return null
        val len = runCatching { BigInteger(body.substring(64, 128), 16).toInt() }.getOrNull() ?: return null
        if (len <= 0 || len > MAX_URI_CHARS || 128 + len * 2 > body.length) return null
        return runCatching {
            String(body.substring(128, 128 + len * 2).chunked(2).map { it.toInt(16).toByte() }.toByteArray(), Charsets.UTF_8).trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** eth_call returning a single address word (e.g. ownerOf). Null when the call reverts (burned token). */
    private fun readAddress(clients: List<org.web3j.protocol.Web3j>, to: String, data: String): String? {
        val hex = ethCallHex(clients, to, data)?.removePrefix("0x") ?: return null
        if (hex.length < 64) return null
        return "0x" + hex.substring(0, 64).takeLast(40)
    }

    private fun ethCallHex(clients: List<org.web3j.protocol.Web3j>, to: String, data: String): String? =
        tx.readWithFallback(clients) { c ->
            c.ethCall(Transaction.createEthCallTransaction(null, to, data), DefaultBlockParameterName.LATEST).send().checked().value
        }?.takeIf { it.isNotBlank() && it != "0x" }
}

/** A non-negative integer as a 32-byte ABI word (hex, no prefix). */
private fun uintWord(v: BigInteger): String = v.toString(16).padStart(64, '0')

/** Public IPFS gateways, tried in order — one stalled/rate-limited gateway must not blank the gallery. */
private val IPFS_GATEWAYS = listOf(
    "https://ipfs.io/ipfs/",
    "https://dweb.link/ipfs/",
    "https://gateway.pinata.cloud/ipfs/",
)

/** ipfs://[ipfs/]CID/path → an HTTPS [gateway] URL; anything else passes through unchanged. */
fun ipfsToHttp(uri: String, gateway: String = IPFS_GATEWAYS.first()): String = when {
    uri.startsWith("ipfs://") -> gateway + uri.removePrefix("ipfs://").removePrefix("ipfs/")
    else -> uri
}
