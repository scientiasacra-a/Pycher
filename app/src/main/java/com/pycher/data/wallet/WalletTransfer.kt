package com.pycher.data.wallet

import org.web3j.crypto.Credentials
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName.LATEST
import org.web3j.protocol.core.Response
import org.web3j.utils.Convert
import java.math.BigDecimal
import java.math.BigInteger

/** ETH balance of [addr] (in ether). */
fun balanceEth(web3: Web3j, addr: String): BigDecimal =
    Convert.fromWei(web3.ethGetBalance(addr, LATEST).send().checked().balance.toBigDecimal(), Convert.Unit.ETHER)

/** Throw a [Response]'s JSON-RPC error (with its message) instead of returning a bad payload; returns the same
 *  response so a read can chain straight into `.send().checked().transactionCount` etc. Shared across the wallet. */
internal fun <T : Response<*>> T.checked(): T = also { check(!it.hasError()) { it.error.message } }

/** Locally sign a legacy (EIP-155) tx from already-fetched fields; returns the raw signed bytes. Signing is
 *  pure + local — split from the broadcast so the speed-critical mint (and the nonce-serialized transfer) can sign
 *  ONCE and then send the SAME bytes via the primary RPC with sequential fallback (see [SeaDropMinter]). */
fun signLegacyTx(
    credentials: Credentials,
    to: String,
    valueWei: BigInteger,
    data: String,
    nonce: BigInteger,
    gasPrice: BigInteger,
    gasLimit: BigInteger,
    chainId: Long,
): ByteArray {
    val raw = RawTransaction.createTransaction(nonce, gasPrice, gasLimit, to, valueWei, data)
    return TransactionEncoder.signMessage(raw, chainId, credentials) // EIP-155 with chainId
}

/** Locally sign an EIP-1559 (type-2) tx; chainId is embedded in the tx, so signing takes no separate one. */
fun sign1559Tx(
    credentials: Credentials,
    to: String,
    valueWei: BigInteger,
    data: String,
    nonce: BigInteger,
    maxPriorityFeePerGas: BigInteger,
    maxFeePerGas: BigInteger,
    gasLimit: BigInteger,
    chainId: Long,
): ByteArray {
    val raw = RawTransaction.createTransaction(chainId, nonce, gasLimit, to, valueWei, data, maxPriorityFeePerGas, maxFeePerGas)
    return TransactionEncoder.signMessage(raw, credentials)
}
