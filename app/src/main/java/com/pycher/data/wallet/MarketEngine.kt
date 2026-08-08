package com.pycher.data.wallet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.math.BigInteger
import java.security.SecureRandom

private const val ZERO_ADDRESS = "0x0000000000000000000000000000000000000000"
/** Cap on OpenSea's REQUIRED listing fees as a fraction of the price (bps). Marketplace fee + creator royalties
 *  realistically stay well under 15%; a fee response demanding more is treated as tampered/hostile and the listing is
 *  REFUSED — so a MITM / compromised OpenSea response can't route the seller's proceeds to an attacker's address. */
private const val MAX_TOTAL_FEE_BPS = 1500L
private val HEX_ADDRESS = Regex("^0x[0-9a-fA-F]{40}$")
private val APPROVAL_GAS_FALLBACK = BigInteger.valueOf(60_000)
private val CANCEL_GAS_FALLBACK = BigInteger.valueOf(90_000)
private const val APPROVAL_RECEIPT_WAIT_MS = 60_000L
private const val CANCEL_RECEIPT_WAIT_MS = 90_000L

/** The OpenSea chain identifier for a Seaport listing URL. */
private fun openSeaChain(chain: Chain): String = when (chain) {
    Chain.ETHEREUM -> "ethereum"
    Chain.BASE -> "base"
    Chain.ROBINHOOD -> "robinhood"
}

/**
 * Lists / cancels an NFT on OpenSea via Seaport 1.6. Runs on the shared [tx] kernel (credentials, nonce-serialized
 * approval/cancel broadcasts, reads) + [openSea] (fees + order POST). The order encoding is pure ([Seaport]).
 *
 * REAL: a listing is a signed order anyone can fill at the set price; the caller confirms + biometric-gates it.
 * SAFETY: OpenSea re-derives the order hash from the POSTed parameters and checks the signature recovers to the
 * offerer, so a mis-encoded order is rejected (never sold at the wrong price); on-chain cancel only affects the
 * caller's own orders.
 */
class MarketEngine(private val tx: TxEngine, private val openSea: OpenSeaService) {

