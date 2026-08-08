package com.pycher.data.wallet

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Hash
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.protocol.Web3j
import org.web3j.utils.Numeric
import java.math.BigInteger
import java.security.SecureRandom

/** Give a bundle this long to land before giving up (~24 L1 blocks ≈ 5 min — how long a private tx can realistically
 *  sit unincluded). A bundle that never lands costs ZERO gas, so the only downside of the wait is time. */
private const val BUNDLE_DEADLINE_MS = 300_000L

/** Max wait for the target block to be produced before re-firing for the next one (a slow L1 slot + margin). */
private const val BLOCK_WAIT_MS = 16_000L

/** A landed bundle: the block it was included in + each wallet's mint-tx hash (in bundle order). */
data class BundleOutcome(val landedBlock: Long, val txHashes: List<String>)

/**
 * Submits an ATOMIC Flashbots-style bundle (`eth_sendBundle`): every selected wallet's mint tx lands together in ONE
 * block, or none at all. The SAME signed bundle is fanned out to the Flashbots relay + the big builders
 * ([Chain.bundleBuilders]) each block, targeting the next block(s), and RE-FIRED every block until it lands or the
 * deadline passes. The bundle never touches the public mempool (no frontrunning; a reverting bundle is simply
 * dropped, costing zero gas) — this replaces the old single-tx Flashboot private send.
 *
 * Auth: builders that check it (the Flashbots relay REQUIRES it; Quasar uses it to bump the queue) accept an
 * `X-Flashbots-Signature: <address>:<sig>` header, where sig is the EIP-191 personal-sign of the hex keccak256 of the
 * JSON body by an ephemeral "searcher" key. That key holds no funds and never signs a transaction — it only tracks
 * builder-side reputation, so a fresh random key per session is fine.
 */
class BundleEngine(private val tx: TxEngine, private val http: OkHttpClient) {

    private val jsonMedia = "application/json".toMediaType()

    // Ephemeral searcher identity: a random secp256k1 key derived locally (no keystore, no funds). Only used to sign
    // the bundle REQUEST body for builder reputation — never a transaction.
    private val searcherKey: ECKeyPair by lazy {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        ECKeyPair.create(BigInteger(1, bytes)) // positive 256-bit scalar; the EC math reduces mod n
    }
    private val searcherAddress: String by lazy { "0x" + Keys.getAddress(searcherKey) }

    /** The "<address>:<signature>" value for the X-Flashbots-Signature header over [body] — EIP-191 personal-sign of
     *  the hex keccak256 of the body (the scheme every Flashbots-compatible builder expects). */
    private fun signatureHeader(body: String): String {
        val hashHex = Numeric.toHexString(Hash.sha3(body.toByteArray(Charsets.UTF_8))) // keccak256(body) as 0x-hex text
        val message = hashHex.toByteArray(Charsets.UTF_8)
        val prefix = ("\u0019Ethereum Signed Message:\n" + message.size).toByteArray(Charsets.UTF_8)
        val ethHash = Hash.sha3(prefix + message)                    // EIP-191 hash
        val sig = Sign.signMessage(ethHash, searcherKey, false)      // false: ethHash is already the final digest
        val sigHex = Numeric.toHexString(sig.r + sig.s + sig.v)      // 65-byte r||s||v (v = 27/28)
        return "$searcherAddress:$sigHex"
    }

    /** The `eth_sendBundle` JSON-RPC body for [txsHex] (0x-raw signed txs) targeting [blockNumber]. Hand-built JSON,
     *  matching the app's no-serialization-lib on-chain encoding style — every character here is auditable. */
    private fun bundleBody(txsHex: List<String>, blockNumber: Long): String {
        val txs = txsHex.joinToString(",") { "\"$it\"" }
        val blockHex = "0x" + blockNumber.toString(16)
        return """{"jsonrpc":"2.0","id":1,"method":"eth_sendBundle","params":[{"txs":[$txs],"blockNumber":"$blockHex"}]}"""
    }

