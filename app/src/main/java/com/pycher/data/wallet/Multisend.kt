package com.pycher.data.wallet

import kotlinx.serialization.Serializable
import org.web3j.crypto.Keys
import java.math.BigInteger


/**
 * Pure ABI encoding for the Multisender — the disperse.app contract (one-signature ETH/token fan-out) plus the ERC-20
 * calls it needs. Hand-encoded (no web3j FunctionEncoder/TypeReference, which R8 strips in release — see TokenRegistry),
 * so every selector + word here is explicit and auditable. No I/O; the engine ([SeaDropMinter]) does the reads/sends.
 * disperse (Banteg) is deployed at the SAME deterministic address on Ethereum + Base; Robinhood is intentionally
 * excluded until its deployment is verified. The runtime dispatcher is byte-identical across Ethereum + Base
 * (only the trailing Solidity metadata differs). Verified on-chain before wiring it in.
 */
const val DISPERSE_ADDRESS = "0xD152f549545093347A162Dce210e7293f1452150"

// keccak256(sig)[:4] — verified against the on-chain contract's dispatcher.
private const val DISPERSE_ETHER = "e63d38ed"        // disperseEther(address[],uint256[])
private const val DISPERSE_TOKEN_SIMPLE = "51ba162c" // disperseTokenSimple(address,address[],uint256[])
private const val ERC20_TRANSFER = "a9059cbb"        // transfer(address,uint256)
private const val ERC20_APPROVE = "095ea7b3"         // approve(address,uint256)
private const val ERC20_ALLOWANCE = "dd62ed3e"       // allowance(address,address)
private const val ERC20_BALANCE_OF = "70a08231"      // balanceOf(address)

@Serializable
enum class MultisendTransport { DISPERSE, DIRECT_TRANSFERS }

data class MultisendOutcome(
    val transport: MultisendTransport,
    val hashes: List<String>,
    val failureReason: String? = null,
)

/** Select the chain's fanout transport once; callers must not duplicate chain branches. */
fun multisendTransport(chain: Chain): MultisendTransport = when (chain) {
    Chain.ETHEREUM, Chain.BASE -> MultisendTransport.DISPERSE
    Chain.ROBINHOOD -> MultisendTransport.DIRECT_TRANSFERS
}

fun supportsMultisend(chain: Chain): Boolean = true

/** Disperse is available on Ethereum + Base; Robinhood uses direct transfers instead. */
fun disperseAddressFor(chain: Chain): String? = when (chain) {
    Chain.ETHEREUM, Chain.BASE -> DISPERSE_ADDRESS
    Chain.ROBINHOOD -> null
}

// ── The canonical recipient rules ───────────────────────────────────────────────────────────────────────────────
// ONE definition of "a valid recipient address" and "a positive base-unit amount", used by BOTH the engine's
// require()-guards and the UI's row validation — so the UI can never greenlight a row the engine then rejects
// (which, for a single atomic disperse, would abort the WHOLE batch).

/** Exactly "0x" + 40 ASCII hex chars — a STRICT full-match, deliberately NOT WalletUtils.isValidAddress: web3j
 *  parses the body with BigInteger(s, 16), which quietly accepts a leading '+'/'-' sign and non-ASCII Unicode
 *  digits… and Numeric.hexStringToByteArray then encodes such a string into a DIFFERENT 20-byte address without
 *  throwing. A sign char slipping through here could sign a valid tx to the wrong address — so ASCII hex only. */
private val EVM_ADDRESS = Regex("0x[0-9a-fA-F]{40}")

/** Validate + clean [raw] as a recipient address or throw with a user-readable message: exactly 0x + 40 ASCII hex
 *  ([EVM_ADDRESS]) AND EIP-55 sane (all-lowercase, or a correct checksum). Returns the trimmed address. */
fun requireValidAddress(raw: String, label: String = "recipient"): String {
    val a = raw.trim()
    require(EVM_ADDRESS.matches(a)) { "Invalid $label address" }
    require(a == a.lowercase() || runCatching { Keys.toChecksumAddress(a) == a }.getOrDefault(false)) {
        "${label.replaceFirstChar { it.uppercase() }} address checksum is wrong"
    }
    return a
}

