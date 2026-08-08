package com.pycher.data.wallet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigInteger

/** How long [NftForwarder.forwardMintedNfts] waits for the mint receipt before giving up (the NFTs stay safe). A
 *  public mint mines within a block, and a Bundle mint is already on-chain by the time the forward runs (the bundle
 *  engine confirms inclusion first) — so this window is ample. */
private const val RECEIPT_TIMEOUT_MS = 180_000L

/** Fallback gas limit for one ERC-721 safeTransferFrom when eth_estimateGas can't be read (a 721 transfer is ~60-90k;
 *  200k is generous headroom — EIP-1559/legacy refund the unused portion, so over-reserving only needs the balance). */
private val NFT_TRANSFER_GAS_FALLBACK = BigInteger.valueOf(200_000)

/** The result of an auto-forward: how many of [total] minted NFTs were moved, and the last transfer's tx hash. */
data class NftForwardOutcome(val moved: Int, val total: Int, val lastHash: String)

/**
 * The post-mint auto-forward ("Send to"): waits for the mint receipt, reads the minted token IDs from its ERC-721
 * Transfer logs, then moves each NFT to the destination. Runs on the shared [tx] kernel, so every transfer
 * serializes through the SAME per-address nonce lock + HWM as a concurrent mint/send from that wallet.
 */
class NftForwarder(private val tx: TxEngine) {

    /**
     * After a mint's tx is mined, forward every NFT it minted from [from] to [destination] on [chain]. Waits for the
     * mint [mintTxHash] receipt, reads the minted token IDs from its ERC-721 Transfer logs, then sends one
     * safeTransferFrom per token under [from]'s nonce lock (same serialization as a mint/send). Best-effort by design:
     * the NFTs are ALWAYS safe in [from], so a partial/failed forward just leaves them there to move manually.
     * Returns how many of how many moved + the last transfer hash. REAL MONEY (gas per transfer).
     */
    suspend fun forwardMintedNfts(
        from: String,
        chain: Chain,
        nftContract: String,
        destination: String,
        mintTxHash: String,
        selectedRpc: String,
    ): Result<NftForwardOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val dest = requireValidAddress(destination, label = "destination")
            require(!dest.equals(from, ignoreCase = true)) { "Destination is the minting wallet" }
            // Read the mint receipt (and later broadcast the transfers) through the selected RPC first — often the
            // user's Alchemy key, which just proved it works for this wallet — then the public fallbacks.
            val clients = tx.broadcastClientsFor(selectedRpc, chain)
            com.pycher.CrashLogger.breadcrumb("fwd.minter: awaiting receipt (${clients.size} clients, ${RECEIPT_TIMEOUT_MS}ms)")
            val receipt = tx.awaitReceipt(clients, mintTxHash, RECEIPT_TIMEOUT_MS) ?: error("Mint receipt not found — can't forward yet.")
            com.pycher.CrashLogger.breadcrumb("fwd.minter: receipt found statusOK=${receipt.isStatusOK} logs=${receipt.logs?.size}")
            require(receipt.isStatusOK) { "Mint reverted on-chain — nothing to forward." }
            val tokenIds = mintedTokenIds(receipt.logs, nftContract, from)
            com.pycher.CrashLogger.breadcrumb("fwd.minter: tokenIds=${tokenIds.size}")
            require(tokenIds.isNotEmpty()) { "No minted tokens found in the receipt to forward." }
            val creds = tx.loadCredentials(from)
            val nkey = tx.nonceKey(chain.chainId, from)
            var moved = 0
            var lastHash = ""
            com.pycher.CrashLogger.breadcrumb("fwd.minter: acquiring nonce lock…")
            tx.nonceLock(chain.chainId, from).withLock {
                // The three pre-transfer reads are independent — run them CONCURRENTLY (the same async pattern as the
                // mint's own preflight), one round trip instead of three. Every safeTransferFrom is the same shape, so
                // price + estimate ONCE and reuse for all tokens.
                val (startNonce, gasPrice, gasLimit) = coroutineScope {
                    // effectiveNonce INSIDE the async: the HWM is consulted right after the pending read lands, not
                    // after the slowest sibling — so a just-expiring HWM TTL can't slip a stale pending nonce through.
                    val n = async { tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from) }
                    // Same chain-aware quote as [TxEngine.sendEth]: Robinhood's all-in quote needs no buffer.
                    val g = async { tx.transactionGasPrice(chain, tx.readGasPrice(clients)) }
                    val e = async { tx.estimateGasOr(clients, from, nftContract, BigInteger.ZERO, erc721SafeTransferCalldata(from, dest, tokenIds.first()), NFT_TRANSFER_GAS_FALLBACK) }
                    Triple(n.await(), g.await(), e.await())
                }
                var nonce = startNonce
                // EIP-1559 fee caps for the forward tx. Robinhood (Arbitrum) headers carry NO baseFeePerGas — its
                // all-in gas quote IS the cap and it ignores tips — so skip the L1 fee read there (same rule as
                // [TxEngine.transactionEip1559Fees]); Ethereum keeps the shared base-fee/tip policy.
                val l1 = if (chain.usesEip1559) {
                    if (chain == Chain.ROBINHOOD) Triple(BigInteger.ZERO, BigInteger.ZERO, gasPrice)
                    else tx.l1Fees(clients, gasPrice)
                } else null
                com.pycher.CrashLogger.breadcrumb("fwd.minter: locked, nonce=$nonce gasLimit=$gasLimit; broadcasting ${tokenIds.size}")
                for (tokenId in tokenIds) {
                    val data = erc721SafeTransferCalldata(from, dest, tokenId)
                    val signed = if (l1 != null) sign1559Tx(creds, nftContract, BigInteger.ZERO, data, nonce, l1.second, l1.third, gasLimit, chain.chainId)
                    else signLegacyTx(creds, nftContract, BigInteger.ZERO, data, nonce, gasPrice, gasLimit, chain.chainId)
                    // Stop on the first broadcast failure (a nonce gap would strand the rest); report what moved.
                    val hash = runCatching {
                        withContext(NonCancellable) {
                            tx.broadcastWithFallback(clients, signed).hash.also { tx.advanceHwm(nkey, nonce.add(BigInteger.ONE)) }
                        }
                    }.onFailure { com.pycher.CrashLogger.breadcrumb("fwd.minter: token $tokenId broadcast FAILED ${it.message}") }.getOrNull() ?: break
                    com.pycher.CrashLogger.breadcrumb("fwd.minter: token $tokenId sent hash=…${hash.takeLast(8)}")
                    moved++; lastHash = hash; nonce = nonce.add(BigInteger.ONE)
                }
            }
            require(moved > 0) { "Couldn't forward any NFT — they remain in the minting wallet." }
            NftForwardOutcome(moved, tokenIds.size, lastHash)
        }
    }
}
