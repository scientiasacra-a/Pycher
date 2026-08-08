package com.pycher.data.wallet

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.web3j.crypto.Credentials
import org.web3j.crypto.Hash
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import org.web3j.protocol.http.HttpService
import org.web3j.utils.Convert
import org.web3j.utils.Numeric
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** How long an address's next-nonce high-water mark stays trustworthy after a broadcast (ms). Long enough to
 *  bridge a PENDING read that lags our just-sent tx across nodes; short enough that a dropped tx auto-recovers.
 *  See [TxEngine.liveHwm]. */
private const val HWM_TTL_MS = 20_000L

/** A plain ETH transfer costs exactly 21000 gas. */
internal val GAS_LIMIT_TRANSFER: BigInteger = BigInteger.valueOf(21_000)

/** Transfer gas-price buffer (tenths): +20%. Used by BOTH [TxEngine.sendEth] (the price it signs with + its
 *  balance pre-check) AND [TxEngine.transferFeeEth] (the confirm dialog's estimate) — one symbol, so the shown
 *  fee always equals the reserved fee. Shared with the mint + multisend engines for the same reason. */
internal const val SEND_FEE_BUFFER_TENTHS = 12L

/** Max-send reserve buffer (tenths): +30%. Deliberately > [SEND_FEE_BUFFER_TENTHS] so a Max-filled amount still
 *  clears sendEth's +20% pre-check unless gas rises >~8% between the tap and the broadcast. */
private const val MAX_RESERVE_BUFFER_TENTHS = 13L

/** Receipt polling cadence: FAST while the tx is fresh (Base mines in ~2s — a 3s interval wasted a whole extra
 *  block of hot-wallet exposure), backing off to the slow interval once past the fast window (an L1/private
 *  inclusion can take minutes; hammering for that long buys nothing). */
private const val RECEIPT_POLL_FAST_MS = 700L
private const val RECEIPT_FAST_WINDOW_MS = 20_000L
private const val RECEIPT_POLL_MS = 3_000L

/** Floor for the EIP-1559 tip on an L1 Simulate mint (0.1 gwei). The tip normally TRACKS the network's suggested
 *  priority (gasPrice − baseFee); this floor only binds in a QUIET market (where a tiny tip is included fine) and
 *  just keeps it non-zero for Flashbots. It used to be a fixed 1.5 gwei, which dominated the fee when L1 gas was low.
 *  A hot/competitive drop should still use Manual gas with a deliberately bigger tip. */
private val L1_MIN_TIP_WEI = BigInteger.valueOf(100_000_000L)

/** Simulated mint gas price. Robinhood's sequencer is first-come, first-served and its standard gas quote already
 * includes the bundled L2 execution and L1 data components, so no generic +20% reserve or priority-auction tip is
 * added. Other chains retain the shared transfer/mint buffer. */
internal fun mintGasPrice(chain: Chain, gasPrice: BigInteger): BigInteger =
    if (chain == Chain.ROBINHOOD) gasPrice else gasPrice.multiply(BigInteger.valueOf(SEND_FEE_BUFFER_TENTHS)).divide(BigInteger.TEN)

/** Arbitrum's estimate already includes Robinhood's L1 data component; don't add generic limit headroom there. */
internal fun mintGasLimit(chain: Chain, estimated: BigInteger): BigInteger =
    if (chain == Chain.ROBINHOOD) estimated else estimated.multiply(BigInteger.valueOf(125)).divide(BigInteger.valueOf(100))
/** Pure gas-price policy shared by multisender tests and ordinary transaction assembly. */
internal fun transactionGasPrice(chain: Chain, gasPrice: BigInteger): BigInteger =
    if (chain == Chain.ROBINHOOD) gasPrice else gasPrice.multiply(BigInteger.valueOf(SEND_FEE_BUFFER_TENTHS)).divide(BigInteger.TEN)
/** Pure EIP-1559 cap policy used by tests and by the chain-specific fee rule. */
internal fun mintEip1559Caps(chain: Chain, gasPrice: BigInteger, baseFee: BigInteger): Pair<BigInteger, BigInteger> =
    if (chain == Chain.ROBINHOOD) BigInteger.ZERO to gasPrice
    else {
        val tip = maxOf(gasPrice.subtract(baseFee), L1_MIN_TIP_WEI)
        tip to baseFee.multiply(BigInteger.valueOf(3)).add(tip)
    }


/** OP-stack GasPriceOracle predeploy (same address on every OP-stack chain) — source of the L1 data fee. */
private const val GAS_PRICE_ORACLE = "0x420000000000000000000000000000000000000F"