/** [requireValidAddress] as a predicate — the UI's row-validity check. */
fun isValidRecipientAddress(raw: String): Boolean = runCatching { requireValidAddress(raw) }.isSuccess

/** Parse a human decimal [amount] into POSITIVE base units (× 10^[decimals]); null on bad/empty/zero input (a
 *  sub-unit input encodes to 0 and is rejected the same way). */
fun toBaseUnits(amount: String, decimals: Int): BigInteger? =
    amount.toBigDecimalOrNull()?.movePointRight(decimals)?.toBigInteger()?.takeIf { it.signum() > 0 }

/** A 20-byte EVM address as a 32-byte ABI word (validated). */
private fun addressWord(addr: String): String {
    val hex = addr.removePrefix("0x").lowercase()
    require(hex.length == 40 && hex.all { it in "0123456789abcdef" }) { "Invalid EVM address: $addr" }
    return hex.padStart(64, '0')
}

/** A non-negative integer as a 32-byte ABI word. */
private fun uintWord(v: BigInteger): String {
    require(v.signum() >= 0) { "Negative value" }
    val hex = v.toString(16)
    require(hex.length <= 64) { "uint256 overflow" }
    return hex.padStart(64, '0')
}

/** ABI-encode a `T[]` array body (length word + one word per element) via [word]. */
private fun <T> encodeArray(items: List<T>, word: (T) -> String): String =
    uintWord(BigInteger.valueOf(items.size.toLong())) + items.joinToString("") { word(it) }

/**
 * `disperseEther(address[] recipients, uint256[] values)` calldata. The tx must carry value == sum(values); the
 * contract forwards each and refunds any surplus to the sender. [recipients] and [values] must be equal length.
 */
fun disperseEtherCalldata(recipients: List<String>, values: List<BigInteger>): String {
    require(recipients.size == values.size && recipients.isNotEmpty()) { "recipients/values length mismatch" }
    val recips = encodeArray(recipients, ::addressWord)
    val vals = encodeArray(values, ::uintWord)
    // Two dynamic args → two offset words in the head (0x40, then past the first array).
    val offRecipients = uintWord(BigInteger.valueOf(64))
    val offValues = uintWord(BigInteger.valueOf(64L + 32L * (1 + recipients.size)))
    return "0x$DISPERSE_ETHER$offRecipients$offValues$recips$vals"
}

/**
 * `disperseTokenSimple(address token, address[] recipients, uint256[] values)` calldata — the contract pulls each
 * value from the sender via transferFrom (the sender must have approved disperse for sum(values) first). Simpler +
 * cheaper than disperseToken for our N-recipient case.
 */
fun disperseTokenSimpleCalldata(token: String, recipients: List<String>, values: List<BigInteger>): String {
    require(recipients.size == values.size && recipients.isNotEmpty()) { "recipients/values length mismatch" }
    val recips = encodeArray(recipients, ::addressWord)
    val vals = encodeArray(values, ::uintWord)
    // Head: token (static) + two offsets. Offsets are measured from the start of the args (after the selector).
    val offRecipients = uintWord(BigInteger.valueOf(96))
    val offValues = uintWord(BigInteger.valueOf(96L + 32L * (1 + recipients.size)))
    return "0x$DISPERSE_TOKEN_SIMPLE${addressWord(token)}$offRecipients$offValues$recips$vals"
}

/** `transfer(address to, uint256 value)` calldata — a plain ERC-20 send (used for many-to-one token consolidation). */
fun erc20TransferCalldata(to: String, value: BigInteger): String =
    "0x$ERC20_TRANSFER${addressWord(to)}${uintWord(value)}"

/** `approve(address spender, uint256 value)` calldata — grant disperse the exact allowance for a token fan-out. */
fun erc20ApproveCalldata(spender: String, value: BigInteger): String =
    "0x$ERC20_APPROVE${addressWord(spender)}${uintWord(value)}"

/** `allowance(address owner, address spender)` call data — read how much [spender] may pull from [owner]. */
fun erc20AllowanceCalldata(owner: String, spender: String): String =
    "0x$ERC20_ALLOWANCE${addressWord(owner)}${addressWord(spender)}"

/** `balanceOf(address)` call data — the raw (base-unit) token balance of [owner]. */
fun erc20BalanceOfCalldata(owner: String): String =
    "0x$ERC20_BALANCE_OF${addressWord(owner)}"
