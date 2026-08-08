package com.pycher.data.wallet

import org.web3j.protocol.core.methods.response.Log
import java.math.BigInteger

// keccak256("Transfer(address,address,uint256)") — the ERC-721 Transfer event topic (all three args indexed).
private const val TRANSFER_TOPIC = "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef"

// keccak256("ConsecutiveTransfer(uint256,uint256,address,address)") — the EIP-2309 batch-mint event (indexed:
// fromTokenId, fromAddress, toAddress; data: toTokenId). ERC721A's _mintERC2309 emits this instead of per-token logs.
private const val CONSECUTIVE_TRANSFER_TOPIC = "0xdeaa91b6123d068f5821d0fb0678463d1a8a6079fe8af5de3ce5e896dcf9133d"

// keccak256("safeTransferFrom(address,address,uint256)")[:4].
private const val SAFE_TRANSFER_FROM = "0x42842e0e"

// Sanity cap on a ConsecutiveTransfer range expansion — a real mint is small; a huge/malformed range is skipped.
private const val MAX_FORWARD_TOKENS = 5_000

/** Left-pad a hex value to a 32-byte ABI word (64 hex chars, no 0x). */
private fun word(hex: String): String = hex.removePrefix("0x").lowercase().padStart(64, '0')

/** The 20-byte address encoded in a 32-byte indexed topic (last 40 hex chars, 0x-prefixed, lowercased). */
private fun addressOfTopic(topic: String): String = "0x" + topic.removePrefix("0x").lowercase().takeLast(40)

/** ERC-721 `safeTransferFrom(from, to, tokenId)` calldata. Pure — no I/O. */
fun erc721SafeTransferCalldata(from: String, to: String, tokenId: BigInteger): String =
    SAFE_TRANSFER_FROM + word(from) + word(to) + word(tokenId.toString(16))

/**
 * The token IDs a mint receipt shows freshly minted to [minter] on [contract] — the ERC-721 logs from the zero
 * address (a mint) to the minter. Pure over the receipt's [logs]; used to forward exactly what was minted. Handles
 * both the standard per-token `Transfer` (3 indexed args → 4 topics) and the EIP-2309 `ConsecutiveTransfer` batch
 * event (ERC721A `_mintERC2309`), expanding its [fromTokenId..toTokenId] range. ERC-1155 mints emit different
 * events and are skipped (the forward then reports "no tokens found" and the NFTs stay safe to move manually).
 */
fun mintedTokenIds(logs: List<Log>, contract: String, minter: String): List<BigInteger> {
    val zero = "0x" + "0".repeat(40)
    val minterLc = minter.lowercase()
    val contractLc = contract.lowercase()
    val out = ArrayList<BigInteger>()
    for (log in logs) {
        val topics = log.topics ?: continue
        if (log.address?.lowercase() != contractLc || topics.size != 4) continue
        when (topics[0].lowercase()) {
            // Transfer(from indexed, to indexed, tokenId indexed): a mint = from 0x0 → minter, tokenId in topics[3].
            TRANSFER_TOPIC -> {
                if (addressOfTopic(topics[1]) == zero && addressOfTopic(topics[2]) == minterLc) {
                    runCatching { BigInteger(topics[3].removePrefix("0x"), 16) }.getOrNull()?.let { out.add(it) }
                }
            }
            // ConsecutiveTransfer(fromTokenId indexed, toTokenId in data, fromAddress indexed, toAddress indexed).
            CONSECUTIVE_TRANSFER_TOPIC -> {
                if (addressOfTopic(topics[2]) == zero && addressOfTopic(topics[3]) == minterLc) {
                    out.addAll(consecutiveRange(topics[1], log.data))
                }
            }
        }
    }
    return out.distinct() // a contract emitting both event kinds shouldn't double-forward a token
}

/** Expand an EIP-2309 ConsecutiveTransfer [fromTokenIdTopic]..[toTokenIdData] range into token IDs — empty if either
 *  bound is unparseable, the range is inverted, or it exceeds [MAX_FORWARD_TOKENS] (malformed/absurd → skip safely). */
private fun consecutiveRange(fromTokenIdTopic: String, toTokenIdData: String?): List<BigInteger> {
    val from = runCatching { BigInteger(fromTokenIdTopic.removePrefix("0x"), 16) }.getOrNull() ?: return emptyList()
    val to = runCatching { BigInteger((toTokenIdData ?: "").removePrefix("0x"), 16) }.getOrNull() ?: return emptyList()
    if (to < from || to.subtract(from) >= BigInteger.valueOf(MAX_FORWARD_TOKENS.toLong())) return emptyList()
    val ids = ArrayList<BigInteger>()
    var id = from
    while (id <= to) { ids.add(id); id = id.add(BigInteger.ONE) }
    return ids
}