/**
 * The shared transaction kernel every fund-moving feature runs on: the warm RPC client cache, per-(chain,address)
 * nonce serialization (lock + high-water mark), the decrypted-credentials cache, sequential-fallback reads,
 * the parallel-hedge broadcast, fee math, and the plain ETH transfer ops.
 *
 * ONE instance is shared by [SeaDropMinter], [Multisender] and [NftForwarder] (wired in [WalletRepository]) —
 * that sharing is load-bearing: a multisend/forward/transfer can never nonce-collide with a concurrent mint from
 * the same wallet BECAUSE they all serialize through this object's locks and advance the same HWM.
 */
class TxEngine(private val store: WalletSecretStore, rpcHttp: OkHttpClient) {

    // Derived clients retain the process-wide AppDns resolver from [rpcHttp].
    private val http: OkHttpClient = rpcHttp.newBuilder()
        .pingInterval(20, TimeUnit.SECONDS)
        .dns(com.pycher.data.network.AppDns)
        .build()

    // RPC clients keyed by rpcUrl, kept warm + reused so an FCFS mint never pays a cold TCP/TLS+DNS handshake.
    // [web3Url] is the reverse map (client -> its url) so the broadcast hedge can name the endpoint that won.
    private val rpcClients = ConcurrentHashMap<String, Web3j>()
    private val web3Url = ConcurrentHashMap<Web3j, String>()
    internal fun rpcWeb3(rpcUrl: String): Web3j =
        rpcClients.computeIfAbsent(rpcUrl) { Web3j.build(HttpService(rpcUrl, http)).also { c -> web3Url[c] = rpcUrl } }

    private fun hostOf(client: Web3j): String =
        web3Url[client]?.let { it.toHttpUrlOrNull()?.host ?: it } ?: ""