    /** POST an already-signed [body] to one builder. Best-effort: a builder that errors/rejects just misses this round;
     *  inclusion is confirmed ON-CHAIN (below), never from the response. */
    private fun post(builderUrl: String, body: String, signature: String) {
        runCatching {
            val req = Request.Builder()
                .url(builderUrl)
                .post(body.toRequestBody(jsonMedia))
                .header("X-Flashbots-Signature", signature)
                .build()
            http.newCall(req).execute().use { /* response ignored — best-effort submit */ }
        }
    }

    /** The latest block number (Alchemy-first, public fallback). */
    private fun blockNumber(clients: List<Web3j>): Long =
        tx.readWithFallback(clients) { it.ethBlockNumber().send().checked().blockNumber.toLong() }

    /** Wait until the chain reaches [target] (or [timeoutMs] elapses), polling the block number. */
    private suspend fun awaitBlock(clients: List<Web3j>, target: Long, timeoutMs: Long) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runCatching { blockNumber(clients) }.getOrDefault(0L) >= target) return
            delay(2000)
        }
    }

    /**
     * Submit [signedTxs] as ONE atomic bundle to [chain]'s builders and re-fire every block until it lands or the
     * deadline passes. [clients] are the read endpoints (selected RPC first, then public) used only to poll the block
     * number + the receipt — no mint intent is exposed there. Returns the landed block + each tx's hash, or fails if
     * the bundle never landed in the window (in which case NOTHING was spent — a dropped bundle costs zero gas).
     */
    suspend fun submitBundle(signedTxs: List<ByteArray>, chain: Chain, clients: List<Web3j>): Result<BundleOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(signedTxs.isNotEmpty()) { "Empty bundle." }
                val builders = chain.bundleBuilders
                require(builders.isNotEmpty()) { "This chain has no bundle builders." }
                val txsHex = signedTxs.map { Numeric.toHexString(it) }
                val txHashes = signedTxs.map { Numeric.toHexString(Hash.sha3(it)) }
                val probe = txHashes.first() // atomic bundle: one tx landing means ALL landed (or none did)
                com.pycher.CrashLogger.breadcrumb("bundle: submitting ${txsHex.size} txs to ${builders.size} builders")
                coroutineScope {
                    // Re-fire the SAME signed bundle at the next block(s) every block — a sibling job, so inclusion
                    // detection below isn't gated by it. Re-firing after the bundle lands is harmless (same nonce →
                    // builders drop it, zero gas). A transient all-endpoints-fail read blip just skips a round.
                    val fire = launch {
                        while (isActive) {
                            val current = runCatching { blockNumber(clients) }.getOrNull()
                            if (current == null) { delay(2000); continue }
                            // Target the next two blocks for a little extra coverage.
                            for (target in (current + 1)..(current + 2)) {
                                val body = bundleBody(txsHex, target)
                                val signature = signatureHeader(body)
                                builders.forEach { b -> launch(Dispatchers.IO) { post(b, body, signature) } }
                            }
                            awaitBlock(clients, current + 1, BLOCK_WAIT_MS)
                        }
                    }
                    // Detect inclusion via the ONE canonical receipt-wait ([TxEngine.awaitReceipt]) — per-client and
                    // read-blip tolerant, polling continuously to the deadline and returning null ONLY after the full
                    // window with no receipt anywhere. That subsumes the old hand-rolled landed-block checks + the
                    // post-deadline retry, so a read blip can never declare a landed bundle "failed" (which would strand
                    // the NFTs and tempt a re-submit → double mint).
                    val receipt = tx.awaitReceipt(clients, probe, BUNDLE_DEADLINE_MS)
                    fire.cancel()
                    receipt?.let {
                        com.pycher.CrashLogger.breadcrumb("bundle: LANDED in block ${it.blockNumber}")
                        BundleOutcome(it.blockNumber.toLong(), txHashes)
                    } ?: error("Bundle wasn't confirmed within ~${BUNDLE_DEADLINE_MS / 1000}s — it may still land, so check the Activity tab before re-submitting (a landed bundle already minted).")
                }
            }
        }
}
