package com.pycher.data.wallet

import com.pycher.ui.multisend.MultisendUiState
import com.pycher.ui.multisend.Recipient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * The canonical recipient rules gate REAL sends (UI row validity + every engine require()) — so the accept/reject
 * boundary is pinned here. The sign-char cases are the important ones: web3j's WalletUtils.isValidAddress parses
 * the body with BigInteger(s, 16), which accepts "-"/"+"/Unicode digits, and Numeric.hexStringToByteArray then
 * encodes such a string to a DIFFERENT 20-byte address without throwing — a validator that let one through could
 * sign a valid tx to the wrong address.
 */
class MultisendValidationTest {

    private val lower = "0x" + "ab".repeat(20)                                   // valid, all-lowercase
    private val checksummed = "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913"       // Base USDC, correct EIP-55

    @Test fun `accepts lowercase and correct checksum`() {
        assertTrue(isValidRecipientAddress(lower))
        assertTrue(isValidRecipientAddress(checksummed))
    }

    @Test fun `trims whitespace and returns the cleaned address`() {
        assertEquals(lower, requireValidAddress("  $lower "))
        assertTrue(isValidRecipientAddress(" $lower "))
    }

    @Test fun `rejects a wrong EIP-55 checksum`() {
        assertFalse(isValidRecipientAddress(checksummed.replace("fCD6", "fcD6"))) // one case flipped
    }

    @Test fun `rejects sign characters that BigInteger would accept`() {
        assertFalse(isValidRecipientAddress("0x-" + "a".repeat(39))) // '-' → silent wrong-address encode in web3j
        assertFalse(isValidRecipientAddress("0x+" + "a".repeat(39)))
    }

    @Test fun `rejects non-ASCII Unicode digits`() {
        assertFalse(isValidRecipientAddress("0x" + "٠" + "a".repeat(39))) // Arabic-Indic zero
    }

    @Test fun `rejects missing or wrong 0x prefix`() {
        assertFalse(isValidRecipientAddress("ab".repeat(20)))          // bare 40-hex
        assertFalse(isValidRecipientAddress("0X" + "ab".repeat(20)))   // uppercase prefix
    }

    @Test fun `rejects wrong lengths and garbage`() {
        assertFalse(isValidRecipientAddress("0x" + "a".repeat(39)))
        assertFalse(isValidRecipientAddress("0x" + "a".repeat(41)))
        assertFalse(isValidRecipientAddress(""))
        assertFalse(isValidRecipientAddress("0x"))
        assertFalse(isValidRecipientAddress("0x" + "g".repeat(40)))    // non-hex letters
    }

    @Test fun `toBaseUnits scales positive decimals`() {
        assertEquals(BigInteger.valueOf(1_500_000), toBaseUnits("1.5", 6))
        assertEquals(BigInteger.ONE, toBaseUnits("0.000001", 6))
        assertEquals(BigInteger.TEN.pow(18), toBaseUnits("1", 18))
    }

    @Test fun `toBaseUnits rejects zero, sub-unit, negative and garbage`() {
        assertNull(toBaseUnits("0", 6))
        assertNull(toBaseUnits("0.0000001", 6)) // encodes to 0 base units
        assertNull(toBaseUnits("-1", 6))
        assertNull(toBaseUnits("", 6))
        assertNull(toBaseUnits("abc", 6))
    }

    @Test
    fun `multisend is available on all supported networks`() {
        assertEquals(null, disperseAddressFor(Chain.ROBINHOOD))
        assertEquals(DISPERSE_ADDRESS, disperseAddressFor(Chain.BASE))
        assertTrue(supportsMultisend(Chain.ROBINHOOD))
        assertTrue(supportsMultisend(Chain.BASE))
    }

    @Test
    fun `Robinhood multisender uses native transaction fee policy`() {
        val quote = BigInteger.valueOf(1_000_000_000L)
        assertEquals(quote, transactionGasPrice(Chain.ROBINHOOD, quote))
        assertEquals(BigInteger.ZERO to quote, mintEip1559Caps(Chain.ROBINHOOD, quote, BigInteger.valueOf(500_000_000L)))
    }

    @Test
    fun `OpenSea links normalize to collection slugs`() {
        assertEquals("test-dont-mint-please", openSeaSlug("https://opensea.io/collection/test-dont-mint-please/overview"))
        assertEquals("test-dont-mint-please", openSeaSlug(" test-dont-mint-please "))
    }

    @Test
    fun `blank OpenSea input is not treated as a slug`() {
        assertEquals(null, openSeaSlug("  "))
    }

    @Test
    fun `disperse form is blocked until source recipient and amount are valid`() {
        val invalid = MultisendUiState(chain = Chain.BASE, source = lower, recipients = listOf(Recipient(id = lower, address = lower)))
        assertFalse(invalid.canSend)
        assertEquals("Select at least one recipient and enter a positive amount.", invalid.sendBlockReason)
    }

    @Test
    fun `Robinhood one-to-many is not blocked by the network`() {
        val state = MultisendUiState(chain = Chain.ROBINHOOD, source = lower)
        assertFalse(state.canSend)
        assertEquals("Select at least one recipient and enter a positive amount.", state.sendBlockReason)
    }

    @Test
    fun `Robinhood uses direct fanout while Ethereum and Base use disperse`() {
        assertTrue(supportsMultisend(Chain.ROBINHOOD))
        assertEquals(null, disperseAddressFor(Chain.ROBINHOOD))
        assertEquals(DISPERSE_ADDRESS, disperseAddressFor(Chain.ETHEREUM))
        assertEquals(DISPERSE_ADDRESS, disperseAddressFor(Chain.BASE))
    }

    @Test
    fun `transport policy is explicit for each supported chain`() {
        assertEquals(MultisendTransport.DISPERSE, multisendTransport(Chain.ETHEREUM))
        assertEquals(MultisendTransport.DISPERSE, multisendTransport(Chain.BASE))
        assertEquals(MultisendTransport.DIRECT_TRANSFERS, multisendTransport(Chain.ROBINHOOD))
    }

    @Test
    fun `partial outcome retains completed hashes and failure`() {
        val outcome = MultisendOutcome(MultisendTransport.DIRECT_TRANSFERS, listOf("0xone", "0xtwo"), "third failed")
        assertEquals(listOf("0xone", "0xtwo"), outcome.hashes)
        assertEquals("third failed", outcome.failureReason)
    }
}
