package com.pycher.data.wallet

import org.junit.Assert.assertEquals
import org.junit.Test

/** Unit tests for chain endpoints, gas capabilities, and OpenSea chain mapping. */
class ChainTest {

    @Test
    fun `alchemy endpoint url is correct per chain`() {
        assertEquals("https://eth-mainnet.g.alchemy.com/v2/KEY", Chain.ETHEREUM.alchemyEndpoint("KEY").url)
        assertEquals("https://base-mainnet.g.alchemy.com/v2/KEY", Chain.BASE.alchemyEndpoint("KEY").url)
    }

    @Test
    fun `robinhood mainnet parameters are correct`() {
        assertEquals(4663L, Chain.ROBINHOOD.chainId)
        assertEquals("Robinhood", Chain.ROBINHOOD.displayName)
        assertEquals("ETH", Chain.ROBINHOOD.symbol)
        assertEquals("https://rpc.mainnet.chain.robinhood.com", Chain.ROBINHOOD.rpcUrl)
        assertEquals("https://robinhood-mainnet.g.alchemy.com/v2/KEY", Chain.ROBINHOOD.alchemyEndpoint("KEY").url)
        assertEquals(true, Chain.ROBINHOOD.usesEip1559)
        assertEquals(false, Chain.ROBINHOOD.supportsBundle)
    }

    @Test
    fun `Robinhood exposes a broadcast-only sequencer endpoint`() {
        assertEquals("https://sequencer.mainnet.chain.robinhood.com", Chain.ROBINHOOD.sequencerRpcUrl)
        assertEquals(null, Chain.ETHEREUM.sequencerRpcUrl)
    }

    @Test
    fun `OpenSea robinhood chain maps to Robinhood`() {
        assertEquals(Chain.ROBINHOOD, chainFromOpenSea("robinhood"))
        assertEquals(Chain.ROBINHOOD, chainFromOpenSea("ROBINHOOD"))
    }

    @Test
    fun `rpcOptions is Alchemy-only when a key is set`() {
        val opts = Chain.ETHEREUM.rpcOptions("KEY")
        assertEquals(1, opts.size)
        assertEquals("Alchemy", opts.first().label)
        assertEquals("https://eth-mainnet.g.alchemy.com/v2/KEY", opts.first().url)
    }

    @Test
    fun `rpcOptions is just the public list when the key is blank`() {
        assertEquals(Chain.ETHEREUM.rpcEndpoints, Chain.ETHEREUM.rpcOptions(""))
        assertEquals(Chain.ETHEREUM.rpcEndpoints, Chain.ETHEREUM.rpcOptions("   "))
    }
}