    // Detached scope for the parallel broadcast hedge: the LOSING endpoints keep their blocking web3j .send()
    // running (it isn't interruptible) after a winner is found, so they must NOT be joined by the caller's own
    // coroutine — else the broadcast would be gated by the SLOWEST endpoint. They finish + clean up within the
    // shared [rpcHttp] callTimeout; re-sending the same deterministic tx is harmless ("already known"). A BOUNDED
    // dispatcher caps the loser threads so a burst / black-holed endpoint can't exhaust the process-wide IO pool.
    private val broadcastScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(16))

    // Serialize each wallet's nonce-read-through-broadcast so two concurrent sends from the SAME address can't
    // both grab the same PENDING nonce (the loser would be rejected on-chain as "nonce too low").
    private val nonceLocks = ConcurrentHashMap<String, Mutex>()
    /** Nonce state is keyed by (chainId, address): the SAME EOA has INDEPENDENT nonce sequences on Ethereum vs Base,
     *  so sharing one key would let a Base HWM sign an L1 tx at a gapped nonce (stranded) and vice-versa. */
    internal fun nonceKey(chainId: Long, address: String) = "$chainId:${address.lowercase()}"
    internal fun nonceLock(chainId: Long, address: String) = nonceLocks.computeIfAbsent(nonceKey(chainId, address)) { Mutex() }

    /** Per-(chain,address) next-nonce high-water mark: the [next] nonce we WILL use, and [expiryMs] when it stops
     *  being trustworthy. IMMUTABLE, so the lock-free arm-path reader sees a consistent (next, expiry) pair — never a
     *  fresh next against a stale expiry (which three separate maps could tear into). */
    private class NonceHwm(val next: BigInteger, val expiryMs: Long)

    // Advanced under [nonceLock] after each broadcast so concurrent same-wallet sends serialize INDEPENDENTLY of which
    // RPC node accepted the send — the on-chain PENDING read can lag our own just-sent tx.
    private val nonceHwm = ConcurrentHashMap<String, NonceHwm>()

    /** The key's next-nonce HWM, but ONLY while still fresh. The HWM bridges a PENDING read that briefly lags our own
     *  just-broadcast tx across nodes; once the window passes we drop it and resync to the on-chain PENDING (which
     *  already counts any still-pending tx). Without this, a tx dropped from the mempool (e.g. underpriced in a gas
     *  war) would leave the HWM stuck one above PENDING forever, stranding every later mint at a gapped nonce until
     *  the process restarts. Returning null after the window auto-recovers that. */
    internal fun liveHwm(key: String): BigInteger? =
        nonceHwm[key]?.takeIf { System.currentTimeMillis() < it.expiryMs }?.next

    /** Record the next-nonce HWM for [key] after a broadcast, kept trustworthy for [HWM_TTL_MS]. STICKY: never SHORTEN
     *  a live window (max with any existing expiry) — a back-to-back same-wallet send must not truncate the window that
     *  is the only thing stopping a colliding nonce until the prior tx mines. */
    internal fun advanceHwm(key: String, next: BigInteger) {
        val expiry = maxOf(System.currentTimeMillis() + HWM_TTL_MS, nonceHwm[key]?.expiryMs ?: 0L)
        nonceHwm[key] = NonceHwm(next, expiry)
    }

    /** The nonce a send MUST use = max(on-chain PENDING, our live HWM) — the ONE rule that stops two same-wallet
     *  txs signing a colliding nonce (it bridges a PENDING read that lags our own just-sent tx). */
    internal fun effectiveNonce(pending: BigInteger, chainId: Long, from: String): BigInteger =
        maxOf(pending, liveHwm(nonceKey(chainId, from)) ?: BigInteger.ZERO)

    /** Read the account's on-chain PENDING nonce (Alchemy-first, public fallback). */
    internal fun readPendingNonce(clients: List<Web3j>, from: String): BigInteger =
        readWithFallback(clients) { c -> c.ethGetTransactionCount(from, DefaultBlockParameterName.PENDING).send().checked().transactionCount }

    /** Current gas price (Alchemy-first, public fallback). */
    internal fun readGasPrice(clients: List<Web3j>): BigInteger =
        readWithFallback(clients) { c -> c.ethGasPrice().send().checked().gasPrice }
    /** Gas price used by ordinary wallet transactions. Robinhood's sequencer ignores tips, so use its live quote
     * directly; other chains retain the existing +20% reserve. */
    internal fun transactionGasPrice(chain: Chain, gasPrice: BigInteger): BigInteger =
        com.pycher.data.wallet.transactionGasPrice(chain, gasPrice)

    /** EIP-1559 caps for ordinary transactions. Robinhood accepts type-2 transactions with a zero tip; Ethereum
     * keeps the existing base-fee/tip headroom policy. */
    internal fun transactionEip1559Fees(clients: List<Web3j>, chain: Chain, gasPrice: BigInteger): Pair<BigInteger, BigInteger> {
        if (chain == Chain.ROBINHOOD) return BigInteger.ZERO to gasPrice
        val (_, tip, maxFee) = l1Fees(clients, gasPrice)
        return tip to maxFee
    }

    /** Buffered gas PRICE for a transfer = [gasPrice] × [bufferTenths]/10, integer-floored. This is the exact price
     *  [sendEth] signs with — the ONE place the transfer gas math lives, so the estimate and the send can't drift. */
    internal fun bufferedGasPrice(gasPrice: BigInteger, bufferTenths: Long): BigInteger =
        gasPrice.multiply(BigInteger.valueOf(bufferTenths)).divide(BigInteger.TEN)

    /** Transfer FEE in wei = chain-aware gas price × 21000. */
    private fun transferFeeWei(chain: Chain, gasPrice: BigInteger, bufferTenths: Long): BigInteger =
        transactionGasPrice(chain, gasPrice).multiply(GAS_LIMIT_TRANSFER)

    /** EIP-1559 (baseFee, tip, maxFee) for an L1 tx at [gasPrice] (already the +20% buffered price): tip = the
     *  network's suggested priority (gasPrice − baseFee), floored at a small [L1_MIN_TIP_WEI] so it's non-zero for
     *  Flashbots but still TRACKS a quiet market instead of forcing a fat tip; maxFee = 3×baseFee + tip for headroom
     *  across L1's slow inclusion window. ONE source: the mint SIGNS with tip+maxFee, and the confirm estimate shows
     *  the EXPECTED spend (baseFee+tip)×gasLimit off the same numbers — so the shown fee tracks what you actually pay. */
    internal fun l1Fees(clients: List<Web3j>, gasPrice: BigInteger): Triple<BigInteger, BigInteger, BigInteger> {
        val baseFee = readWithFallback(clients) { c ->
            Numeric.decodeQuantity(c.ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).send().checked().block.baseFeePerGas)
        }
        val tip = maxOf(gasPrice.subtract(baseFee), L1_MIN_TIP_WEI)
        val maxFee = baseFee.multiply(BigInteger.valueOf(3)).add(tip)
        return Triple(baseFee, tip, maxFee)
    }
    /** Estimate a SeaDrop mint. Robinhood's Arbitrum estimate already includes the L1 data component, so retain
     * the node estimate; Ethereum/Base keep the shared +25% safety headroom. */
    internal fun estimateMintGas(clients: List<Web3j>, chain: Chain, from: String, to: String, valueWei: BigInteger, data: String): BigInteger {
        val estimated = readWithFallback(clients) { c ->
            c.ethEstimateGas(Transaction.createFunctionCallTransaction(from, null, null, null, to, valueWei, data)).send().checked()
        }.amountUsed
        return mintGasLimit(chain, estimated)
    }

    /** Build simulated-mint EIP-1559 fees. Robinhood ignores tips and uses its all-in gas quote as the cap. */
    internal fun mintEip1559Fees(clients: List<Web3j>, chain: Chain, gasPrice: BigInteger): Triple<BigInteger, BigInteger, BigInteger> {
        if (chain == Chain.ROBINHOOD) return Triple(BigInteger.ZERO, BigInteger.ZERO, gasPrice)
        val baseFee = readWithFallback(clients) { c ->
            Numeric.decodeQuantity(c.ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).send().checked().block.baseFeePerGas)
        }
        val (tip, maxFee) = mintEip1559Caps(chain, gasPrice, baseFee)
        return Triple(baseFee, tip, maxFee)
    }
    /** Expected simulated SeaDrop spend; separate from ordinary transfers because Robinhood's estimate already
     * includes the L1 data component and uses no tip. */
    internal fun expectedMintFeeWei(clients: List<Web3j>, chain: Chain, gasUnits: BigInteger): BigInteger {
        val gasPrice = mintGasPrice(chain, readGasPrice(clients))
        return if (chain == Chain.ETHEREUM) {
            val (baseFee, tip, _) = l1Fees(clients, gasPrice)
            baseFee.add(tip).multiply(gasUnits)
        } else {
            gasPrice.multiply(gasUnits)
        }
    }
    /** Broadcast one transaction using the chain's native envelope. Robinhood and Ethereum use type-2 EIP-1559;
     * Base remains legacy. The cap is used for both reservation and signing. */
    internal suspend fun broadcastTx(
        from: String, chain: Chain, to: String, valueWei: BigInteger, data: String,
        nonce: BigInteger, gasPrice: BigInteger, gasLimit: BigInteger, clients: List<Web3j>, nkey: String,
    ): String {
        val signed = if (chain.usesEip1559) {
            val (tip, maxFee) = transactionEip1559Fees(clients, chain, gasPrice)
            sign1559Tx(loadCredentials(from), to, valueWei, data, nonce, tip, maxFee, gasLimit, chain.chainId)
        } else {
            signLegacyTx(loadCredentials(from), to, valueWei, data, nonce, gasPrice, gasLimit, chain.chainId)
        }
        return withContext(NonCancellable) {
            broadcastWithFallback(clients, signed).hash.also { advanceHwm(nkey, nonce.add(BigInteger.ONE)) }
        }
    }


    /** Shared expected gas spend for ordinary transactions; Robinhood uses its all-in quote with no L1 fee read. */
    internal fun expectedFeeWei(clients: List<Web3j>, chain: Chain, gasUnits: BigInteger): BigInteger {
        val gasPrice = transactionGasPrice(chain, readGasPrice(clients))
        return when {
            chain == Chain.ROBINHOOD -> gasPrice.multiply(gasUnits)
            chain == Chain.ETHEREUM -> {
                val (baseFee, tip, _) = l1Fees(clients, gasPrice)
                baseFee.add(tip).multiply(gasUnits)
            }
            else -> gasPrice.multiply(gasUnits)
        }
    }

    // Cache of decrypted signing credentials, keyed by lowercased address. Populated for the active wallet on
    // opening the Mint screen + any wallet picked there (prewarmCredentials), so a mint skips the ~0.5s BIP-39/44
    // seed derivation on its FCFS path. SECURITY TRADE-OFF: the derived private key stays in RAM for the app
    // session (cleared on wallet delete / wipe / process death) instead of only during each mint. NOT cleared on
    // background — that wiped the pre-derive on every app-switch, defeating it. The Keystore still protects the
    // secret AT REST; key export doesn't use this cache.
    private val credCache = ConcurrentHashMap<String, Credentials>()

    /** Load + derive the signing [Credentials] for [from] (cached after the first derive — see [credCache]),
     *  zeroing the decrypted secret immediately after. */
    internal suspend fun loadCredentials(from: String): Credentials {
        val key = from.lowercase()
        credCache[key]?.let { return it } // pre-derived at wallet-select — skip the ~0.5s BIP-39/44 derivation
        val (secret, type) = store.loadSecret(from) ?: error("No wallet")
        val creds = try { credentialsFor(String(secret, Charsets.UTF_8), type) } finally { secret.fill(0) }
        // Fail CLOSED: never sign with a key that doesn't derive back to the requested wallet (store mismatch).
        check(creds.address.equals(from, ignoreCase = true)) { "Derived signer doesn't match the wallet." }
        credCache[key] = creds
        return creds
    }

    /** Open the selected RPC and Robinhood's broadcast-only sequencer in parallel before a mint. The sequencer is
     * intentionally warmed with an ignored chainId request: it rejects reads by design, but the HTTPS connection is
     * established before the FCFS broadcast. */
    suspend fun prewarmRpc(rpcUrl: String, chain: Chain? = null): Unit = withContext(Dispatchers.IO) {
        val urls = listOfNotNull(rpcUrl, chain?.sequencerRpcUrl).distinct()
        coroutineScope {
            urls.map { url -> async { runCatching { rpcWeb3(url).ethChainId().send() } } }.awaitAll()
        }
        Unit
    }

    /** Latest block on [rpcUrl] as (number, headerTimestampSeconds) via the warm client — feeds [ChainClock]'s
     *  snipe timing. Null on any error. */
    suspend fun latestBlock(rpcUrl: String): Pair<Long, Long>? = withContext(Dispatchers.IO) {
        runCatching {
            val b = rpcWeb3(rpcUrl).ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).send().block
            b.number.toLong() to b.timestamp.toLong()
        }.getOrNull()
    }

    /** Derive + cache [address]'s signing credentials ahead of a mint (call when the wallet is picked) so the
     *  mint skips the ~0.5s seed-phrase derivation on its critical path. Best-effort. */
    suspend fun prewarmCredentials(address: String): Unit = withContext(Dispatchers.Default) {
        runCatching { loadCredentials(address) }
        Unit
    }

    /** Drop ALL per-address state — cached keys + nonce high-water marks (called on wipe). Deliberately does NOT
     *  clear [nonceLocks]: a concurrent send may be HOLDING a Mutex, and removing it would let another same-wallet
     *  send acquire a FRESH Mutex and reuse the nonce. A stale Mutex is a negligible leak. */
    fun clearAllState() {
        credCache.clear()
        nonceHwm.clear()
    }

    /** Drop ONE wallet's per-address state on delete: the cached key AND its nonce HWM (across BOTH chains — the
     *  maps are keyed "chainId:address") — so a later re-import starts from the chain nonce, not a stale higher HWM.
     *  Called BEFORE the store delete so an in-flight send either already holds its key or re-reads the (now emptying)
     *  store and fails closed. The Mutex is intentionally NOT evicted (see [clearAllState]). */
    fun evictAddress(address: String) {
        val addr = address.lowercase()
        credCache.remove(addr)
        nonceHwm.keys.removeAll { it.endsWith(":$addr") } // "chainId:address" across both chains
    }

    /** The client set for a send: selected RPC + public RPCs for reads, with Robinhood's official broadcast-only
     * sequencer appended as a latency hedge. Reads remain Alchemy/public-first, so the sequencer's unsupported read
     * methods never delay normal preflight; raw signed transactions fan out to every endpoint in parallel. */
    internal fun broadcastClientsFor(rpcUrl: String, chain: Chain): List<Web3j> {
        val urls = buildList {
            add(rpcUrl)
            addAll(chain.rpcEndpoints.map { it.url })
            chain.sequencerRpcUrl?.let(::add)
        }
        return urls.distinct().map { rpcWeb3(it) }
    }

    /** Run [read] on the primary endpoint (Alchemy), FALLING BACK to the next on a throttle/timeout/error —
     *  SEQUENTIALLY, so the happy path is one call on Alchemy but a rate-limited primary can't fail the caller. Used
     *  for the pre-flight READS; the broadcast fans out in parallel instead (see [broadcastWithFallback]). Throws
     *  only if every endpoint fails. */
    internal fun <T> readWithFallback(clients: List<Web3j>, read: (Web3j) -> T): T {
        var lastError: Throwable? = null
        for (client in clients) {
            try {
                return read(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("All RPC endpoints failed.")
    }

    /** [from]'s PENDING native balance — funds a pending outgoing tx will consume are already subtracted. */
    internal fun readBalance(clients: List<Web3j>, from: String): BigInteger =
        readWithFallback(clients) { c -> c.ethGetBalance(from, DefaultBlockParameterName.PENDING).send().checked().balance }

    /** A single uint256 returned by an eth_call to [to] with [data] (0 on error/empty — callers treat that as a floor). */
    internal fun readUint(clients: List<Web3j>, to: String, data: String): BigInteger =
        readWithFallback(clients) { c ->
            val v = c.ethCall(Transaction.createEthCallTransaction(null, to, data), DefaultBlockParameterName.LATEST).send().checked().value
            if (v.isNullOrBlank() || v == "0x") BigInteger.ZERO else BigInteger(v.removePrefix("0x"), 16)
        }

    /** eth_estimateGas +25% headroom — THE one estimate rule (mint, disperse, transfers all price gas through here).
     *  THROWS on a failed estimate (a would-be revert must surface on the mint path); use [estimateGasOr] where a
     *  fallback ceiling is acceptable. */
    internal fun estimateGas(clients: List<Web3j>, from: String, to: String, valueWei: BigInteger, data: String): BigInteger =
        readWithFallback(clients) { c ->
            c.ethEstimateGas(Transaction.createFunctionCallTransaction(from, null, null, null, to, valueWei, data)).send().checked()
        }.amountUsed.multiply(BigInteger.valueOf(125)).divide(BigInteger.valueOf(100))

    /** [estimateGas], or [fallback] if the estimate can't be read (e.g. a token disperse whose approve isn't mined
     *  yet reverts the simulation). Over-reserving is safe: a legacy tx is charged gasUsed, not gasLimit, so the
     *  surplus is never spent — it only needs the balance to cover the ceiling. */
    internal fun estimateGasOr(clients: List<Web3j>, from: String, to: String, valueWei: BigInteger, data: String, fallback: BigInteger): BigInteger =
        runCatching { estimateGas(clients, from, to, valueWei, data) }.getOrDefault(fallback)

    /** The hash the winning endpoint accepted + which host [broadcastWithFallback] won on (for the Activity log). */
    internal data class BroadcastResult(val hash: String, val viaHost: String)

    /** ONE raw-tx submit to [client]; returns the tx hash on acceptance (or the deterministic [txHash] on a
     *  duplicate / "already known"), or null on any error — recording the first real rejection reason into [errRef]
     *  so an all-fail broadcast can surface WHY (insufficient funds / nonce too low / revert …) not a generic error. */
    private fun sendOnce(client: Web3j, hex: String, txHash: String, errRef: AtomicReference<String?>): String? =
        runCatching {
            val resp = client.ethSendRawTransaction(hex).send()
            when {
                // A non-erroring node should return the hash; a non-compliant one may return null/"" — fall back to the
                // deterministic hash so a real broadcast is never reported as an untrackable empty success.
                !resp.hasError() -> resp.transactionHash?.takeIf { it.isNotBlank() } ?: txHash
                isDuplicate(resp.error.message) -> txHash // already in a mempool — success
                else -> { errRef.compareAndSet(null, resp.error.message ?: "rejected"); null } // this node rejected — let another win
            }
        }.getOrElse { e -> errRef.compareAndSet(null, e.message ?: e.toString()); null }

    /**
     * Broadcast the SAME signed tx to ALL [clients] IN PARALLEL and return the hash from the FIRST to accept it — a
     * hedge that gets the fastest endpoint's latency with the others as backstop. Safe because the tx is
     * deterministic (one nonce + one signature => at most one ever mines): duplicate submits are idempotent — the
     * sequencer dedupes and other nodes return "already known", which counts as success. The losers keep running
     * in [broadcastScope] (a blocking web3j .send() can't be interrupted) so we never wait on the slowest node; if
     * EVERY endpoint fails, a lost response can still hide a landed tx, so confirm on-chain before declaring failure.
     */
    internal suspend fun broadcastWithFallback(clients: List<Web3j>, signedTx: ByteArray, rescueOnChain: Boolean = true): BroadcastResult {
        val hex = Numeric.toHexString(signedTx)
        val txHash = Numeric.toHexString(Hash.sha3(signedTx)) // deterministic; the hash every node reports for this tx
        val errRef = AtomicReference<String?>() // the first real rejection reason, surfaced only if EVERY endpoint fails
        if (clients.size == 1) {
            val client = clients.single()
            val h = sendOnce(client, hex, txHash, errRef)
            return when {
                h != null -> BroadcastResult(h, hostOf(client))
                // A private (Flashbots) send skips this rescue — the tx is invisible to public nodes, so a
                // not-found there is meaningless; a Flashbots error is a real failure to surface.
                rescueOnChain && txOnChain(clients, txHash) -> BroadcastResult(txHash, hostOf(client)) // lost response, tx actually landed
                else -> error("Broadcast rejected: ${errRef.get() ?: "by ${hostOf(client)}"}")
            }
        }
        val winner = CompletableDeferred<BroadcastResult>()
        // Fire every endpoint concurrently in the detached scope; the first acceptance completes [winner]
        // (CompletableDeferred.complete is idempotent — only the first sticks). Losers finish + clean up on their own.
        val jobs = clients.map { client ->
            broadcastScope.launch {
                sendOnce(client, hex, txHash, errRef)?.let { h -> winner.complete(BroadcastResult(h, hostOf(client))) }
            }
        }
        broadcastScope.launch {
            jobs.joinAll()
            if (!winner.isCompleted) {
                if (rescueOnChain && txOnChain(clients, txHash)) winner.complete(BroadcastResult(txHash, "on-chain"))
                else winner.completeExceptionally(IllegalStateException("All broadcast endpoints failed: ${errRef.get() ?: "none accepted"}"))
            }
        }
        return winner.await() // returns the moment ONE endpoint accepts; the slower endpoints never gate this
    }

    /** Whether [txHash] is known on-chain (mined or pending) to ANY endpoint — rescues a broadcast whose response
     *  was lost but whose tx actually landed. Best-effort: a read error counts as "not found" (report the failure). */
    private fun txOnChain(clients: List<Web3j>, txHash: String): Boolean =
        clients.any { c -> runCatching { c.ethGetTransactionByHash(txHash).send().transaction.isPresent }.getOrDefault(false) }

    /** A node response meaning "this exact tx is already here" — success under fallback re-broadcast, not a failure.
     *  Deliberately excludes "nonce too low" (that's a DIFFERENT tx occupying the nonce — a real failure for ours). */
    private fun isDuplicate(message: String?): Boolean = message != null &&
        listOf("already known", "already imported", "known transaction", "already exists", "alreadyknown", "transaction already in pool")
            .any { message.contains(it, ignoreCase = true) }


    /** Poll for [txHash]'s receipt until it appears or [timeoutMs] elapses (null = not mined in time). Each poll tries
     *  EVERY client and returns the first that HAS the receipt — a receipt "not found" comes back as an empty result
     *  (not an exception), so [readWithFallback] (which only falls back on a throw) would wrongly stop at the first
     *  node that hasn't indexed the tx and miss the ones that have. */
    internal suspend fun awaitReceipt(clients: List<Web3j>, txHash: String, timeoutMs: Long): org.web3j.protocol.core.methods.response.TransactionReceipt? {
        val start = SystemClock.elapsedRealtime()
        var polls = 0
        var errors = 0
        val seenErrors = LinkedHashSet<String>() // log each DISTINCT failure reason once (up to 3) — no guessing
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            polls++
            for (c in clients) {
                val r = runCatching { c.ethGetTransactionReceipt(txHash).send().checked().transactionReceipt.orElse(null) }
                    .onFailure { e ->
                        errors++
                        val m = "${e.javaClass.simpleName}: ${e.message ?: ""}".take(200)
                        if (seenErrors.size < 3 && seenErrors.add(m)) com.pycher.CrashLogger.breadcrumb("awaitReceipt err: $m")
                    }.getOrNull()
                if (r != null) {
                    com.pycher.CrashLogger.breadcrumb("awaitReceipt: found after $polls polls in ${SystemClock.elapsedRealtime() - start}ms ($errors read errors)")
                    return r
                }
            }
            // Fast cadence while fresh (catches a Base inclusion within ~a block), slow after (long private waits).
            delay(if (SystemClock.elapsedRealtime() - start < RECEIPT_FAST_WINDOW_MS) RECEIPT_POLL_FAST_MS else RECEIPT_POLL_MS)
        }
        com.pycher.CrashLogger.breadcrumb("awaitReceipt: NOT FOUND after $polls polls ($errors read errors) hash=$txHash")
        return null
    }

    /** The OP-stack (Base) L1 data fee for [signedTx], read from the GasPriceOracle predeploy's getL1Fee(bytes).
     *  Hand-encoded (matching SeaDrop.kt's style; no web3j ABI reflection): selector + the dynamic-bytes arg (offset,
     *  length, right-padded data). Given the SIGNED tx — the exact bytes posted to L1 — so on Bedrock this is the
     *  realized fee. Throws on a read/decode error so the caller's runCatching fails OPEN. */
    internal fun l1DataFee(clients: List<Web3j>, signedTx: ByteArray): BigInteger {
        val selector = Numeric.toHexStringNoPrefix(Hash.sha3("getL1Fee(bytes)".toByteArray())).substring(0, 8)
        val data = Numeric.toHexStringNoPrefix(signedTx)
        val offset = BigInteger.valueOf(32).toString(16).padStart(64, '0')            // bytes arg starts after the 1-word head
        val length = BigInteger.valueOf(signedTx.size.toLong()).toString(16).padStart(64, '0')
        val padded = data.padEnd((data.length + 63) / 64 * 64, '0')                   // right-pad data to a 32-byte multiple
        val calldata = "0x$selector$offset$length$padded"
        val resp = readWithFallback(clients) { c ->
            c.ethCall(Transaction.createEthCallTransaction(null, GAS_PRICE_ORACLE, calldata), DefaultBlockParameterName.LATEST).send().checked()
        }
        val h = resp.value?.removePrefix("0x").orEmpty()
        require(h.length >= 64) { "getL1Fee returned no value" }
        return BigInteger(h.substring(0, 64), 16)
    }

    // ── Plain ETH transfer ops ──────────────────────────────────────────────────────────────────────────────────

    /** The estimated fee of a plain ETH transfer on [chain] RIGHT NOW — the SAME value [sendEth] reserves (both use
     *  [SEND_FEE_BUFFER_TENTHS]), so the confirm dialog's estimate matches what the send actually reserves. */
    suspend fun transferFeeEth(chain: Chain): Result<BigDecimal> = withContext(Dispatchers.IO) {
        runCatching {
            val clients = broadcastClientsFor(chain.rpcUrl, chain)
            val feeWei = transferFeeWei(chain, readGasPrice(clients), SEND_FEE_BUFFER_TENTHS)
            Convert.fromWei(feeWei.toBigDecimal(), Convert.Unit.ETHER)
        }
    }

    /** The most ETH [from] can SEND right now on [chain]: PENDING balance minus the transfer fee at [MAX_RESERVE_BUFFER_TENTHS]
     *  (+30%) — deliberately MORE conservative than [sendEth]'s +20% pre-check, so a Max-filled send still passes even if
     *  gas ticks up between the tap and the broadcast. Never negative. */
    suspend fun maxSendableEth(from: String, chain: Chain): Result<BigDecimal> = withContext(Dispatchers.IO) {
        runCatching {
            val clients = broadcastClientsFor(chain.rpcUrl, chain)
            val balance = readBalance(clients, from)
            val reserve = transferFeeWei(chain, readGasPrice(clients), MAX_RESERVE_BUFFER_TENTHS)
            Convert.fromWei(balance.subtract(reserve).max(BigInteger.ZERO).toBigDecimal(), Convert.Unit.ETHER)
        }
    }

    /**
     * Plain ETH transfer routed through the SAME per-address [nonceLock] + [liveHwm] machinery as a mint, so a
     * transfer and a mint from one wallet can never grab the same nonce (one would otherwise be rejected "nonce too
     * low" or silently replace the other). Checksum/positive-amount validation, legacy gas at +20%, a PENDING
     * `value + gas <= balance` pre-check, sequential reads (Alchemy-first) and a parallel-hedge broadcast that
     * confirms on-chain before reporting failure (see [broadcastWithFallback]). REAL MONEY — caller must have confirmed.
     */
    suspend fun sendEth(from: String, chain: Chain, to: String, amountEth: BigDecimal): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val dest = requireValidAddress(to)
            val valueWei = Convert.toWei(amountEth, Convert.Unit.ETHER).toBigInteger()
            require(valueWei > BigInteger.ZERO) { "Amount must be greater than zero" }
            val clients = broadcastClientsFor(chain.rpcUrl, chain)
            val nkey = nonceKey(chain.chainId, from)
            nonceLock(chain.chainId, from).withLock {
                val gasLimit = GAS_LIMIT_TRANSFER
                val nonce = effectiveNonce(readPendingNonce(clients, from), chain.chainId, from)
                // Use the chain's native gas envelope and the same quote used by the fee preview.
                val gasPrice = transactionGasPrice(chain, readGasPrice(clients))
                require(valueWei.add(gasPrice.multiply(gasLimit)) <= readBalance(clients, from))
                    { "Insufficient funds for value + gas" }
                val signed = if (chain.usesEip1559) {
                    val (tip, maxFee) = transactionEip1559Fees(clients, chain, gasPrice)
                    sign1559Tx(loadCredentials(from), dest, valueWei, "", nonce, tip, maxFee, gasLimit, chain.chainId)
                } else {
                    signLegacyTx(loadCredentials(from), dest, valueWei, "", nonce, gasPrice, gasLimit, chain.chainId)
                }
                // Once the send fires it can land, so send + HWM advance must not be cancelled.
                withContext(NonCancellable) {
                    val txHash = broadcastWithFallback(clients, signed).hash
                    advanceHwm(nkey, nonce.add(BigInteger.ONE)) // plain transfers are always public
                    txHash
                }
            }
        }
    }
}
