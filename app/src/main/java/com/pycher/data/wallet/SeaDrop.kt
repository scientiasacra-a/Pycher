package com.pycher.data.wallet

import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import java.math.BigInteger

/** Canonical OpenSea SeaDrop 1.0 contract — the same CREATE2 address on Ethereum, Base and other chains. */
const val SEADROP_ADDRESS = "0x00005EA00Ac477B1030CE78506496e8C2dE24bf5"

/** OpenSea's SeaDrop fee recipient — the allowed recipient for OpenSea-created drops, and a safe non-zero
 *  fallback for unrestricted drops (SeaDrop reverts on a zero fee recipient). */
const val OPENSEA_FEE_RECIPIENT = "0x0000a26b00c1F0DF003000390027140000fAa719"

private const val GET_PUBLIC_DROP = "0xbc6a629c" // keccak256("getPublicDrop(address)")[:4]
private const val GET_ALLOWED_FEE_RECIPIENTS = "0x68632274" // getAllowedFeeRecipients(address)
private const val MINT_PUBLIC = "0x161ac21f" // mintPublic(address,address,address,uint256)

private fun addressWord(addr: String): String {
    val hex = addr.removePrefix("0x").lowercase()
    require(hex.length == 40 && hex.all { it in "0123456789abcdef" }) { "Invalid EVM address: $addr" }
    return hex.padStart(64, '0')
}

private val INT_MAX = BigInteger.valueOf(Int.MAX_VALUE.toLong())

/** A uint256 word -> Int, CLAMPED to Int.MAX_VALUE. A raw [BigInteger.toInt] keeps only the low 32 bits, so a
 *  large cap (e.g. an "unlimited" maxPerWallet = type(uint256).max) would wrap to a negative/small value — which
 *  for maxPerWallet flips the drop's `maxPerWallet > 0` validity check false and wrongly rejects a real drop. The
 *  word is parsed from hex so it's always non-negative; we only need to cap the top. */
private fun BigInteger.clampToInt(): Int = if (this > INT_MAX) Int.MAX_VALUE else toInt()

/**
 * A SeaDrop public-mint phase read from chain. [mintPriceWei] is the price PER token (an FCFS mint sends
 * value = mintPriceWei * quantity). [startTime]/[endTime] are unix seconds, [maxPerWallet] the per-wallet
 * cap. A token that isn't a SeaDrop drop has no public drop (the read returns null).
 */
data class PublicDrop(
    val mintPriceWei: BigInteger,
    val startTime: Long,
    val endTime: Long,
    val maxPerWallet: Int,
    val feeBps: Int,
    val restrictFeeRecipients: Boolean,
)

/**
 * Read the public-drop config for [nftContract] from the SeaDrop contract via a hand-encoded eth_call
 * (decoded directly — no web3j ABI reflection). Returns null if the token isn't a SeaDrop drop (the call
 * reverts or returns empty). All-zero price is a legitimate FREE mint, not "no drop".
 */
fun seaDropPublicDrop(web3: Web3j, nftContract: String): PublicDrop? {
    val arg = addressWord(nftContract)
    val response = web3.ethCall(
        Transaction.createEthCallTransaction(null, SEADROP_ADDRESS, GET_PUBLIC_DROP + arg),
        DefaultBlockParameterName.LATEST,
    ).send()
    val hex = response.value
    if (response.hasError() || hex.isNullOrBlank() || hex == "0x") return null
    val h = hex.removePrefix("0x")
    if (h.length < 64 * 6) return null
    return runCatching {
        fun word(i: Int) = BigInteger(h.substring(i * 64, i * 64 + 64), 16)
        PublicDrop(
            mintPriceWei = word(0),
            startTime = word(1).toLong(),
            endTime = word(2).toLong(),
            maxPerWallet = word(3).clampToInt(),
            feeBps = word(4).clampToInt(),
            restrictFeeRecipients = word(5).signum() != 0,
        )
    }.getOrNull()
        // getPublicDrop returns an all-zero struct (not a revert) for an UNREGISTERED token; a real public
        // drop always has a non-zero end time + per-wallet cap. Reject the phantom (a FREE mint keys on
        // price 0, not on the window/cap, so this still keeps legitimate free drops).
        ?.takeIf { it.endTime != 0L && it.maxPerWallet > 0 }
}

