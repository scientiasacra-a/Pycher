package com.pycher.ui.multisend

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.data.wallet.Chain
import com.pycher.data.wallet.CustomTokenStore
import com.pycher.data.wallet.Erc20Token
import com.pycher.data.wallet.MintTask
import com.pycher.data.wallet.MintTaskRunner
import com.pycher.data.wallet.MultisendOutcome
import com.pycher.data.wallet.TaskKind
import com.pycher.data.wallet.WalletGroup
import com.pycher.data.wallet.WalletGroupStore
import com.pycher.data.wallet.WalletInfo
import com.pycher.data.wallet.WalletRepository
import com.pycher.data.wallet.disperseAddressFor
import com.pycher.data.wallet.erc20TokensFor
import com.pycher.data.wallet.isValidRecipientAddress
import com.pycher.data.wallet.multisendTransport
import com.pycher.data.wallet.supportsMultisend
import com.pycher.data.wallet.toBaseUnits

import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.UUID

enum class SendMode { ONE_TO_MANY, MANY_TO_ONE }

/** One recipient row of a one-to-many disperse: a destination [address] + a human [amount] string (asset units).
 *  [fromWallet] rows are the user's OWN wallets ticked in the checklist (their [id] IS the address, so toggling is
 *  idempotent); manual rows are typed external addresses with a UUID id. ONE list models both — every derived
 *  value (validity, totals, canSend) is a single expression over it. */
data class Recipient(
    val id: String = UUID.randomUUID().toString(),
    val address: String = "",
    val amount: String = "",
    val fromWallet: Boolean = false,
)

/** The confirm-dialog estimate: total gas [feeWei] and the total asset [totalSent] (both null while loading/on error). */
data class MultisendEstimate(val feeWei: BigInteger?, val totalSent: BigDecimal?, val symbol: String)

data class MultisendUiState(
    val mode: SendMode = SendMode.ONE_TO_MANY,
    val chain: Chain = Chain.BASE,
    val wallets: List<WalletInfo> = emptyList(),
    val groups: List<WalletGroup> = emptyList(),
    val tokens: List<Erc20Token> = emptyList(),
    /** Each wallet's balance of the currently-selected asset (address → amount), for the per-wallet labels. */
    val balances: Map<String, BigDecimal> = emptyMap(),
    /** null = native ETH; else the selected ERC-20. */
    val asset: Erc20Token? = null,
    // one-to-many. ONE recipient list: the user's own wallets ticked in the checklist (fromWallet) + manual rows.
    // The source is NEVER in it — setSource/toggle keep that eagerly, so no derived value needs to re-filter it.
    val source: String? = null,
    val recipients: List<Recipient> = emptyList(),
    val bulkAmount: String = "", // "set the same amount for every recipient" input
    // many-to-one
    val sources: Set<String> = emptySet(),
    val destination: String = "",
    val sweep: Boolean = true,          // sweep the full balance from each source (the common "consolidate" case)
    val amountEach: String = "",        // used when [sweep] is false
    // status
    val submitted: Boolean = false,     // fired the batch — the UI can close + point to Activity
    val error: String? = null,
) {
    val assetSymbol: String get() = asset?.symbol ?: "ETH"
    val assetDecimals: Int get() = asset?.decimals ?: 18

    // Validity = the ENGINE's canonical rules (Multisend.kt: isValidRecipientAddress / toBaseUnits) — the UI can
    // never call a row "valid" that the on-chain-safety checks then reject, which for a single atomic disperse
    // would abort the WHOLE batch. ONE definition, shared, so the two sides can't drift.
    private fun rowValid(r: Recipient) = isValidRecipientAddress(r.address) && toBaseUnits(r.amount, assetDecimals) != null
    /** A row the user has started but not finished — a half-typed manual row or a ticked wallet without an amount. */
    private fun rowPartial(r: Recipient) = (r.address.isNotBlank() || r.amount.isNotBlank()) && !rowValid(r)

    /** The checked amount for [addr]'s wallet row, or null when it isn't ticked (the checklist's model). */
    fun walletAmount(addr: String): String? = recipients.firstOrNull { it.fromWallet && it.id == addr }?.amount
    /** The manual (external-address) rows, in order. */
    val manualRecipients: List<Recipient> get() = recipients.filter { !it.fromWallet }

    /** Every selected recipient address (checked wallet + manual row with a valid address), ignoring amounts —
     *  the denominator for "send max" (which splits the balance before the amounts are filled). */
    val selectedRecipientAddresses: List<String> get() =
        recipients.map { it.address.trim() }.filter { isValidRecipientAddress(it) }

    /** The recipients that are fully valid (well-formed EIP-55 address + a positive base-unit amount). */
    val validRecipients: List<Recipient> get() = recipients.filter { rowValid(it) }

    /** One-to-many: the sum the source will send + the source's known balance of the asset. */
    val oneToManyTotal: BigDecimal get() = validRecipients.mapNotNull { it.amount.toBigDecimalOrNull() }.fold(BigDecimal.ZERO) { a, b -> a + b }
    val sourceBalance: BigDecimal? get() = source?.let { balances[it] }
    val overBalance: Boolean get() = mode == SendMode.ONE_TO_MANY && (sourceBalance?.let { oneToManyTotal > it } ?: false)

    val sendBlockReason: String? get() = when (mode) {
        SendMode.ONE_TO_MANY -> when {
            !supportsMultisend(chain) -> "One → Many is unavailable on ${chain.displayName}."
            source == null -> "Select a source wallet."
            validRecipients.isEmpty() -> "Select at least one recipient and enter a positive amount."
            recipients.any { rowPartial(it) } -> "Complete or remove every recipient row."
            overBalance -> "The total exceeds the source wallet balance."
            else -> null
        }
        SendMode.MANY_TO_ONE -> when {
            sources.isEmpty() -> "Select at least one source wallet."
            !isValidRecipientAddress(destination) -> "Enter a valid destination address."
            !sweep && toBaseUnits(amountEach, assetDecimals) == null -> "Enter a positive amount."
            else -> null
        }
    }

    val canSend: Boolean get() = sendBlockReason == null
}

