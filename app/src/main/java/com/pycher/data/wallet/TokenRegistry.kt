package com.pycher.data.wallet

import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import java.math.BigDecimal
import java.math.BigInteger

/** A curated ERC-20 the wallet can display a balance for. [coingeckoId] drives the USD price lookup;
 *  [colorArgb] is the round token-icon colour. */
data class Erc20Token(
    val symbol: String,
    val name: String,
    val contract: String,
    val decimals: Int,
    val coingeckoId: String,
    val colorArgb: Long,
) {
    /** True for a USER-ADDED token: custom tokens have no curated CoinGecko price id (both construction sites —
     *  [erc20Meta] and CustomTokenStore — leave it empty). Named here so the UI's remove affordance never has to
     *  decode that invariant from a blank string. */
    val isCustom: Boolean get() = coingeckoId.isEmpty()
}

/** One row in the portfolio: a token, its on-chain [amount], and live [usdValue] / [change24h] (both
 *  null when no price is available). [colorArgb] is the icon colour. */
data class TokenHolding(
    val symbol: String,
    val name: String,
    val amount: BigDecimal,
    val usdValue: BigDecimal?,
    val change24h: Double?,
    val colorArgb: Long,
)

/** The active wallet's holdings on one chain plus the aggregate USD figures the home shows. */
data class Portfolio(
    val holdings: List<TokenHolding>,
    val totalUsd: BigDecimal,
    val changeUsd: BigDecimal,
    val changePct: Double,
)

/** Icon colour for the native coin (ETH) row — kept in the registry alongside [erc20TokensFor] so every
 *  token colour has one home, instead of an inline literal in the repository. */
const val NATIVE_ETH_COLOR: Long = 0xFF627EEA

/**
 * Curated major ERC-20s per chain, shown when the wallet holds a non-zero balance. These are read-only
 * `balanceOf` lookups against well-known token contracts — a wrong/missing entry is harmless (it just
 * shows nothing or zero), never a fund risk. Not an exhaustive token list; auto-discovery would need an
 * indexer API.
 */
fun erc20TokensFor(chain: Chain): List<Erc20Token> = when (chain) {
    Chain.ETHEREUM -> listOf(
        Erc20Token("USDC", "USD Coin", "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48", 6, "usd-coin", 0xFF2775CA),
        Erc20Token("USDT", "Tether", "0xdAC17F958D2ee523a2206206994597C13D831ec7", 6, "tether", 0xFF26A17B),
        Erc20Token("DAI", "Dai", "0x6B175474E89094C44Da98b954EedeAC495271d0F", 18, "dai", 0xFFF5AC37),
        Erc20Token("WBTC", "Wrapped BTC", "0x2260FAC5E5542a773Aa44fBCfeDf7C193bc2C599", 8, "wrapped-bitcoin", 0xFFF7931A),
        Erc20Token("LINK", "Chainlink", "0x514910771AF9Ca656af840dff83E8264EcF986CA", 18, "chainlink", 0xFF2A5ADA),
    )
    Chain.BASE -> listOf(
        Erc20Token("USDC", "USD Coin", "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913", 6, "usd-coin", 0xFF2775CA),
    )
    Chain.ROBINHOOD -> emptyList()
}

/** Neutral icon colour for a user-added custom token (no curated colour). */
const val CUSTOM_TOKEN_COLOR: Long = 0xFF8A8A8A

private const val BALANCE_OF_SELECTOR = "0x70a08231" // keccak256("balanceOf(address)")[:4]
private const val SYMBOL_SELECTOR = "0x95d89b41"     // symbol()
private const val DECIMALS_SELECTOR = "0x313ce567"   // decimals()

