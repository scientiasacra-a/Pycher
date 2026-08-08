package com.pycher.data.wallet

/** A named JSON-RPC endpoint for a chain (the first in a chain's list is its default). A faster one helps
 *  win an FCFS mint. */
data class RpcEndpoint(val label: String, val url: String)

/**
 * Supported EVM chains. The SAME wallet address is used on every chain (they're all EVM) — only the
 * JSON-RPC endpoint, the EIP-155 [chainId] and the balance differ. Base and Robinhood are Ethereum L2s whose
 * native currency is also ETH. [rpcEndpoints] are the usable public RPCs (first = default); [rpcUrl] is that one.
 */
enum class Chain(
    val chainId: Long,
    val displayName: String,
    val symbol: String,
    val alchemySlug: String, // per-chain Alchemy host prefix: https://<slug>.g.alchemy.com/v2/<key>
    val rpcEndpoints: List<RpcEndpoint>,
) {
    ETHEREUM(1L, "Ethereum", "ETH", "eth-mainnet", listOf(
        RpcEndpoint("publicnode", "https://ethereum-rpc.publicnode.com"),
        RpcEndpoint("llamarpc", "https://eth.llamarpc.com"),
        RpcEndpoint("cloudflare", "https://cloudflare-eth.com"),
    )),
    BASE(8453L, "Base", "ETH", "base-mainnet", listOf(
        RpcEndpoint("base.org", "https://mainnet.base.org"),
        RpcEndpoint("publicnode", "https://base-rpc.publicnode.com"),
        RpcEndpoint("llamarpc", "https://base.llamarpc.com"),
    )),
    ROBINHOOD(4663L, "Robinhood", "ETH", "robinhood-mainnet", listOf(
        RpcEndpoint("Robinhood", "https://rpc.mainnet.chain.robinhood.com"),
    ));

    /** Official Robinhood sequencer submission endpoint. It is broadcast-only: it does not serve normal read methods. */
    val sequencerRpcUrl: String? get() = if (this == ROBINHOOD) "https://sequencer.mainnet.chain.robinhood.com" else null

    /** The default RPC endpoint URL — defined once here, as the first endpoint. */
    val rpcUrl: String get() = rpcEndpoints.first().url

    /** True for OP-stack L2s (Base), which charge an extra L1 data fee on top of L2 gas — the mint balance
     *  pre-check folds that in (see [SeaDropMinter]). */
    val isOpStack: Boolean get() = this == BASE

    /** For L1 (mainnet), the relay + block-builder endpoints that accept [eth_sendBundle]. Empty on chains
     *  without a public builder market. */
    val bundleBuilders: List<String> get() = if (this == ETHEREUM) listOf(
        "https://relay.flashbots.net",
        "https://rpc.beaverbuild.org",
        "https://rpc.titanbuilder.xyz",
        "https://rsync-builder.xyz",
        "https://rpc.quasar.win",
    ) else emptyList()

    /** True where an atomic Flashbots-style bundle can be submitted. */
    val supportsBundle: Boolean get() = bundleBuilders.isNotEmpty()

    /** Ethereum and Robinhood use EIP-1559 type-2 transactions; Base keeps legacy gas handling. */
    val usesEip1559: Boolean get() = this != BASE

    /** The user's private Alchemy RPC for this chain, built from their [apiKey]. */
    fun alchemyEndpoint(apiKey: String) = RpcEndpoint("Alchemy", "https://$alchemySlug.g.alchemy.com/v2/$apiKey")

    companion object {
        /** The persisted chain, defaulting to Ethereum for an unknown/missing name. */
        fun fromName(name: String?): Chain = entries.firstOrNull { it.name == name } ?: ETHEREUM
    }
}

/** RPC endpoints to offer for this chain. With an Alchemy key set, only Alchemy is used. */
fun Chain.rpcOptions(alchemyKey: String): List<RpcEndpoint> {
    val alchemy = alchemyKey.trim().takeIf { it.isNotBlank() }?.let { alchemyEndpoint(it) }
    return if (alchemy != null) listOf(alchemy) else rpcEndpoints
}

/** Map an OpenSea chain id ("ethereum" / "base" / "robinhood") to a supported [Chain]. */
fun chainFromOpenSea(name: String): Chain? = when (name.lowercase()) {
    "ethereum" -> Chain.ETHEREUM
    "base" -> Chain.BASE
    "robinhood" -> Chain.ROBINHOOD
    else -> null
}
