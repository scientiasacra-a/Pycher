package com.pycher.data.wallet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicLong

/** The full set of inputs that determines a SeaDrop mint — threaded as ONE value through [SeaDropMinter.armMint] /
 *  [SeaDropMinter.mint] / [SeaDropMinter.buildSignedMint] / the fingerprint instead of 8 positional args, and
 *  built ONCE by the Mint screen so the arm and the run can never diverge. [allowed] is the resolve-time fee
 *  recipient (passed in so the mint skips that eth_call). */
data class MintRequest(
    val from: String,
    val rpcUrl: String,
    val chain: Chain,
    val nftContract: String,
    val quantity: Int,
    val drop: PublicDrop,
    val allowed: String?,
    val gas: MintGas,
)

/** A successful mint's tx hash + a coarse phase-timing breakdown (ms) for the Activity speed log / diagnosis.
 *  [preflightMs] = everything up to broadcast (parallel reads + estimate + sign); [deriveMs] = the key-derive's
 *  own time (it runs in parallel, so it's a SUBSET of preflight); [broadcastMs] = the final broadcast hop.
 *  [broadcastVia] = the host of the endpoint that WON the parallel broadcast hedge (so a slow mint points at which
 *  RPC accepted it). On the armed fast path preflightMs/deriveMs are 0 — that happened OFF-path during arming. */
data class MintOutcome(
    val txHash: String,
    val preflightMs: Long,
    val deriveMs: Long,
    val broadcastMs: Long,
    val broadcastVia: String = "",
)

/** A fully-built + locally-signed mint tx, produced by [SeaDropMinter.armMint] DURING the confirm dialog so the
 *  actual mint is just the broadcast hop. [SeaDropMinter.mint] re-validates [nonce] under the per-address lock
 *  before broadcasting [signedTx]; a superseded nonce falls back to a fresh build. */
class ArmedTx(
    val signedTx: ByteArray,
    val nonce: BigInteger,
    val clients: List<Web3j>,
    val preflightMs: Long,
    val deriveMs: Long,
    val fingerprint: String, // every input that determines the tx — mint() refuses to broadcast a mismatch
)

/** Internal result of [SeaDropMinter.buildSignedMint]: the signed tx + the nonce it used (the caller owns the
 *  lock, the HWM advance, and the broadcast). */
private class SignedMint(val signedTx: ByteArray, val nonce: BigInteger, val preflightMs: Long, val deriveMs: Long)

/** The chosen tx to broadcast (armed fast path or freshly-built slow path) — unifies the two so mint() has a
 *  single broadcast + nonce-advance + outcome tail. Carries its OWN client list because the armed tx must
 *  broadcast through the endpoints it was armed with, not a re-derived list. */
private class Pick(
    val clients: List<Web3j>,
    val signedTx: ByteArray,
    val nonce: BigInteger,
    val preflightMs: Long,
    val deriveMs: Long,
)

/**
 * The SeaDrop FCFS mint engine — ONLY the latency-critical mint machinery (arm-ahead pre-sign, private/public
 * endpoint policy, the EIP-7702 guard, the fast-path nonce validation). Everything generic (warm clients, nonce
 * locks + HWM, credential cache, reads, fee math, the parallel-hedge broadcast) lives on the shared [tx] kernel,
 * which the multisend/forward/transfer ops run on too — one nonce state, so they can never collide with a mint.
 * REAL MONEY — callers must have confirmed.
 */
class SeaDropMinter(private val tx: TxEngine) {

    /**
     * ARM a mint: do all the reads + EIP-7702 guard + sign AHEAD of the broadcast (during the confirm dialog, off
     * the FCFS critical path) and return an [ArmedTx]. [mint] then re-validates the nonce under the lock and just
     * broadcasts — collapsing tap-to-broadcast to the single broadcast hop. Lock-free here; a nonce a concurrent
     * same-wallet mint consumes is caught at broadcast (falls back to a fresh build). Best-effort: a failure
     * (e.g. the 7702 guard) is returned so the caller silently degrades to the full [mint] path.
     */
    suspend fun armMint(req: MintRequest): Result<ArmedTx> = withContext(Dispatchers.IO) {
        runCatching {
            val clients = clientsFor(req)
            val sm = buildSignedMint(clients, req)
            // Arm with the broadcast endpoints + the spend fingerprint, so mint() refuses a stale/mismatched arm.
            ArmedTx(sm.signedTx, sm.nonce, clients, sm.preflightMs, sm.deriveMs, mintFingerprint(req))
        }
    }

