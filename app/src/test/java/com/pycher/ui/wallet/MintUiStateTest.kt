package com.pycher.ui.wallet

import com.pycher.data.wallet.Chain
import com.pycher.data.wallet.MintGas
import com.pycher.data.wallet.MintTarget
import com.pycher.data.wallet.PublicDrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Unit tests for [MintUiState]'s canonical gate — the single source of "may this mint proceed" and the
 * effective quantity. The mint button AND the broadcast both rely on these, so the cap + presence rules
 * are pinned here.
 */
class MintUiStateTest {

    private fun drop(maxPerWallet: Int = 5) = PublicDrop(
        mintPriceWei = BigInteger.ZERO, startTime = 1L, endTime = 2L,
        maxPerWallet = maxPerWallet, feeBps = 0, restrictFeeRecipients = false,
    )

    /** A fully-ready-to-mint state; tests tweak one field to assert the gate. */
    private fun ready(amount: String = "1", maxPerWallet: Int = 5, storeUnavailable: Boolean = false) = MintUiState(
        target = MintTarget(name = "X", contract = "0xabc", chain = Chain.ETHEREUM),
        walletSelection = mapOf("0xwallet" to null),
        selectedRpc = "https://rpc.example",
        amount = amount,
        drop = drop(maxPerWallet),
        storeUnavailable = storeUnavailable,
    )

    // ---- quantity -----------------------------------------------------------

    @Test fun `quantity parses a positive int`() = assertEquals(3, MintUiState(amount = "3").quantity)
    @Test fun `quantity is zero for an empty field`() = assertEquals(0, MintUiState(amount = "").quantity)
    @Test fun `quantity is zero for a non-numeric field`() = assertEquals(0, MintUiState(amount = "abc").quantity)
    @Test fun `quantity is zero for zero`() = assertEquals(0, MintUiState(amount = "0").quantity)

    // ---- canMint ------------------------------------------------------------

    @Test fun `canMint is true when everything is set and within the cap`() =
        assertTrue(ready(amount = "2", maxPerWallet = 5).canMint)

    @Test fun `canMint is true at exactly the cap`() =
        assertTrue(ready(amount = "5", maxPerWallet = 5).canMint)

    @Test fun `canMint is false above the per-wallet cap`() =
        assertFalse(ready(amount = "6", maxPerWallet = 5).canMint)

    @Test fun `canMint is false with an empty amount`() =
        assertFalse(ready(amount = "").canMint)

    @Test fun `canMint is false without a resolved drop`() =
        assertFalse(ready().copy(drop = null).canMint)

    @Test fun `canMint is false without a target`() =
        assertFalse(ready().copy(target = null).canMint)

    @Test fun `canMint is false without a selected wallet`() =
        assertFalse(ready().copy(walletSelection = emptyMap()).canMint)

    @Test fun `canMint is true with multiple selected wallets`() =
        assertTrue(ready().copy(walletSelection = mapOf("0xa" to null, "0xb" to null, "0xc" to null)).canMint)

    @Test fun `canMint is false without a selected rpc`() =
        assertFalse(ready().copy(selectedRpc = null).canMint)

    @Test fun `canMint is false when the task store can't record`() =
        assertFalse(ready(storeUnavailable = true).canMint)

    // ---- per-wallet amounts -------------------------------------------------

    @Test fun `quantityFor follows the form amount by default`() =
        assertEquals(2, ready(amount = "2").copy(walletSelection = mapOf("0xa" to null)).quantityFor("0xa"))

    @Test fun `quantityFor uses a per-wallet override when set`() =
        assertEquals(3, ready(amount = "1").copy(walletSelection = mapOf("0xa" to "3")).quantityFor("0xa"))

    @Test fun `totalNfts sums each selected wallet's effective amount`() =
        assertEquals(5, ready(amount = "1").copy(walletSelection = mapOf("0xa" to null, "0xb" to "4")).totalNfts) // 0xa follows form (1) + 0xb override (4)

    @Test fun `canMint is false when a selected wallet's override exceeds the cap`() =
        assertFalse(ready(maxPerWallet = 5).copy(walletSelection = mapOf("0xa" to "6")).canMint)

    @Test fun `canMint is true when per-wallet overrides are within the cap`() =
        assertTrue(ready(maxPerWallet = 5).copy(walletSelection = mapOf("0xa" to "5", "0xb" to "2")).canMint)

    // ---- gas mode (Simulate vs Manual) --------------------------------------

    @Test fun `mintGas is Simulate by default`() =
        assertEquals(MintGas.Simulate, ready().mintGas)

    @Test fun `simulate mode ignores the empty gas fields`() =
        assertTrue(ready().copy(simulate = true, gasLimit = "", maxFee = "", priority = "").canMint)

    @Test fun `manual mode is mintable with valid EIP-1559 gas`() {
        val s = ready().copy(simulate = false, gasLimit = "250000", maxFee = "30", priority = "2")
        assertTrue(s.mintGas is MintGas.Manual)
        assertTrue(s.canMint)
    }

    @Test fun `manual mode blocks minting with blank gas`() {
        val s = ready().copy(simulate = false)
        assertNull(s.mintGas)
        assertFalse(s.canMint)
    }

    @Test fun `manual mode blocks minting when priority exceeds max fee`() =
        assertFalse(ready().copy(simulate = false, gasLimit = "250000", maxFee = "2", priority = "3").canMint)

    // ---- eligibleOpenTs (the ONE snipe open-time the countdown display AND the fire scheduler both read) --------

    @Test fun `eligibleOpenTs is 0 with no drop`() =
        assertEquals(0L, MintUiState().eligibleOpenTs(gridOdd = true))

    @Test fun `eligibleOpenTs is 0 when startTime is 0`() =
        assertEquals(0L, ready().copy(drop = drop().copy(startTime = 0L)).eligibleOpenTs(gridOdd = true))

    @Test fun `eligibleOpenTs keeps an on-grid start (odd start, odd grid)`() =
        assertEquals(1001L, ready().copy(drop = drop().copy(startTime = 1001L)).eligibleOpenTs(gridOdd = true))

    @Test fun `eligibleOpenTs bumps an off-grid start to the next slot (even start, odd grid)`() =
        assertEquals(1001L, ready().copy(drop = drop().copy(startTime = 1000L)).eligibleOpenTs(gridOdd = true))

    @Test fun `eligibleOpenTs keeps an on-grid start on an even grid`() =
        assertEquals(1000L, ready().copy(drop = drop().copy(startTime = 1000L)).eligibleOpenTs(gridOdd = false))

    @Test fun `eligibleOpenTs bumps an off-grid start on an even grid`() =
        assertEquals(1002L, ready().copy(drop = drop().copy(startTime = 1001L)).eligibleOpenTs(gridOdd = false))

    // ---- restricted-fee-recipient gate (a restricted drop can't mint until its allowed recipient is loaded) ----

    @Test fun `canMint is false for a restricted drop with no fee recipient`() =
        assertFalse(ready().copy(drop = drop().copy(restrictFeeRecipients = true), allowed = null).canMint)

    @Test fun `canMint is true for a restricted drop once the fee recipient is loaded`() =
        assertTrue(ready().copy(drop = drop().copy(restrictFeeRecipients = true), allowed = "0xfee").canMint)
}
