package com.pycher.data.wallet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.BigInteger

private val APPROVE_GAS_FALLBACK = BigInteger.valueOf(70_000)
internal val ERC20_TRANSFER_GAS_FALLBACK: BigInteger = BigInteger.valueOf(120_000)
private fun disperseEtherGasFallback(n: Int) = BigInteger.valueOf(45_000L + 32_000L * n)
private fun disperseTokenGasFallback(n: Int) = BigInteger.valueOf(90_000L + 55_000L * n)

/** The Multisender engine: chain-specific fanout plus many-to-one consolidation over the shared transaction kernel. */
class Multisender(private val tx: TxEngine) {

    /** Fanout native ETH using Disperse on Ethereum/Base or direct transfers on Robinhood. */
    suspend fun disperseEth(from: String, chain: Chain, recipients: List<String>, amountsWei: List<BigInteger>): Result<MultisendOutcome> = withContext(Dispatchers.IO) {
        if (multisendTransport(chain) == MultisendTransport.DIRECT_TRANSFERS) {
            return@withContext directEthFanout(from, chain, recipients, amountsWei)
        }
        runCatching {
            val disperse = requireDisperse(chain)
            validateRecipients(recipients, amountsWei)
            val total = amountsWei.reduce(BigInteger::add)
            val data = disperseEtherCalldata(recipients, amountsWei)
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            val nkey = tx.nonceKey(chain.chainId, from)
            tx.nonceLock(chain.chainId, from).withLock {
                val nonce = tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from)
                val gasPrice = tx.transactionGasPrice(chain, tx.readGasPrice(clients))
                val gasLimit = tx.estimateGasOr(clients, from, disperse, total, data, disperseEtherGasFallback(recipients.size))
                require(total + gasPrice * gasLimit <= tx.readBalance(clients, from)) { "Insufficient ETH for total + gas" }
                val hash = tx.broadcastTx(from, chain, disperse, total, data, nonce, gasPrice, gasLimit, clients, nkey)
                MultisendOutcome(MultisendTransport.DISPERSE, listOf(hash))
            }
        }
    }

    /** Direct ETH fanout with per-recipient gas estimates. Direct fanout is not atomic; partial hashes are retained. */
    private suspend fun directEthFanout(from: String, chain: Chain, recipients: List<String>, amountsWei: List<BigInteger>): Result<MultisendOutcome> = runCatching {
        validateRecipients(recipients, amountsWei)
        val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
        val nkey = tx.nonceKey(chain.chainId, from)
        tx.nonceLock(chain.chainId, from).withLock {
            var nonce = tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from)
            val gasPrice = tx.transactionGasPrice(chain, tx.readGasPrice(clients))
            val gasLimits = recipients.mapIndexed { i, to -> tx.estimateGasOr(clients, from, to, amountsWei[i], "", GAS_LIMIT_TRANSFER) }
            val total = amountsWei.reduce(BigInteger::add)
            val gasTotal = gasLimits.fold(BigInteger.ZERO, BigInteger::add) * gasPrice
            require(total + gasTotal <= tx.readBalance(clients, from)) { "Insufficient ETH for total + gas" }
            val hashes = ArrayList<String>(recipients.size)
            var failure: String? = null
            recipients.indices.forEach { i ->
                if (failure != null) return@forEach
                runCatching {
                    hashes += tx.broadcastTx(from, chain, recipients[i], amountsWei[i], "", nonce, gasPrice, gasLimits[i], clients, nkey)
                    nonce += BigInteger.ONE
                }.onFailure { failure = it.message ?: "Recipient ${i + 1} failed." }
            }
            MultisendOutcome(MultisendTransport.DIRECT_TRANSFERS, hashes, failure)
        }
    }

    /** Fanout ERC-20 using Disperse on Ethereum/Base or direct transfer calls on Robinhood. */
    suspend fun disperseToken(from: String, chain: Chain, token: String, recipients: List<String>, amountsBase: List<BigInteger>): Result<MultisendOutcome> = withContext(Dispatchers.IO) {
        if (multisendTransport(chain) == MultisendTransport.DIRECT_TRANSFERS) {
            return@withContext directTokenFanout(from, chain, token, recipients, amountsBase)
        }
        runCatching {
            val disperse = requireDisperse(chain)
            validateRecipients(recipients, amountsBase)
            val total = amountsBase.reduce(BigInteger::add)
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            val nkey = tx.nonceKey(chain.chainId, from)
            tx.nonceLock(chain.chainId, from).withLock {
                require(tx.readUint(clients, token, erc20BalanceOfCalldata(from)) >= total) { "Insufficient token balance" }
                var nonce = tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from)
                val gasPrice = tx.transactionGasPrice(chain, tx.readGasPrice(clients))
                val allowance = tx.readUint(clients, token, erc20AllowanceCalldata(from, disperse))
                val needsApprove = allowance < total
                val resetFirst = needsApprove && allowance.signum() > 0
                val approveGas = if (needsApprove) tx.estimateGasOr(clients, from, token, BigInteger.ZERO, erc20ApproveCalldata(disperse, total), APPROVE_GAS_FALLBACK) else BigInteger.ZERO
                val disperseGas = disperseTokenGasFallback(recipients.size)
                val approveCount = if (resetFirst) 2 else if (needsApprove) 1 else 0
                require(gasPrice * (approveGas * BigInteger.valueOf(approveCount.toLong()) + disperseGas) <= tx.readBalance(clients, from)) { "Insufficient ETH for gas" }
                val hashes = ArrayList<String>(3)
                if (resetFirst) {
                    hashes += tx.broadcastTx(from, chain, token, BigInteger.ZERO, erc20ApproveCalldata(disperse, BigInteger.ZERO), nonce, gasPrice, approveGas, clients, nkey)
                    nonce += BigInteger.ONE
                }
                if (needsApprove) {
                    hashes += tx.broadcastTx(from, chain, token, BigInteger.ZERO, erc20ApproveCalldata(disperse, total), nonce, gasPrice, approveGas, clients, nkey)
                    nonce += BigInteger.ONE
                }
                hashes += tx.broadcastTx(from, chain, disperse, BigInteger.ZERO, disperseTokenSimpleCalldata(token, recipients, amountsBase), nonce, gasPrice, disperseGas, clients, nkey)
                MultisendOutcome(MultisendTransport.DISPERSE, hashes)
            }
        }
    }

    /** Direct ERC-20 fanout with per-recipient transfer estimates and partial outcome reporting. */
    private suspend fun directTokenFanout(from: String, chain: Chain, token: String, recipients: List<String>, amountsBase: List<BigInteger>): Result<MultisendOutcome> = runCatching {
        validateRecipients(recipients, amountsBase)
        val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
        val nkey = tx.nonceKey(chain.chainId, from)
        tx.nonceLock(chain.chainId, from).withLock {
            val total = amountsBase.reduce(BigInteger::add)
            require(tx.readUint(clients, token, erc20BalanceOfCalldata(from)) >= total) { "Insufficient token balance" }
            var nonce = tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from)
            val gasPrice = tx.transactionGasPrice(chain, tx.readGasPrice(clients))
            val data = recipients.indices.map { i -> erc20TransferCalldata(recipients[i], amountsBase[i]) }
            val gasLimits = data.map { tx.estimateGasOr(clients, from, token, BigInteger.ZERO, it, ERC20_TRANSFER_GAS_FALLBACK) }
            require(gasPrice * gasLimits.fold(BigInteger.ZERO, BigInteger::add) <= tx.readBalance(clients, from)) { "Insufficient ETH for gas" }
            val hashes = ArrayList<String>(recipients.size)
            var failure: String? = null
            recipients.indices.forEach { i ->
                if (failure != null) return@forEach
                runCatching {
                    hashes += tx.broadcastTx(from, chain, token, BigInteger.ZERO, data[i], nonce, gasPrice, gasLimits[i], clients, nkey)
                    nonce += BigInteger.ONE
                }.onFailure { failure = it.message ?: "Recipient ${i + 1} failed." }
            }
            MultisendOutcome(MultisendTransport.DIRECT_TRANSFERS, hashes, failure)
        }
    }

    suspend fun sendErc20(from: String, chain: Chain, token: String, to: String, amountBase: BigInteger): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val dest = requireValidAddress(to)
            require(amountBase.signum() > 0) { "Amount must be greater than zero" }
            val data = erc20TransferCalldata(dest, amountBase)
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            val nkey = tx.nonceKey(chain.chainId, from)
            tx.nonceLock(chain.chainId, from).withLock {
                require(tx.readUint(clients, token, erc20BalanceOfCalldata(from)) >= amountBase) { "Insufficient token balance" }
                val nonce = tx.effectiveNonce(tx.readPendingNonce(clients, from), chain.chainId, from)
                val gasPrice = tx.transactionGasPrice(chain, tx.readGasPrice(clients))
                val gasLimit = tx.estimateGasOr(clients, from, token, BigInteger.ZERO, data, ERC20_TRANSFER_GAS_FALLBACK)
                require(gasPrice * gasLimit <= tx.readBalance(clients, from)) { "Insufficient ETH for gas" }
                tx.broadcastTx(from, chain, token, BigInteger.ZERO, data, nonce, gasPrice, gasLimit, clients, nkey)
            }
        }
    }

    suspend fun erc20BalanceBase(from: String, chain: Chain, token: String): Result<BigInteger> = withContext(Dispatchers.IO) {
        runCatching { tx.readUint(tx.broadcastClientsFor(chain.rpcUrl, chain), token, erc20BalanceOfCalldata(from)) }
    }

    suspend fun sweepAmount(from: String, chain: Chain, token: Erc20Token?): Result<BigDecimal> =
        if (token == null) tx.maxSendableEth(from, chain)
        else erc20BalanceBase(from, chain, token.contract).map { BigDecimal(it).movePointLeft(token.decimals) }

    /** Estimate the full one-to-many gas bill, including every direct Robinhood transfer. */
    suspend fun estimateDisperseFeeWei(from: String, chain: Chain, token: String?, recipients: List<String>, amountsBase: List<BigInteger>): Result<BigInteger> = withContext(Dispatchers.IO) {
        runCatching {
            validateRecipients(recipients, amountsBase)
            val clients = tx.broadcastClientsFor(chain.rpcUrl, chain)
            if (multisendTransport(chain) == MultisendTransport.DIRECT_TRANSFERS) {
                // Direct fanout signs one transaction per recipient. Estimate each exact call, then price the sum;
                // one fixed 21k/fallback multiplied by N can understate contract-transfer gas and overstate plain ETH.
                val gasUnits = recipients.indices.fold(BigInteger.ZERO) { total, i ->
                    val gas = if (token == null) {
                        tx.estimateGasOr(clients, from, recipients[i], amountsBase[i], "", GAS_LIMIT_TRANSFER)
                    } else {
                        tx.estimateGasOr(clients, from, token, BigInteger.ZERO, erc20TransferCalldata(recipients[i], amountsBase[i]), ERC20_TRANSFER_GAS_FALLBACK)
                    }
                    total + gas
                }
                tx.expectedFeeWei(clients, chain, gasUnits)
            } else {
                val disperse = requireDisperse(chain)
                val total = amountsBase.reduce(BigInteger::add)
                val gasUnits = if (token == null) {
                    tx.estimateGasOr(clients, from, disperse, total, disperseEtherCalldata(recipients, amountsBase), disperseEtherGasFallback(recipients.size))
                } else {
                    val allowance = tx.readUint(clients, token, erc20AllowanceCalldata(from, disperse))
                    val approves = if (allowance >= total) 0 else if (allowance.signum() > 0) 2 else 1
                    val approveGas = if (approves > 0) tx.estimateGasOr(clients, from, token, BigInteger.ZERO, erc20ApproveCalldata(disperse, total), APPROVE_GAS_FALLBACK) else BigInteger.ZERO
                    approveGas * BigInteger.valueOf(approves.toLong()) + disperseTokenGasFallback(recipients.size)
                }
                tx.expectedFeeWei(clients, chain, gasUnits)
            }
        }
    }

    suspend fun estimateManyToOneFeeWei(count: Int, chain: Chain, token: String?): Result<BigInteger> = withContext(Dispatchers.IO) {
        runCatching {
            val perTx = if (token == null) GAS_LIMIT_TRANSFER else ERC20_TRANSFER_GAS_FALLBACK
            tx.expectedFeeWei(tx.broadcastClientsFor(chain.rpcUrl, chain), chain, perTx * BigInteger.valueOf(count.toLong()))
        }
    }

    private fun requireDisperse(chain: Chain): String = disperseAddressFor(chain) ?: error("Multisend isn't available on ${chain.displayName}.")

    private fun validateRecipients(recipients: List<String>, amounts: List<BigInteger>) {
        require(recipients.isNotEmpty()) { "Add at least one recipient" }
        require(recipients.size == amounts.size) { "recipients/amounts length mismatch" }
        recipients.forEach { r -> require(r == r.trim() && isValidRecipientAddress(r)) { "Invalid recipient address: $r" } }
        require(amounts.all { it.signum() > 0 }) { "Every amount must be greater than zero" }
    }
}