    /**
     * Execute a SeaDrop public mint described by [req] (signer / RPC / chain / contract / quantity / drop / fee
     * recipient / gas), paying value = drop.mintPriceWei × quantity. The drop config + fee recipient are the
     * resolve-time values carried in [req] to keep their two heavy eth_calls OFF the FCFS critical path. Refuses an
     * EIP-7702-delegated wallet (sweeper protection); returns the broadcast tx hash. [req].gas picks Simulate
     * (estimate + network price) or Manual EIP-1559. [armed] (from [armMint]) is broadcast directly when its
     * nonce is still valid — collapsing tap-to-broadcast to the one hop. REAL MONEY — caller must have confirmed.
     */
    suspend fun mint(req: MintRequest, armed: ArmedTx? = null): Result<MintOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            // The mint's pre-flight reads and its broadcast both run on the same client list: the selected RPC
            // (Alchemy-first) then the chain's public endpoints.
            val clients = clientsFor(req)
            // Per-(chain,address) lock so two concurrent same-wallet mints can't reuse a nonce.
            val nkey = tx.nonceKey(req.chain.chainId, req.from)
            tx.nonceLock(req.chain.chainId, req.from).withLock {
                val fp = mintFingerprint(req)
                val pick = when {
                    // ARMED (pre-signed during the confirm dialog) whose nonce is still valid on-chain: broadcast the
                    // PRE-SIGNED tx directly, collapsing tap-to-broadcast to the one send hop. First VALIDATE its nonce
                    // against the authoritative on-chain PENDING; a superseded nonce falls through to the rebuild.
                    armed != null && armed.fingerprint == fp &&
                        armed.nonce == tx.effectiveNonce(tx.readPendingNonce(clients, req.from), req.chain.chainId, req.from) ->
                        Pick(armed.clients, armed.signedTx, armed.nonce, preflightMs = 0, deriveMs = 0)

                    // No armed tx, fingerprint mismatch, or a superseded nonce: build + sign under the lock.
                    else -> {
                        val sm = buildSignedMint(clients, req)
                        Pick(clients, sm.signedTx, sm.nonce, sm.preflightMs, sm.deriveMs)
                    }
                }
                // Once the broadcast fires the tx can land on-chain, so the send + nonce-HWM advance must complete
                // even if the caller is cancelled — else a landed tx would be reported failed with the HWM un-advanced.
                withContext(NonCancellable) {
                    val bStart = System.nanoTime()
                    // Advance the HWM only AFTER a confirmed accept (the on-chain rescue backstops a lost response).
                    val bres = tx.broadcastWithFallback(pick.clients, pick.signedTx, rescueOnChain = true)
                        .also { tx.advanceHwm(nkey, pick.nonce.add(BigInteger.ONE)) }
                    MintOutcome(
                        bres.hash, pick.preflightMs, pick.deriveMs,
                        broadcastMs = (System.nanoTime() - bStart) / 1_000_000,
                        broadcastVia = bres.viaHost,
                    )
                }
            }
        }
    }

    /** Best-effort estimate of ONE wallet's mint gas fee (wei) for the confirm dialog — never blocks the mint.
     *  Manual: maxFee × limit (exactly what it reserves). Simulate: chain-specific estimate + fee quote, with Robinhood
     *  retaining the node's exact Arbitrum estimate and all-in gas price instead of generic Ethereum headroom.
     *  priced via the shared [TxEngine.expectedMintFeeWei] — so the shown estimate equals what the mint actually pays.
     *  Reads use the SAME endpoints the mint does (private → selected RPC only, no public leak). */
    suspend fun estimateMintFeeWei(req: MintRequest): Result<BigInteger> = withContext(Dispatchers.IO) {
        runCatching {
            when (val gas = req.gas) {
                is MintGas.Manual -> gas.maxFeeWei.multiply(gas.gasLimit)
                is MintGas.Simulate -> {
                    val clients = clientsFor(req)
                    val call = seaDropMintCall(req.drop, req.allowed, req.nftContract, req.quantity)
                    val gasLimit = tx.estimateMintGas(clients, req.chain, req.from, SEADROP_ADDRESS, call.value, call.calldata)
                    tx.expectedMintFeeWei(clients, req.chain, gasLimit)
                }
            }
        }
    }

    /** A fingerprint of every input that determines the signed tx (signer, chain, contract, value, fee recipient,
     *  gas). [mint]'s fast path refuses a pre-signed [ArmedTx] whose fingerprint doesn't match the spend it was
     *  handed — so a stale/mismatched arm can NEVER be broadcast as the wrong tx; it falls to a fresh build. */
    private fun mintFingerprint(req: MintRequest): String {
        val g = when (val gas = req.gas) {
            is MintGas.Simulate -> "S"
            is MintGas.Manual -> "M:${gas.gasLimit}:${gas.maxFeeWei}:${gas.maxPriorityWei}"
        }
        return listOf(req.from.lowercase(), req.chain.chainId, req.nftContract.lowercase(), req.quantity, req.drop.mintPriceWei, req.allowed?.lowercase().orEmpty(), g).joinToString("|")
    }

    /** The client list a mint's pre-flight READS (nonce/gas/balance/code/estimate) run on AND its signed tx is
     *  BROADCAST to: the selected RPC (Alchemy-first) then the chain's public endpoints. Reads try them sequentially
     *  (a throttled primary can't fail the mint); the broadcast hedges them in parallel (fastest wins). */
    private fun clientsFor(req: MintRequest): List<Web3j> = tx.broadcastClientsFor(req.rpcUrl, req.chain)

    /** Build + LOCALLY SIGN the mint tx for [req] WITHOUT broadcasting — used to assemble a Flashbots [BundleEngine]
     *  bundle. Reads stay on the SELECTED RPC ONLY, so the mint intent (carried by eth_estimateGas) never leaks to
     *  public nodes before the private bundle lands. Runs the same EIP-7702 guard + balance pre-check as a normal
     *  mint: a wallet that can't safely mint throws, which fails the whole atomic bundle (all-or-nothing). */
    suspend fun signForBundle(req: MintRequest): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching { buildSignedMint(listOf(tx.rpcWeb3(req.rpcUrl)), req).signedTx }
    }

    /**
     * Sequential-fallback pre-flight reads + EIP-7702 guard + confirmed-price/fee assembly + local sign, producing
     * the signed tx + the nonce it used. Holds NO lock, advances NO HWM, and does NOT broadcast — the caller
     * ([mint] under the lock, or [armMint] lock-free) owns those. [req].drop + [req].allowed are the resolve-time values.
     */
    private suspend fun buildSignedMint(clients: List<Web3j>, req: MintRequest): SignedMint = coroutineScope {
        val (from, _, chain, nftContract, quantity, drop, allowed, gas) = req // rpcUrl unused here (clients derived)
        val t0 = System.nanoTime()
        val deriveNanos = AtomicLong() // absolute key-derive time (runs in parallel) — for the speed log
        // These reads run DURING the confirm dialog (arm-ahead) — OFF the tap-to-broadcast path. Each tries the
        // warm primary and FALLS BACK sequentially to another endpoint if it's throttled/timed-out, so a
        // rate-limited primary can't fail the whole arm (which would drop it to the slow on-path build). This is
        // sequential, NOT a parallel hedge, so it adds no loser-send load. The (cached) key load runs alongside.
        // The mintPublic calldata is pure — build it now so the gas estimate can launch at t0 (behind the guard read).
        val call = seaDropMintCall(drop, allowed, nftContract, quantity)
        val codeAsync = async { tx.readWithFallback(clients) { c -> c.ethGetCode(from, DefaultBlockParameterName.LATEST).send().checked() } }
        val nonceAsync = async { tx.readPendingNonce(clients, from) } // overlaps the code/balance/cred reads — keep async
        // PENDING (like the nonce) so the funds a pending outgoing tx will consume are already subtracted — a
        // LATEST balance would over-count them and pass an under-funded tx that then queues and never mines.
        val balanceAsync = async { tx.readBalance(clients, from) }
        val credentialsAsync = async { val s = System.nanoTime(); tx.loadCredentials(from).also { deriveNanos.set(System.nanoTime() - s) } }
        // Manual mode supplies its own EIP-1559 fees. Simulated mode uses Robinhood's exact all-in quote, while the
        // other chains retain the shared +20% gas-price reserve.
        val gasPriceAsync = if (gas is MintGas.Simulate) async { mintGasPrice(chain, tx.readGasPrice(clients)) } else null
        // Launch the chain-specific gas estimate at t0; would-be reverts are surfaced after the EIP-7702 guard.
        val estimateAsync = if (gas is MintGas.Simulate) async {
            runCatching { tx.estimateMintGas(clients, chain, from, SEADROP_ADDRESS, call.value, call.calldata) }
        } else null
        require(codeAsync.await().code == "0x") {
            "This wallet is delegated to a contract (EIP-7702) — a mint here could be swept by it. Mint from a clean wallet instead."
        }
        // Effective nonce = max(on-chain PENDING, our own high-water mark) — guards a PENDING read that lags our
        // own just-sent tx. (Read here; the broadcaster advances the HWM under the lock.)
        val nonce = tx.effectiveNonce(nonceAsync.await(), chain.chainId, from)
        val (signed, l2Cost) = when (gas) {
            // Simulate: use the node estimate and current chain-specific quote.
            is MintGas.Simulate -> {
                if (chain.usesEip1559) {
                    val (_, tip, maxFee) = tx.mintEip1559Fees(clients, chain, gasPriceAsync!!.await())
                    val gasLimit = estimateAsync!!.await().getOrThrow()
                    val l2 = maxFee.multiply(gasLimit)
                    require(call.value.add(l2) <= balanceAsync.await()) { "Insufficient funds for value + gas" }
                    sign1559Tx(credentialsAsync.await(), SEADROP_ADDRESS, call.value, call.calldata, nonce, tip, maxFee, gasLimit, chain.chainId) to l2
                } else {
                    val gasPrice = gasPriceAsync!!.await()
                    val gasLimit = estimateAsync!!.await().getOrThrow()
                    val l2 = gasPrice.multiply(gasLimit)
                    require(call.value.add(l2) <= balanceAsync.await()) { "Insufficient funds for value + gas" }
                    signLegacyTx(credentialsAsync.await(), SEADROP_ADDRESS, call.value, call.calldata, nonce, gasPrice, gasLimit, chain.chainId) to l2
                }
            }
            // Manual EIP-1559: user-set limit + fees, no estimate, no gas-price read.
            is MintGas.Manual -> {
                val l2 = gas.maxFeeWei.multiply(gas.gasLimit)
                require(call.value.add(l2) <= balanceAsync.await()) { "Insufficient funds for value + max gas" }
                sign1559Tx(credentialsAsync.await(), SEADROP_ADDRESS, call.value, call.calldata, nonce, gas.maxPriorityWei, gas.maxFeeWei, gas.gasLimit, chain.chainId) to l2
            }
        }
        // OP-stack (Base) also charges an L1 data fee on top of L2 gas; fold it into the balance check so a
        // near-empty wallet doesn't pass the L2-only check above and then revert on-chain. getL1Fee is read on the
        // SIGNED tx (the exact bytes posted to L1 -> the realized fee, not an over-estimate), and the whole thing is
        // fail-OPEN: a failed oracle read omits it, so this can only catch a real shortfall, never block a mint that
        // would actually succeed.
        if (chain.isOpStack) {
            val l1Fee = runCatching { tx.l1DataFee(clients, signed) }.getOrDefault(BigInteger.ZERO)
            if (l1Fee.signum() > 0) {
                require(call.value.add(l2Cost).add(l1Fee) <= balanceAsync.await()) { "Insufficient funds for value + gas (incl. Base L1 fee)" }
            }
        }
        SignedMint(signed, nonce, preflightMs = (System.nanoTime() - t0) / 1_000_000, deriveMs = deriveNanos.get() / 1_000_000)
    }
}