/**
 * Backs the Multisender. ONE_TO_MANY fans out from one wallet in a single tx via the disperse contract (ETH) or
 * approve+disperse (token). MANY_TO_ONE consolidates from many wallets to one address — each source signs its own
 * transfer (different keys, so N txs, but one tap). Every leg is recorded in Activity and runs on [MintTaskRunner]
 * (foreground-service protected), so it finishes even if the screen closes.
 */
class MultisendViewModel(
    private val repository: WalletRepository,
    private val runner: MintTaskRunner,
    groupStore: WalletGroupStore,
    private val customTokenStore: CustomTokenStore,
) : ViewModel() {

    private val _ui = MutableStateFlow(MultisendUiState())
    val ui: StateFlow<MultisendUiState> = _ui.asStateFlow()
    private var tokenCollector: Job? = null
    private var balanceGeneration = 0L

    init {
        viewModelScope.launch {
            val chain = repository.activeChain()
            val wallets = repository.wallets()
            _ui.update { it.copy(chain = chain, wallets = wallets, source = repository.address()) }
            observeTokens(chain)
            loadBalances(chain, null)
        }
        groupStore.groups.onEach { g -> _ui.update { it.copy(groups = g) } }.launchIn(viewModelScope)
    }

    private fun observeTokens(chain: Chain) {
        tokenCollector?.cancel()
        _ui.update { it.copy(tokens = erc20TokensFor(chain), asset = null, balances = emptyMap()) }
        tokenCollector = customTokenStore.tokens(chain).onEach { custom ->
            _ui.update { current ->
                if (current.chain != chain) current
                else current.copy(tokens = (erc20TokensFor(chain) + custom).distinctBy { t -> t.contract.lowercase() })
            }
        }.launchIn(viewModelScope)
    }

    /** Add an ERC-20 by [contract]: read its symbol/decimals on-chain, persist it, and select it. */
    fun addCustomToken(contract: String) {
        val addr = contract.trim()
        if (!addr.matches(Regex("0x[0-9a-fA-F]{40}"))) { _ui.update { it.copy(error = "Invalid contract address") }; return }
        viewModelScope.launch {
            val chain = _ui.value.chain
            // If the address is already a known token (curated or added), select that canonical object rather than
            // re-reading and cloning it (keeps its symbol/colour and avoids a mismatched-casing selection).
            val known = _ui.value.tokens.firstOrNull { it.contract.equals(addr, ignoreCase = true) }
            val token = known ?: repository.readErc20Meta(chain, addr).getOrNull()
            if (token == null) { _ui.update { it.copy(error = "Couldn't read a token at that address") }; return@launch }
            customTokenStore.add(chain, token)
            setAsset(token)
        }
    }

    fun removeCustomToken(token: Erc20Token) {
        viewModelScope.launch {
            val chain = _ui.value.chain
            customTokenStore.remove(chain, token.contract)
            if (_ui.value.asset?.contract.equals(token.contract, ignoreCase = true)) setAsset(null)
        }
    }

    private fun loadBalances(chain: Chain = _ui.value.chain, token: Erc20Token? = _ui.value.asset) {
        val generation = ++balanceGeneration
        viewModelScope.launch {
            val wallets = _ui.value.wallets
            val map = coroutineScope {
                wallets.map { wallet -> async { wallet.address to repository.assetBalance(wallet.address, chain, token).getOrNull() } }.awaitAll()
            }.mapNotNull { (address, balance) -> balance?.let { address to it } }.toMap()
            _ui.update { current ->
                if (current.chain == chain && current.asset?.contract.equals(token?.contract, ignoreCase = true) && generation == balanceGeneration) {
                    current.copy(balances = map)
                } else current
            }
        }
    }

    fun setMode(m: SendMode) = _ui.update { it.copy(mode = m, error = null) }
    fun setAsset(t: Erc20Token?) {
        _ui.update { it.copy(asset = t, balances = emptyMap(), error = null) }
        loadBalances(_ui.value.chain, t)
    }
    fun setChain(chain: Chain) {
        if (chain == _ui.value.chain) return
        balanceGeneration++
        _ui.update { it.copy(chain = chain, tokens = erc20TokensFor(chain), asset = null, balances = emptyMap(), error = null) }
        observeTokens(chain)
        loadBalances(chain, null)
    }
    fun setSource(addr: String) = _ui.update { state ->
        state.copy(source = addr, recipients = state.recipients.filterNot { it.fromWallet && it.id.equals(addr, ignoreCase = true) })
    }
    fun setDestination(a: String) = _ui.update { it.copy(destination = a) }
    fun setSweep(on: Boolean) = _ui.update { it.copy(sweep = on) }
    fun setAmountEach(v: String) = _ui.update { it.copy(amountEach = v.decimalInput()) }

    /** Check/uncheck one of the user's own wallets as a recipient (a wallet row's id IS its address). */
    fun toggleWalletRecipient(addr: String) = _ui.update { s ->
        val existing = s.recipients.firstOrNull { it.fromWallet && it.id == addr }
        when {
            existing != null -> s.copy(recipients = s.recipients - existing)
            addr.equals(s.source, ignoreCase = true) -> s // the source can't be a recipient
            else -> s.copy(recipients = s.recipients + Recipient(id = addr, address = addr, fromWallet = true))
        }
    }

    /** Toggle a whole Category as recipients: if all its wallets (source excluded) are already checked, uncheck them;
     *  otherwise check the missing ones (existing amounts are kept). */
    fun toggleGroupRecipients(name: String) = _ui.update { s ->
        val members = s.groups.firstOrNull { it.name == name }?.members ?: return@update s
        val addrs = s.wallets.map { it.address }.filter { it in members && !it.equals(s.source, ignoreCase = true) }
        if (addrs.isEmpty()) return@update s
        val checked = s.recipients.filter { it.fromWallet }.map { it.id }.toSet()
        s.copy(
            recipients = if (addrs.all { it in checked }) s.recipients.filterNot { it.fromWallet && it.id in addrs.toSet() }
            else s.recipients + addrs.filter { it !in checked }.map { Recipient(id = it, address = it, fromWallet = true) },
        )
    }

    fun setBulkAmount(v: String) = _ui.update { it.copy(bulkAmount = v.decimalInput()) }

    /** Fill "Amount for all" with the largest EQUAL amount the source can send to every selected recipient — the
     *  balance split N ways (minus the disperse gas for ETH) — and apply it to all. Needs the balance loaded and at
     *  least one recipient selected; otherwise a no-op. */
    fun sendMaxForAll() {
        viewModelScope.launch {
            val s = _ui.value
            val from = s.source ?: return@launch
            val addresses = s.selectedRecipientAddresses
            val n = addresses.size
            val balance = s.balances[from] ?: return@launch
            if (n == 0) return@launch
            val token = s.asset
            val per = if (token == null) {
                val balWei = balance.movePointRight(18).toBigInteger()
                val feeWei = repository.multisend.estimateDisperseFeeWei(from, s.chain, null, addresses, List(n) { BigInteger.ONE }).getOrNull() ?: BigInteger.ZERO
                BigDecimal((balWei - feeWei).max(BigInteger.ZERO)).movePointLeft(18).divide(BigDecimal(n), 18, RoundingMode.DOWN)
            } else {
                balance.divide(BigDecimal(n), token.decimals, RoundingMode.DOWN)
            }
            val perStr = if (per.signum() <= 0) "0" else per.stripTrailingZeros().toPlainString()
            _ui.update { it.copy(bulkAmount = perStr) }
            applyBulkAmount()
        }
    }

    /** Set EVERY recipient (checked wallet + manual row) to [bulkAmount] at once — no editing them one by one. */
    fun applyBulkAmount() = _ui.update { s -> s.copy(recipients = s.recipients.map { it.copy(amount = s.bulkAmount) }) }

    fun addManual() = _ui.update { it.copy(recipients = it.recipients + Recipient()) }
    /** Edit one recipient row (wallet rows only ever change amount; their id is the address). */
    fun updateRecipient(id: String, address: String? = null, amount: String? = null) = _ui.update { s ->
        s.copy(recipients = s.recipients.map { r ->
            if (r.id != id) r else r.copy(address = address ?: r.address, amount = amount?.decimalInput() ?: r.amount)
        })
    }
    fun removeRecipient(id: String) = _ui.update { s -> s.copy(recipients = s.recipients.filterNot { it.id == id }) }

    fun toggleSource(addr: String) = _ui.update { s ->
        s.copy(sources = if (addr in s.sources) s.sources - addr else s.sources + addr)
    }
    fun selectGroup(name: String) = _ui.update { s ->
        val members = s.groups.firstOrNull { it.name == name }?.members ?: return@update s
        s.copy(sources = s.wallets.filter { it.address in members }.map { it.address }.toSet())
    }

    /** Fire the batch. Records each leg + hands it to the runner (which broadcasts on the app scope). The confirm +
     *  biometric gate happen in the UI before this is called. */
    fun submit() {
        val s = _ui.value
        if (!s.canSend) return
        when (s.mode) {
            SendMode.ONE_TO_MANY -> submitOneToMany(s)
            SendMode.MANY_TO_ONE -> submitManyToOne(s)
        }
        _ui.update { it.copy(submitted = true) }
    }

    private fun submitOneToMany(s: MultisendUiState) {
        val from = s.source ?: return
        val recips = s.validRecipients
        val addresses = recips.map { it.address.trim() }
        val amountsBase = recips.map { toBase(it.amount, s.assetDecimals) }
        val totalHuman = s.oneToManyTotal.stripTrailingZeros().toPlainString()
        val token = s.asset
        val task = MintTask(
            id = UUID.randomUUID().toString(),
            name = "${if (multisendTransport(s.chain) == com.pycher.data.wallet.MultisendTransport.DIRECT_TRANSFERS) "Direct fanout" else "Disperse"} ${s.assetSymbol} → ${recips.size}",
            link = "",
            contract = disperseAddressFor(s.chain).orEmpty(),
            chainName = s.chain.displayName,
            amount = totalHuman,
            walletAddress = from,
            createdAt = System.currentTimeMillis(),
            kind = TaskKind.MULTISEND,
            transport = multisendTransport(s.chain),
            unit = s.assetSymbol,
        )
        runner.runRecordedMultisend(task) {
            if (token == null) repository.multisend.disperseEth(from, s.chain, addresses, amountsBase)
            else repository.multisend.disperseToken(from, s.chain, token.contract, addresses, amountsBase)
        }
    }

    private fun submitManyToOne(s: MultisendUiState) {
        val dest = s.destination.trim()
        val token = s.asset
        val createdAt = System.currentTimeMillis()
        s.sources.forEach { source ->
            val task = MintTask(
                id = UUID.randomUUID().toString(),
                name = if (token == null) "Send ETH" else "Send ${token.symbol}",
                link = "",
                contract = dest, // the recipient (a real SEND row)
                chainName = s.chain.displayName,
                amount = if (s.sweep) "Max" else s.amountEach, // the exact swept amount is resolved in the action
                walletAddress = source,
                createdAt = createdAt,
                kind = TaskKind.SEND,
                unit = s.assetSymbol,
            )
            runner.runRecorded(task) {
                // "What does a sweep send?" has ONE answer — [Multisender.sweepAmount] — shared with the confirm
                // dialog's estimate, so the shown total and the sent amount can't drift.
                val amt = if (s.sweep) {
                    val r = repository.multisend.sweepAmount(source, s.chain, token)
                    r.getOrNull() ?: return@runRecorded Result.failure(r.exceptionOrNull() ?: IllegalStateException("Balance read failed"))
                } else s.amountEach.toBigDecimalOrNull() ?: return@runRecorded Result.failure(IllegalArgumentException("Bad amount"))
                if (token == null) {
                    repository.send(source, s.chain, dest, amt)
                } else {
                    val base = amt.movePointRight(token.decimals).toBigInteger()
                    if (base.signum() <= 0) return@runRecorded Result.failure(IllegalStateException("Nothing to send from this wallet"))
                    repository.multisend.sendErc20(source, s.chain, token.contract, dest, base)
                }
            }
        }
    }

    /** Best-effort total gas fee (wei) for the current config, for the confirm dialog. null while loading / on failure. */
    suspend fun estimate(): MultisendEstimate = coroutineScope {
        val s = _ui.value
        val feeJob = async { feeWei(s) }
        val totalJob = async { totalSent(s) }
        MultisendEstimate(feeJob.await(), totalJob.await(), s.assetSymbol)
    }

    private suspend fun feeWei(s: MultisendUiState): BigInteger? = when (s.mode) {
        SendMode.ONE_TO_MANY -> {
            val from = s.source ?: return null
            val recips = s.validRecipients
            if (recips.isEmpty()) null
            else repository.multisend.estimateDisperseFeeWei(from, s.chain, s.asset?.contract, recips.map { it.address.trim() }, recips.map { toBase(it.amount, s.assetDecimals) }).getOrNull()
        }
        SendMode.MANY_TO_ONE ->
            if (s.sources.isEmpty()) null
            else repository.multisend.estimateManyToOneFeeWei(s.sources.size, s.chain, s.asset?.contract).getOrNull()
    }

    /** The total asset amount the batch sends — exact for explicit amounts; for a many-to-one SWEEP it reads each
     *  source's live [Multisender.sweepAmount] (the SAME value the submit sends) and sums them (approximate —
     *  a balance can move before the tx lands). */
    private suspend fun totalSent(s: MultisendUiState): BigDecimal? {
        return when (s.mode) {
            SendMode.ONE_TO_MANY -> s.oneToManyTotal
            SendMode.MANY_TO_ONE -> {
                if (s.sources.isEmpty()) return null
                if (!s.sweep) return (s.amountEach.toBigDecimalOrNull() ?: return null).multiply(BigDecimal(s.sources.size))
                coroutineScope {
                    s.sources.map { src -> async { repository.multisend.sweepAmount(src, s.chain, s.asset).getOrNull() } }
                        .awaitAll().filterNotNull().fold(BigDecimal.ZERO) { a, b -> a + b }
                }
            }
        }
    }

    /** Human decimal amount → base units via the canonical [toBaseUnits]; 0 on a bad/empty/zero input. */
    private fun toBase(amount: String, decimals: Int): BigInteger = toBaseUnits(amount, decimals) ?: BigInteger.ZERO

    /** Sanitize a numeric input to digits + a single decimal point. */
    private fun String.decimalInput(): String {
        var dot = false
        return buildString { for (c in this@decimalInput) if (c.isDigit()) append(c) else if (c == '.' && !dot) { append(c); dot = true } }.take(24)
    }
}