/**
 * The first Base 2s-grid second >= [startTime] on which a block can satisfy SeaDrop's `block.timestamp >= startTime`
 * check — i.e. the TRUE open time to fire against. Base mainnet block timestamps all share one parity ([gridOdd]
 * from a live sample), so an off-grid [startTime] opens up to ~2s after the displayed countdown. Firing against raw
 * startTime when it's off-grid targets a sub-start block and reverts NotActive — always fire against this.
 */
fun firstEligibleTs(startTime: Long, gridOdd: Boolean): Long =
    if ((startTime % 2L != 0L) == gridOdd) startTime else startTime + 1

/** Format a wei amount as a plain ETH string ("0" for a free mint, trailing zeros trimmed). */
fun weiToEth(wei: BigInteger): String =
    if (wei.signum() == 0) "0"
    else java.math.BigDecimal(wei).movePointLeft(18).stripTrailingZeros().toPlainString()

/**
 * The first allowed fee recipient for [nftContract] (read from SeaDrop). A drop with
 * restrictFeeRecipients=true rejects any other recipient, so the mint must pass this exact address.
 * Returns null if the token has none (i.e. not a standard public SeaDrop mint).
 */
fun allowedFeeRecipient(web3: Web3j, nftContract: String): String? {
    val response = web3.ethCall(
        Transaction.createEthCallTransaction(null, SEADROP_ADDRESS, GET_ALLOWED_FEE_RECIPIENTS + addressWord(nftContract)),
        DefaultBlockParameterName.LATEST,
    ).send()
    val h = response.value?.removePrefix("0x") ?: return null
    if (response.hasError() || h.length < 192) return null            // need offset + length + ≥1 address word
    val count = runCatching { BigInteger(h.substring(64, 128), 16).toInt() }.getOrDefault(0)
    if (count < 1) return null
    return "0x" + h.substring(128 + 24, 192)                          // last 20 bytes of the first address word
}

/**
 * ABI-encode SeaDrop.mintPublic(nftContract, feeRecipient, minterIfNotPayer, quantity). minterIfNotPayer
 * is left address(0) so SeaDrop mints to msg.sender (the signing wallet) — exactly the verified call.
 */
fun mintPublicCalldata(nftContract: String, feeRecipient: String, quantity: Int): String =
    MINT_PUBLIC +
        addressWord(nftContract) +
        addressWord(feeRecipient) +
        "0".repeat(64) + // minterIfNotPayer = address(0)
        BigInteger.valueOf(quantity.toLong()).toString(16).padStart(64, '0')

/** A ready-to-broadcast SeaDrop mint: the wei [value] to send and the encoded mintPublic [calldata]. */
data class SeaDropMintCall(val value: BigInteger, val calldata: String)

/**
 * Assemble the SeaDrop.mintPublic call from an already-read [drop] + [allowed] fee recipient — PURE (no I/O),
 * so the caller can fetch those CONCURRENTLY with the other pre-flight reads. The wei [value] is the CONFIRMED
 * (resolve-time) [drop].mintPriceWei × [quantity] — exactly the price the user saw.
 *
 * NOTE: there is intentionally NO pre-broadcast re-read of the on-chain price — an FCFS bot mints with the
 * resolve-time price for speed (re-reading the drop is the heavy eth_call deliberately kept off the mint path).
 * If the SeaDrop owner moves the price between resolve and broadcast, SeaDrop's exact `msg.value == price × qty`
 * check simply reverts the tx (a rare, accepted FCFS trade-off, same shape as the arm-time EIP-7702 guard).
 *
 * A restricted drop must use its allowed recipient; an unrestricted one falls back to OpenSea's (SeaDrop reverts
 * on address(0)). All the SeaDrop protocol knowledge lives here, none of the network reads.
 */
fun seaDropMintCall(
    drop: PublicDrop,
    allowed: String?,
    nftContract: String,
    quantity: Int,
): SeaDropMintCall {
    val feeRecipient = if (drop.restrictFeeRecipients) {
        allowed ?: error("This drop restricts fee recipients but none is configured.")
    } else {
        allowed ?: OPENSEA_FEE_RECIPIENT
    }
    val value = drop.mintPriceWei.multiply(BigInteger.valueOf(quantity.toLong()))
    return SeaDropMintCall(value, mintPublicCalldata(nftContract, feeRecipient, quantity))
}
