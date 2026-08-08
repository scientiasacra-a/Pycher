package com.pycher.data.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

/**
 * Unit tests for the pure SeaDrop mint assembly — the money-critical bit that decides what value is paid
 * and which fee recipient + calldata the mint broadcasts. No network: [seaDropMintCall] takes the already-
 * fetched drop + allowed recipient, so it's a pure function.
 */
class SeaDropTest {

    private val nft = "0x00000000000000000000000000000000000000Ab"
    private val beef = "0x000000000000000000000000000000000000bEEF"

    private fun drop(
        priceWei: BigInteger = BigInteger.valueOf(1_000),
        maxPerWallet: Int = 5,
        restrictFeeRecipients: Boolean = false,
    ) = PublicDrop(
        mintPriceWei = priceWei,
        startTime = 1L,
        endTime = 9_999_999_999L,
        maxPerWallet = maxPerWallet,
        feeBps = 500,
        restrictFeeRecipients = restrictFeeRecipients,
    )

    // ---- value (pays the CONFIRMED price) -----------------------------------

    @Test
    fun `value is the drop price times quantity`() {
        val call = seaDropMintCall(drop(priceWei = BigInteger.valueOf(1_000)), null, nft, quantity = 3)
        assertEquals(BigInteger.valueOf(3_000), call.value)
    }

    @Test
    fun `free mint sends zero value`() {
        val call = seaDropMintCall(drop(priceWei = BigInteger.ZERO), null, nft, quantity = 2)
        assertEquals(BigInteger.ZERO, call.value)
    }

    @Test
    fun `mint call rejects a malformed nft address`() {
        // addressWord now validates a 40-hex address instead of silently padding a garbled one into a wrong word.
        assertThrows(IllegalArgumentException::class.java) {
            seaDropMintCall(drop(), null, "0xdead", quantity = 1)
        }
    }

    // ---- fee recipient resolution -------------------------------------------

    @Test
    fun `unrestricted drop with no allowed recipient falls back to OpenSea's`() {
        val call = seaDropMintCall(drop(restrictFeeRecipients = false), null, nft, 1)
        assertEquals(addressWordOf(OPENSEA_FEE_RECIPIENT), feeRecipientWord(call.calldata))
    }

    @Test
    fun `unrestricted drop uses the allowed recipient when present`() {
        val call = seaDropMintCall(drop(restrictFeeRecipients = false), beef, nft, 1)
        assertEquals(addressWordOf(beef), feeRecipientWord(call.calldata))
    }

    @Test
    fun `restricted drop requires an allowed recipient`() {
        val e = assertThrows(IllegalStateException::class.java) {
            seaDropMintCall(drop(restrictFeeRecipients = true), null, nft, 1)
        }
        assertEquals("This drop restricts fee recipients but none is configured.", e.message)
    }

    @Test
    fun `restricted drop uses the allowed recipient`() {
        val call = seaDropMintCall(drop(restrictFeeRecipients = true), beef, nft, 1)
        assertEquals(addressWordOf(beef), feeRecipientWord(call.calldata))
    }

    // ---- ABI encoding of mintPublic -----------------------------------------

    @Test
    fun `calldata is selector + nft + feeRecipient + zero minter + quantity`() {
        val data = mintPublicCalldata(nft, OPENSEA_FEE_RECIPIENT, quantity = 7)
        assertEquals("0x161ac21f", data.take(10))                               // mintPublic(address,address,address,uint256) selector
        assertEquals(2 + 8 + 64 * 4, data.length)                               // 0x + 4-byte selector + 4 words
        assertEquals(addressWordOf(nft), word(data, 0))                         // nftContract
        assertEquals(addressWordOf(OPENSEA_FEE_RECIPIENT), word(data, 1))       // feeRecipient
        assertEquals("0".repeat(64), word(data, 2))                             // minterIfNotPayer = address(0) -> mints to msg.sender
        assertEquals(BigInteger.valueOf(7), BigInteger(word(data, 3), 16))      // quantity
    }

    // ---- helpers (mirror the production addressWord encoding) ----------------

    private fun addressWordOf(addr: String) = addr.removePrefix("0x").lowercase().padStart(64, '0')

    /** The i-th 32-byte word of the calldata, after the `0x` + 4-byte selector. */
    private fun word(data: String, i: Int): String =
        data.removePrefix("0x").substring(8).substring(i * 64, i * 64 + 64)

    private fun feeRecipientWord(calldata: String) = word(calldata, 1)
}
