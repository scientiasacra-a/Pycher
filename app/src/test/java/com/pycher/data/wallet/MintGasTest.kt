package com.pycher.data.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Unit tests for [MintGas.manual] — the gwei→wei conversion and the validity rules that gate manual-gas
 * minting (the EIP-1559 fees the broadcast actually pays). A null here blocks the mint, so the boundaries
 * are pinned.
 */
class MintGasTest {

    @Test
    fun `manual converts gwei fees to wei`() {
        val m = MintGas.manual(gasLimit = "250000", maxFeeGwei = "30", priorityGwei = "2")!!
        assertEquals(BigInteger.valueOf(250_000), m.gasLimit)
        assertEquals(BigInteger("30000000000"), m.maxFeeWei)    // 30 gwei
        assertEquals(BigInteger("2000000000"), m.maxPriorityWei) // 2 gwei
    }

    @Test
    fun `manual accepts fractional gwei`() {
        val m = MintGas.manual("250000", "1.5", "0.5")!!
        assertEquals(BigInteger("1500000000"), m.maxFeeWei)
        assertEquals(BigInteger("500000000"), m.maxPriorityWei)
    }

    @Test
    fun `manual is null when any field is blank`() {
        assertNull(MintGas.manual("", "30", "2"))
        assertNull(MintGas.manual("250000", "", "2"))
        assertNull(MintGas.manual("250000", "30", ""))
    }

    @Test
    fun `manual is null for non-positive values`() {
        assertNull(MintGas.manual("0", "30", "2"))
        assertNull(MintGas.manual("250000", "0", "2"))
        assertNull(MintGas.manual("250000", "30", "0"))
    }

    @Test
    fun `manual is null when priority exceeds max fee`() {
        assertNull(MintGas.manual("250000", "2", "3"))
    }

    @Test
    fun `manual allows priority equal to max fee`() {
        val m = MintGas.manual("250000", "5", "5")
        assertTrue(m is MintGas.Manual)
        assertEquals(m!!.maxFeeWei, m.maxPriorityWei)
    }

    @Test
    fun `manual is null for non-numeric input`() {
        assertNull(MintGas.manual("abc", "30", "2"))
        assertNull(MintGas.manual("250000", "x", "2"))
        assertNull(MintGas.manual("250000", "30", "?"))
    }

    @Test
    fun `Robinhood simulated mint uses exact estimate without reserve`() {
        val estimate = BigInteger.valueOf(100_000)
        assertEquals(estimate, mintGasLimit(Chain.ROBINHOOD, estimate))
        assertEquals(BigInteger.valueOf(1_000_000_000L), mintGasPrice(Chain.ROBINHOOD, BigInteger.valueOf(1_000_000_000L)))
    }

    @Test
    fun `Robinhood simulated mint has no priority tip or max fee headroom`() {
        val gasPrice = BigInteger.valueOf(1_000_000_000L)
        assertEquals(BigInteger.ZERO to gasPrice, mintEip1559Caps(Chain.ROBINHOOD, gasPrice, BigInteger.valueOf(500_000_000L)))
    }

    @Test
    fun `Ethereum and Base keep mint gas reserve policy`() {
        val estimate = BigInteger.valueOf(100_000)
        assertEquals(BigInteger.valueOf(125_000), mintGasLimit(Chain.ETHEREUM, estimate))
        assertEquals(BigInteger.valueOf(125_000), mintGasLimit(Chain.BASE, estimate))
        assertEquals(BigInteger.valueOf(1_200_000_000L), mintGasPrice(Chain.BASE, BigInteger.valueOf(1_000_000_000L)))
    }

    @Test
    fun `Robinhood ordinary transactions use live gas price and zero tip`() {
        val gasPrice = BigInteger.valueOf(1_000_000_000L)
        assertEquals(gasPrice, transactionGasPrice(Chain.ROBINHOOD, gasPrice))
        assertEquals(BigInteger.ZERO to gasPrice, mintEip1559Caps(Chain.ROBINHOOD, gasPrice, BigInteger.valueOf(500_000_000L)))
    }
}
