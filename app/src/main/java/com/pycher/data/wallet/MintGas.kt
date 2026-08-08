package com.pycher.data.wallet

import org.web3j.utils.Convert
import java.math.BigDecimal
import java.math.BigInteger

/**
 * How a mint sets gas.
 *  - [Simulate]: estimate the gas limit on-chain (eth_estimateGas — which also catches a would-be revert)
 *    and use the network's gas price. Safe, the default, but adds two read round-trips.
 *  - [Manual]: the user's own EIP-1559 gas (limit + max fee + priority), so the mint skips BOTH the estimate
 *    and the gas-price read — faster, and lets you outbid a gas war for an FCFS drop (at the cost of the
 *    revert pre-check, so a doomed mint spends gas on-chain).
 */
sealed interface MintGas {
    object Simulate : MintGas
    data class Manual(val gasLimit: BigInteger, val maxFeeWei: BigInteger, val maxPriorityWei: BigInteger) : MintGas

    companion object {
        /** Build a manual EIP-1559 spec from the user's inputs (gas limit in units, fees in gwei); null if any
         *  field is missing/non-positive or the priority fee exceeds the max fee. */
        fun manual(gasLimit: String, maxFeeGwei: String, priorityGwei: String): Manual? {
            val limit = gasLimit.trim().toBigIntegerOrNull()?.takeIf { it > BigInteger.ZERO } ?: return null
            val maxFee = gweiToWei(maxFeeGwei) ?: return null
            val priority = gweiToWei(priorityGwei) ?: return null
            if (priority > maxFee) return null
            return Manual(limit, maxFee, priority)
        }

        private fun gweiToWei(gwei: String): BigInteger? =
            gwei.trim().toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }
                ?.let { Convert.toWei(it, Convert.Unit.GWEI).toBigInteger() }
    }
}