    /** Create an ETH listing of [tokenId] at [priceWei] on [chain] for [durationSecs]. Approves the OpenSea conduit
     *  for the collection first if needed. Returns the signed [Seaport.Order] (persist it for unlisting). */
    suspend fun list(
        from: String, chain: Chain, nftContract: String, tokenId: BigInteger,
        priceWei: BigInteger, durationSecs: Long, apiKey: String,
    ): Result<Seaport.Order> = withContext(Dispatchers.IO) {
        runCatching {
            require(priceWei.signum() > 0) { "Price must be greater than zero" }
            require(durationSecs > 0) { "Bad duration" }
            val osChain = openSeaChain(chain)
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)

            // 1) Approve the OpenSea conduit to move this collection's NFTs on a sale (one-time per collection).
            ensureApproval(from, chain, nftContract, clients)

            // 2) The offerer's current Seaport counter (part of the order hash).
            val counter = tx.readUint(clients, Seaport.ADDRESS, Seaport.getCounterCalldata(from))

            // 3) OpenSea's REQUIRED fees → consideration items summing (with the seller proceeds) to the price.
            val slug = openSea.contractSlug(osChain, nftContract, apiKey).getOrThrow()
            val feeItems = openSea.listingFees(slug, apiKey).getOrThrow().map { f ->
                // OpenSea's fee response is UNTRUSTED (it isn't TLS-pinned): a hostile / MITM response could route the
                // seller's proceeds to an attacker via an outsized fee to a hostile recipient. Reject a malformed
                // recipient or an out-of-range fee BEFORE it ever reaches the seller's signature.
                require(f.recipient.matches(HEX_ADDRESS)) { "OpenSea returned a malformed fee recipient — listing refused." }
                require(f.bps in 0..MAX_TOTAL_FEE_BPS) { "OpenSea returned an out-of-range listing fee (${f.bps} bps) — listing refused." }
                Seaport.Consideration(Seaport.ITEM_TYPE_NATIVE, ZERO_ADDRESS, BigInteger.ZERO, priceWei.multiply(BigInteger.valueOf(f.bps)).divide(BigInteger.valueOf(10_000)), f.recipient)
            }
            val feeTotal = feeItems.fold(BigInteger.ZERO) { a, c -> a + c.amount }
            // The TOTAL required fees must stay under the cap; a response demanding more is treated as tampered/hostile
            // and refused (this + the per-item checks are the guard against a manipulated fee split stealing proceeds).
            require(feeTotal.multiply(BigInteger.valueOf(10_000)) <= priceWei.multiply(BigInteger.valueOf(MAX_TOTAL_FEE_BPS))) {
                "OpenSea's listing fees exceed ${MAX_TOTAL_FEE_BPS / 100}% of the price — listing refused (possible tampered response)."
            }
            val sellerProceeds = priceWei.subtract(feeTotal)
            require(sellerProceeds.signum() > 0) { "Price too low to cover fees" }
            val consideration = listOf(Seaport.Consideration(Seaport.ITEM_TYPE_NATIVE, ZERO_ADDRESS, BigInteger.ZERO, sellerProceeds, from)) + feeItems

            // 4) Build, sign, and POST the order.
            val now = System.currentTimeMillis() / 1000
            val creds = tx.loadCredentials(from)
            val base = Seaport.Order(
                offerer = from, nftContract = nftContract, tokenId = tokenId, consideration = consideration,
                startTime = now, endTime = now + durationSecs, salt = BigInteger(128, SecureRandom()),
                counter = counter, chainId = chain.chainId,
            )
            suspend fun signAndPost(o: Seaport.Order) = openSea.postListing(osChain, parametersJson(o), Seaport.sign(o, creds), apiKey)

            val first = signAndPost(base)
            if (first.isSuccess) return@runCatching base
            // Some collections require OpenSea's Signed Zone (a RESTRICTED order) — retry once as FULL_RESTRICTED
            // with the zone OpenSea's error names (fallback to the known zone). A different error just propagates.
            val msg = first.exceptionOrNull()?.message.orEmpty()
            if (!msg.contains("Signed Zone", ignoreCase = true) && !msg.contains("FULL_RESTRICTED", ignoreCase = true)) first.getOrThrow()
            val zone = Regex("required zone (0x[0-9a-fA-F]{40})").find(msg)?.groupValues?.get(1) ?: Seaport.OPENSEA_SIGNED_ZONE
            val restricted = base.copy(orderType = Seaport.ORDER_TYPE_FULL_RESTRICTED, zone = zone)
            signAndPost(restricted).getOrThrow()
            restricted
        }
    }

    /** Best-effort gas FEE (wei) to LIST — the one-time collection approval when it isn't approved yet, or ZERO
     *  when it already is (the listing itself is just an off-chain signature, no gas). For the confirm sheet. */
    suspend fun estimateListFeeWei(from: String, chain: Chain, nftContract: String): Result<BigInteger> = withContext(Dispatchers.IO) {
        runCatching {
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            val approved = tx.readUint(clients, nftContract, Seaport.isApprovedForAllCalldata(from, Seaport.OPENSEA_CONDUIT)).signum() != 0
            if (approved) BigInteger.ZERO
            else {
                val gas = tx.estimateGasOr(clients, from, nftContract, BigInteger.ZERO, Seaport.setApprovalForAllCalldata(Seaport.OPENSEA_CONDUIT, true), APPROVAL_GAS_FALLBACK)
                tx.expectedFeeWei(clients, chain, gas)
            }
        }
    }

    /** Best-effort gas FEE (wei) to UNLIST — the on-chain Seaport.cancel tx. For the confirm sheet. */
    suspend fun estimateUnlistFeeWei(order: Seaport.Order, chain: Chain): Result<BigInteger> = withContext(Dispatchers.IO) {
        runCatching {
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            val gas = tx.estimateGasOr(clients, order.offerer, Seaport.ADDRESS, BigInteger.ZERO, Seaport.cancelCalldata(order), CANCEL_GAS_FALLBACK)
            tx.expectedFeeWei(clients, chain, gas)
        }
    }

    /** Change a listing's price: cancel the existing [old] order on-chain, WAIT for it to confirm (so no one can
     *  fill the old — possibly cheaper — order in the gap), then create a fresh listing at [newPriceWei]. Returns
     *  the new signed order. */
    suspend fun editPrice(
        old: Seaport.Order, from: String, chain: Chain, nftContract: String, tokenId: BigInteger,
        newPriceWei: BigInteger, durationSecs: Long, apiKey: String,
    ): Result<Seaport.Order> = withContext(Dispatchers.IO) {
        runCatching {
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            val hash = unlist(old, chain).getOrThrow()
            tx.awaitReceipt(clients, hash, CANCEL_RECEIPT_WAIT_MS)
                ?: error("The old listing's cancel didn't confirm — it may still be active. Try again.")
            list(from, chain, nftContract, tokenId, newPriceWei, durationSecs, apiKey).getOrThrow()
        }
    }

    /** Cancel [order] on-chain via Seaport.cancel (only the offerer can cancel their own order). Returns the tx hash. */
    suspend fun unlist(order: Seaport.Order, chain: Chain): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val from = order.offerer
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            val data = Seaport.cancelCalldata(order)
            val nkey = tx.nonceKey(chain.chainId, from)
            tx.nonceLock(chain.chainId, from).withLock {
                val nonce = tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from)
                val gasPrice = tx.bufferedGasPrice(tx.readGasPrice(clients), SEND_FEE_BUFFER_TENTHS)
                val gasLimit = tx.estimateGasOr(clients, from, Seaport.ADDRESS, BigInteger.ZERO, data, CANCEL_GAS_FALLBACK)
                require(gasPrice.multiply(gasLimit) <= tx.readBalance(clients, from)) { "Insufficient ETH for gas" }
                tx.broadcastTx(from, chain, Seaport.ADDRESS, BigInteger.ZERO, data, nonce, gasPrice, gasLimit, clients, nkey)
            }
        }
    }

    private suspend fun ensureApproval(from: String, chain: Chain, nftContract: String, clients: List<org.web3j.protocol.Web3j>) {
        val approved = tx.readUint(clients, nftContract, Seaport.isApprovedForAllCalldata(from, Seaport.OPENSEA_CONDUIT)).signum() != 0
        if (approved) return
        val data = Seaport.setApprovalForAllCalldata(Seaport.OPENSEA_CONDUIT, true)
        val nkey = tx.nonceKey(chain.chainId, from)
        val hash = tx.nonceLock(chain.chainId, from).withLock {
            val nonce = tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from)
            val gasPrice = tx.bufferedGasPrice(tx.readGasPrice(clients), SEND_FEE_BUFFER_TENTHS)
            val gasLimit = tx.estimateGasOr(clients, from, nftContract, BigInteger.ZERO, data, APPROVAL_GAS_FALLBACK)
            require(gasPrice.multiply(gasLimit) <= tx.readBalance(clients, from)) { "Insufficient ETH for the approval gas" }
            tx.broadcastTx(from, chain, nftContract, BigInteger.ZERO, data, nonce, gasPrice, gasLimit, clients, nkey)
        }
        // Wait for the approval to mine — OpenSea's listing validation checks the collection is approved.
        tx.awaitReceipt(clients, hash, APPROVAL_RECEIPT_WAIT_MS) ?: error("Approval didn't confirm in time — try again.")
    }

    /** The Seaport OrderComponents as OpenSea's listing JSON (big values as decimal strings). */
    private fun parametersJson(o: Seaport.Order): JsonObject = buildJsonObject {
        put("offerer", JsonPrimitive(o.offerer))
        put("offer", buildJsonArray {
            add(buildJsonObject {
                put("itemType", JsonPrimitive(Seaport.ITEM_TYPE_ERC721))
                put("token", JsonPrimitive(o.nftContract))
                put("identifierOrCriteria", JsonPrimitive(o.tokenId.toString()))
                put("startAmount", JsonPrimitive("1"))
                put("endAmount", JsonPrimitive("1"))
            })
        })
        put("consideration", JsonArray(o.consideration.map { c ->
            buildJsonObject {
                put("itemType", JsonPrimitive(c.itemType))
                put("token", JsonPrimitive(c.token))
                put("identifierOrCriteria", JsonPrimitive(c.identifier.toString()))
                put("startAmount", JsonPrimitive(c.amount.toString()))
                put("endAmount", JsonPrimitive(c.amount.toString()))
                put("recipient", JsonPrimitive(c.recipient))
            }
        }))
        put("startTime", JsonPrimitive(o.startTime.toString()))
        put("endTime", JsonPrimitive(o.endTime.toString()))
        put("orderType", JsonPrimitive(o.orderType))
        put("zone", JsonPrimitive(o.zone))
        put("zoneHash", JsonPrimitive(o.zoneHash))
        put("salt", JsonPrimitive(o.salt.toString()))
        put("conduitKey", JsonPrimitive(o.conduitKey))
        put("totalOriginalConsiderationItems", JsonPrimitive(o.consideration.size))
        put("counter", JsonPrimitive(o.counter.toString()))
    }
}