/** A raw `eth_call` of a no-arg getter — returns the hex result, or null on any RPC/decode error. */
private fun ethCallHex(web3: Web3j, contract: String, selector: String): String? {
    val r = web3.ethCall(Transaction.createEthCallTransaction(null, contract, selector), DefaultBlockParameterName.LATEST).send()
    val hex = r.value
    return if (r.hasError() || hex.isNullOrBlank() || hex == "0x") null else hex
}

/** Decode an ERC-20 `symbol()` return — handles both the standard dynamic `string` and the legacy `bytes32`
 *  form (e.g. old MKR-style tokens). Null when it can't be read as text. */
private fun decodeErc20String(hex: String): String? {
    val body = hex.removePrefix("0x")
    fun bytesToText(h: String) = runCatching { String(h.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), Charsets.UTF_8) }.getOrNull()
    // clean() drops NUL right-padding (legacy bytes32) and any other control chars, then trims.
    fun clean(s: String?) = s?.filter { !it.isISOControl() }?.trim()?.takeIf { it.isNotEmpty() }
    // bytes32: exactly one word, right-padded with NULs.
    if (body.length <= 64) return clean(bytesToText(body))
    // dynamic string: [offset word][length word][data...]
    val len = runCatching { BigInteger(body.substring(64, 128), 16) }.getOrNull() ?: return null
    if (len < BigInteger.ONE || len > BigInteger.valueOf(64) || 128 + len.toInt() * 2 > body.length) return null
    return clean(bytesToText(body.substring(128, 128 + len.toInt() * 2)))
}

/**
 * Read a token's on-chain metadata (symbol + decimals) so a user can add an arbitrary ERC-20 by contract. Raw
 * eth_calls (R8-safe, like [erc20Balance]); returns null when the address isn't a readable ERC-20 (decimals()
 * reverts / out of range). The symbol falls back to a short address label if it can't be decoded.
 */
fun erc20Meta(web3: Web3j, contract: String): Erc20Token? {
    // Range-check the FULL BigInteger before narrowing — toInt() keeps only the low 32 bits, so a bogus uint256
    // whose low word lands in 0..36 must not slip past the guard and mis-scale amounts.
    val decBig = ethCallHex(web3, contract, DECIMALS_SELECTOR)
        ?.let { runCatching { BigInteger(it.removePrefix("0x"), 16) }.getOrNull() } ?: return null
    if (decBig < BigInteger.ZERO || decBig > BigInteger.valueOf(36)) return null
    val decimals = decBig.toInt()
    val symbol = ethCallHex(web3, contract, SYMBOL_SELECTOR)?.let { decodeErc20String(it) }
        ?: ("0x" + contract.removePrefix("0x").take(4).uppercase())
    return Erc20Token(symbol.take(12), symbol.take(24), contract, decimals, "", CUSTOM_TOKEN_COLOR)
}

/**
 * ERC-20 [token] balance of [wallet] via a raw `eth_call` to balanceOf. The call data is hand-encoded
 * (selector + the address left-padded to 32 bytes) and the single uint256 return is parsed directly —
 * deliberately AVOIDING web3j's reflective TypeReference/FunctionEncoder, which R8 strips in release
 * builds (crashing with "Missing type parameter."). Returns zero on any RPC/decode error so one bad
 * token can't fail the whole portfolio.
 */
fun erc20Balance(web3: Web3j, wallet: String, token: Erc20Token): BigDecimal {
    val arg = wallet.removePrefix("0x").lowercase().padStart(64, '0') // address -> 32-byte word
    val response = web3.ethCall(
        Transaction.createEthCallTransaction(wallet, token.contract, BALANCE_OF_SELECTOR + arg),
        DefaultBlockParameterName.LATEST,
    ).send()
    val hex = response.value
    if (response.hasError() || hex.isNullOrBlank() || hex == "0x") return BigDecimal.ZERO
    val raw = runCatching { BigInteger(hex.removePrefix("0x"), 16) }.getOrNull() ?: return BigDecimal.ZERO
    return BigDecimal(raw).movePointLeft(token.decimals)
}
