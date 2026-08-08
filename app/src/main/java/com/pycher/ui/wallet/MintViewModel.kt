package com.pycher.ui.wallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.data.wallet.ArmedTx
import com.pycher.data.wallet.Chain
import com.pycher.data.wallet.ClockSync
import com.pycher.data.wallet.MintGas
import com.pycher.data.wallet.MintRequest
import com.pycher.data.wallet.MintTarget
import com.pycher.data.wallet.MintTask
import com.pycher.data.wallet.MintTaskRunner
import com.pycher.data.wallet.PublicDrop
import com.pycher.data.wallet.RpcEndpoint
import com.pycher.data.wallet.WalletGroup
import com.pycher.data.wallet.WalletGroupStore
import com.pycher.data.wallet.WalletInfo
import com.pycher.data.wallet.WalletRepository
import com.pycher.data.wallet.firstEligibleTs
import com.pycher.data.wallet.rpcOptions
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Drives the Mint screen end-to-end: resolves the pasted [link] to an on-chain [target] (contract + chain)
 * via the OpenSea API, reads the SeaDrop [drop] config, and runs the mint. The wallet/RPC the user picks
 * and the quantity ([amount]) feed the tx; the price is read-only (it comes from [drop], not the user).
 */
data class MintUiState(
    val link: String = "",
    val isResolving: Boolean = false,
    val target: MintTarget? = null,
    val error: String? = null,
    val wallets: List<WalletInfo> = emptyList(),
    /** The user's wallet groups (Categories) — the picker offers each as a one-tap selection. */
    val groups: List<WalletGroup> = emptyList(),
    /** The wallets this mint fires from: a present KEY = selected; its VALUE = that wallet's own NFT-amount override,
     *  or null = follow the form [amount]. One map instead of a parallel Set+Map, so an override can't outlive its
     *  selection. */
    val walletSelection: Map<String, String?> = emptyMap(),
    val selectedRpc: String? = null,
    /** "Action" toggle: after each wallet's mint succeeds, auto-forward the minted NFTs to [actionDest]. */
    val action: Boolean = false,
    /** The wallet the Action forward sends the minted NFTs to (an address from the user's wallets). */
    val actionDest: String? = null,
    val amount: String = "1",
    val drop: PublicDrop? = null,
    val allowed: String? = null, // resolve-time SeaDrop fee recipient (passed to the mint so it skips that eth_call)
    val storeUnavailable: Boolean = false,
    /** Gas mode: true = Simulate (estimate + network price); false = Manual EIP-1559 from the fields below. */
    val simulate: Boolean = true,
    /** BUNDLE send mode (Ethereum only): every selected wallet is minted as ONE atomic Flashbots bundle — they land
     *  together in a single block, or none at all (private to the Flashbots relay + big builders, re-fired each block
     *  until it lands). Defaults ON when the resolved chain supports it (see [MintViewModel.resolveNow]); ignored on Base. */
    val bundle: Boolean = false,
    val gasLimit: String = "",
    val maxFee: String = "",
    val priority: String = "",
    /** The user's Alchemy API key (from Settings); when set, an "Alchemy" RPC heads [rpcOptions]. */
    val alchemyKey: String = "",
    /** SNIPE (auto-fire at open) tunables. [arrivalBiasMs] = ms AFTER the 2s-grid open to aim the tx's arrival
     *  (never before — a floor is enforced in the scheduler). [oneWayLatencyMs] blank = use the measured RTT/2. */
    val arrivalBiasMs: Long = 200,
    val oneWayLatencyMs: String = "",
) {
    /** RPC endpoints to offer for the resolved chain — Alchemy first when a key is set, then the public list. */
    fun rpcOptions(): List<RpcEndpoint> = target?.chain?.rpcOptions(alchemyKey).orEmpty()

    /** Whether this mint goes out as an atomic Flashbots bundle: the Bundle toggle AND chain support (Ethereum only).
     *  The single truth both mint paths and the confirm dialog read, so nothing re-derives `bundle && supportsBundle`. */
    val effectiveBundle: Boolean get() = bundle && target?.chain?.supportsBundle == true

    /** The parsed mint quantity, or 0 when [amount] isn't a positive whole number. */
    val quantity: Int get() = amount.toIntOrNull()?.takeIf { it > 0 } ?: 0

    /** The addresses this mint fires from (the selection map's keys) — the rest of the screen reads this. */
    val selectedWalletAddresses: Set<String> get() = walletSelection.keys

    /** The NFT-amount string for [address]: its own override if set, else the form default [amount]. */
    fun amountFor(address: String): String = walletSelection[address] ?: amount

    /** The effective mint quantity for [address] (override or form default); 0 when not a positive int. */
    fun quantityFor(address: String): Int = amountFor(address).toIntOrNull()?.takeIf { it > 0 } ?: 0

    /** Total NFTs across all selected wallets (sum of each wallet's effective quantity). */
    val totalNfts: Int get() = selectedWalletAddresses.sumOf { quantityFor(it) }

    /** The resolved drop's TRUE 2s-grid open time (unix seconds), or 0 if there's no future-dated drop. The ONE
     *  source of the open instant — the countdown display and the snipe scheduler both read this, so what's shown and
     *  what fires can never drift. [gridOdd] comes from the live chain clock. */
    fun eligibleOpenTs(gridOdd: Boolean): Long =
        drop?.startTime?.takeIf { it > 0L }?.let { firstEligibleTs(it, gridOdd) } ?: 0L

    /** The gas the mint will use: [MintGas.Simulate], or Manual EIP-1559 from the fields — null when Manual
     *  inputs are missing/invalid, which also blocks [canMint]. */
    val mintGas: MintGas? get() = if (simulate) MintGas.Simulate else MintGas.manual(gasLimit, maxFee, priority)

    /** The single source of truth for "may this mint proceed": every input is present, the quantity is within
     *  the on-chain per-wallet cap (an empty `1..0` range when [drop] is unresolved makes this false), the task
     *  store can record the mint ([storeUnavailable] is false), and the gas is valid ([mintGas] non-null). The
     *  screen gates its button on this and [saveAndMint] re-asserts it before any broadcast. */
    val canMint: Boolean get() = target != null && selectedWalletAddresses.isNotEmpty() && selectedRpc != null &&
        selectedWalletAddresses.all { quantityFor(it) in 1..(drop?.maxPerWallet ?: 0) } && !storeUnavailable && mintGas != null &&
        // A drop that restricts fee recipients MUST have its allowed recipient loaded, or the mint is doomed at
        // tx-assembly (seaDropMintCall throws). Gate on it so we never fire a restricted mint with allowed=null.
        !(drop?.restrictFeeRecipients == true && allowed == null) &&
        // If Action (auto-forward) is on, a valid destination wallet must be chosen before minting.
        actionReady

    /** With Action off this is trivially true; with it on, a destination address must be set + well-formed. */
    val actionReady: Boolean get() = !action || actionDest?.matches(Regex("0x[0-9a-fA-F]{40}")) == true
}

class MintViewModel(
    private val repository: WalletRepository,
    private val runner: MintTaskRunner,
    groupStore: WalletGroupStore,
) : ViewModel() {

    private val _ui = MutableStateFlow(MintUiState())
    val ui: StateFlow<MintUiState> = _ui.asStateFlow()
    private var resolveJob: Job? = null
    private var resolveSeq = 0 // monotonic token: a newer link invalidates an in-flight resolve
    private var armedJobs: Map<String, Deferred<Result<ArmedTx>>> = emptyMap() // per-wallet pre-signed txs while the confirm dialog is open
    private var clockHeld = false // this screen holds one ChainClock consumer (for the countdown) until onCleared

    init {
        viewModelScope.launch {
            val addr = repository.address()
            _ui.update { it.copy(wallets = repository.wallets(), walletSelection = addr?.let { a -> mapOf(a to null) } ?: emptyMap()) }
            addr?.let { repository.prewarmCredentials(it) } // derive the signing key now, off the mint critical path
        }
        viewModelScope.launch { _ui.update { it.copy(alchemyKey = repository.alchemyApiKey().orEmpty()) } }
        // Wallet groups (Categories) feed the picker's one-tap group chips; collected live so edits show up.
        groupStore.groups.onEach { g -> _ui.update { it.copy(groups = g) } }.launchIn(viewModelScope)
        // If saved tasks can't be written (an undecodable store), disable minting so we never spend untracked.
        runner.quarantined.onEach { q -> _ui.update { it.copy(storeUnavailable = q) } }.launchIn(viewModelScope)
    }

    override fun onCleared() {
        // Drop this screen's chain-clock consumer; a pending snipe holds its own, so the poll keeps running only
        // while something still needs it.
        if (clockHeld) { runner.chainClock.release(); clockHeld = false }
        super.onCleared()
    }

    /** Toggle [address] in the multi-select set of wallets the mint fires from — each signs its OWN tx and mints in
     *  parallel under its own per-address nonce lock. Pre-derive a newly-checked wallet's key off the mint path. */
    fun toggleWallet(address: String) {
        val adding = address !in _ui.value.walletSelection
        // Adding = select with no override (follows the form); removing drops the key AND its override in one step.
        _ui.update { s -> s.copy(walletSelection = if (adding) s.walletSelection + (address to null) else s.walletSelection - address) }
        if (adding) viewModelScope.launch { repository.prewarmCredentials(address) }
    }

    /** Select or clear ALL wallets at once (the checklist's "Select all" / "Clear all"). Select-all preserves any
     *  existing per-wallet overrides; clear drops everything. Pre-derives keys for a select-all off the mint path. */
    fun setAllWallets(select: Boolean) {
        _ui.update { s ->
            s.copy(walletSelection = if (select) s.wallets.associate { it.address to s.walletSelection[it.address] } else emptyMap())
        }
        if (select) viewModelScope.launch { _ui.value.selectedWalletAddresses.forEach { repository.prewarmCredentials(it) } }
    }

    /** Replace the selection with the wallets of the group named [name] (a Categories one-tap pick). Only members
     *  that still exist as wallets count; overrides of wallets that stay selected are preserved. Pre-derives the
     *  group's keys off the mint path, same as select-all. */
    fun selectGroup(name: String) {
        _ui.update { s ->
            val members = s.groups.firstOrNull { it.name == name }?.members ?: return@update s
            s.copy(walletSelection = s.wallets.filter { it.address in members }.associate { it.address to s.walletSelection[it.address] })
        }
        viewModelScope.launch { _ui.value.selectedWalletAddresses.forEach { repository.prewarmCredentials(it) } }
    }

    /** Set [address]'s OWN NFT amount, overriding the form default for that wallet only (digits, max 4). */
    fun setWalletAmount(address: String, value: String) {
        _ui.update { it.copy(walletSelection = it.walletSelection + (address to value.filter { c -> c.isDigit() }.take(4))) }
    }

    /** The RPC endpoint the mint will use (a faster one helps the FCFS race). Pre-warm its connection now. */
    fun setRpc(url: String) {
        val chain = _ui.value.target?.chain
        _ui.update { it.copy(selectedRpc = url) }
        prewarm(url, chain)
    }

    /** Open the selected RPC and Robinhood sequencer socket before signing/broadcast. */
    private fun prewarm(rpcUrl: String, chain: Chain? = _ui.value.target?.chain) {
        viewModelScope.launch { repository.prewarmRpc(rpcUrl, chain) }
    }

    /** Live chain-clock sync (Base sequencer time vs the monotonic clock) — drives the snipe countdown + the
     *  clock-confidence chip. Null until the first sample lands. */
    val clockSync: StateFlow<ClockSync?> get() = runner.chainClock.sync

    /** ms AFTER the 2s-grid open to aim the snipe tx's arrival (the scheduler floors it so it's never early). */
    fun setArrivalBias(ms: Long) = _ui.update { it.copy(arrivalBiasMs = ms.coerceIn(0, 5000)) }

    /** Pin the one-way RPC latency (ms) for the snipe, or blank to use the measured RTT/2. */
    fun setOneWayLatency(value: String) = _ui.update { it.copy(oneWayLatencyMs = value.filter { c -> c.isDigit() }.take(5)) }

    /**
     * SCHEDULE an auto-fire (snipe) per selected wallet: broadcast the instant the drop opens (firstEligibleTs), off
     * the app scope so it fires even if the screen closes. MANUAL gas pre-signs now for the fastest fire; SIMULATE
     * can't pre-sign (its eth_estimateGas reverts NotActive before open) so it skips the arm and estimates + signs at
     * fire time, once the drop is open — a bit slower but no manual gas needed. No-op if inputs are missing.
     */
    fun startSnipe() {
        val s = _ui.value
        val reqs = mintRequests()
        val drop = s.drop ?: return // for the stable snipe id (its startTime is grid-independent)
        val name = s.target?.name ?: return
        if (reqs.isEmpty()) return
        // ONE open-time source, shared with the countdown (see [MintUiState.eligibleOpenTs]) — the shown open and the
        // fired open can never drift. gridOdd from the live chain clock (default odd = Base mainnet).
        val firstEligible = s.eligibleOpenTs(clockSync.value?.gridOdd ?: true)
        if (firstEligible <= 0L) return
        val oneWay = s.oneWayLatencyMs.toLongOrNull()
        val createdAt = System.currentTimeMillis()
        val actionDest = if (s.action) s.actionDest else null
        val tasks = reqs.map { req ->
            MintTask(
                // STABLE id per (wallet, drop, open) so a double-tap can't schedule two snipes — the runner dedups
                // by task id (a fresh UUID would slip past that guard).
                id = "snipe-${req.from}-${req.nftContract}-${drop.startTime}",
                name = name,
                link = s.link,
                contract = req.nftContract,
                chainName = req.chain.displayName,
                amount = req.quantity.toString(),
                walletAddress = req.from,
                createdAt = createdAt,
                openAtMs = firstEligible * 1000L, // drives the Activity countdown while this snipe is Pending
            )
        }
        if (bundleMode()) {
            // BUNDLE snipe: at open, submit ALL wallets as one atomic bundle and re-fire each block until it lands.
            runner.runBundleSnipe(tasks, reqs, firstEligible, s.arrivalBiasMs, oneWay, actionDest)
        } else {
            reqs.forEachIndexed { i, req ->
                // Only Manual gas can be armed (pre-signed) pre-open; Simulate builds at fire time (drop open by then).
                val armed = if (s.simulate) null else runner.arm(req)
                runner.runSnipe(tasks[i], req, armed, firstEligible, s.arrivalBiasMs, oneWay, actionDest)
            }
        }
    }

    /** How many NFTs to mint (whole number). */
    fun setAmount(value: String) = _ui.update { it.copy(amount = value.filter { c -> c.isDigit() }.take(4)) }

    /** Gas mode: ON = Simulate (estimate + network price); OFF = Manual EIP-1559 (the GAS fields below). */
    fun setSimulate(on: Boolean) = _ui.update { it.copy(simulate = on) }

    /** Action toggle: auto-forward the minted NFTs to another wallet once each mint succeeds. Turning it off
     *  clears the destination so a stale pick can't leak back if it's toggled on again. */
    fun setAction(on: Boolean) = _ui.update { it.copy(action = on, actionDest = if (on) it.actionDest else null) }

    /** The wallet the Action forward sends to (an address from the user's own wallets). */
    fun setActionDest(address: String?) = _ui.update { it.copy(actionDest = address) }

    /** BUNDLE send mode (Ethereum only): all selected wallets go as one atomic Flashbots bundle. Ignored on Base
     *  ([mintRequests] / the UI gate it on [Chain.supportsBundle]). */
    fun setBundle(on: Boolean) = _ui.update { it.copy(bundle = on) }

    fun setGasLimit(value: String) = _ui.update { it.copy(gasLimit = value.filter { c -> c.isDigit() }.take(8)) }
    fun setMaxFee(value: String) = _ui.update { it.copy(maxFee = value.gweiInput()) }
    fun setPriority(value: String) = _ui.update { it.copy(priority = value.gweiInput()) }

    /** Sanitize a gwei input to digits + a single decimal point (fractional gwei is allowed). */
    private fun String.gweiInput(): String {
        var seenDot = false
        return buildString {
            for (c in this@gweiInput) {
                if (c.isDigit()) append(c) else if (c == '.' && !seenDot) { append(c); seenDot = true }
            }
        }.take(12)
    }

    /** One mint request per selected wallet (same target/drop/rpc/quantity/gas, different signer), or empty if
     *  anything required is missing (mirrors [MintUiState.canMint]). Built once and used for BOTH the arm and the
     *  run so a pre-signed tx can never describe a different spend. */
    /** Best-effort TOTAL mint gas fee (wei) across all selected wallets for the confirm dialog, or null while it
     *  loads / on failure — the dialog shows "estimating…" and never blocks the mint. Estimates one representative
     *  wallet and scales by the wallet count (all mint the same call), so it's one on-chain read, not N. */
    suspend fun estimateMintFeeWei(): java.math.BigInteger? {
        val reqs = mintRequests()
        val first = reqs.firstOrNull() ?: return null
        val perWallet = repository.estimateMintFee(first).getOrNull() ?: return null
        return perWallet.multiply(java.math.BigInteger.valueOf(reqs.size.toLong()))
    }

    private fun mintRequests(): List<MintRequest> {
        val s = _ui.value
        if (!s.canMint) return emptyList() // canonical gate — also re-asserts the per-wallet cap before any broadcast
        val target = s.target ?: return emptyList()
        val drop = s.drop ?: return emptyList()
        val rpc = s.selectedRpc ?: return emptyList()
        val gas = s.mintGas ?: return emptyList()
        return s.selectedWalletAddresses.map { wallet ->
            MintRequest(wallet, rpc, target.chain, target.contract, s.quantityFor(wallet), drop, s.allowed, gas)
        }
    }

    /** True when the mint should go out as one atomic Flashbots bundle (the single source both mint paths branch on). */
    private fun bundleMode(): Boolean = _ui.value.effectiveBundle

    /** Pre-build + sign the tx the instant the confirm dialog opens (off the tap-to-broadcast path), so tapping
     *  Confirm just broadcasts. Armed on the app scope so it survives the screen closing; re-validated at mint. */
    fun startArming() {
        if (bundleMode()) return // Bundle builds + signs every wallet's tx at submit time, not pre-armed
        armedJobs = mintRequests().associate { it.from to runner.arm(it) }
    }

    /** Drop a pre-armed tx when the user backs out of the confirm dialog, so a cancelled arm is never reused. */
    fun cancelArming() {
        armedJobs.values.forEach { it.cancel() }
        armedJobs = emptyMap()
    }

    /**
     * Save the current config as a PENDING task and hand it to [MintTaskRunner], which mints it on the app
     * scope so the mint FINISHES even though the Mint screen closes immediately; the outcome shows in the
     * wallet's Activity tab. The paid value is the on-chain drop price × quantity. The confirm dialog's
     * one-shot guards this to a single call per confirmation (the runner also dedups by task id).
     */
    fun saveAndMint() {
        val reqs = mintRequests() // canonical gate — also re-asserts the per-wallet cap before any broadcast
        if (reqs.isEmpty()) return
        val s = _ui.value
        val name = s.target?.name ?: return // the Activity row's display name (each req carries the rest)
        val createdAt = System.currentTimeMillis()
        val actionDest = if (s.action) s.actionDest else null
        val tasks = reqs.map { req ->
            MintTask(
                id = java.util.UUID.randomUUID().toString(),
                name = name,
                link = s.link,
                contract = req.nftContract,
                chainName = req.chain.displayName,
                amount = req.quantity.toString(), // persist the effective quantity, not the raw (possibly empty) field
                walletAddress = req.from,
                createdAt = createdAt,
            )
        }
        if (bundleMode()) {
            // BUNDLE: all wallets in ONE atomic Flashbots bundle — they land together in one block, or none do.
            runner.runBundle(tasks, reqs, actionDest)
        } else {
            // PUBLIC: each wallet mints independently (own nonce lock + signed tx); Action forwards its NFTs after success.
            tasks.forEachIndexed { i, task -> runner.run(task, reqs[i], armedJobs[reqs[i].from], actionDest) }
        }
        armedJobs = emptyMap()
    }

    /** The single mint-confirm entry point: a pre-open drop ([preOpen]) arms an auto-fire snipe; an open drop mints
     *  immediately. Keeps the arm-vs-mint mode decision in the VM instead of a UI lambda. */
    fun confirmMint(preOpen: Boolean) {
        if (preOpen) startSnipe() else saveAndMint()
    }

    /** Update the link and AUTO-resolve after a short debounce — so pasting a link resolves with no tap;
     *  typing restarts the timer so only the final value is resolved (one API call, not one per key). */
    fun setLink(value: String) {
        _ui.update { it.copy(link = value, isResolving = value.isNotBlank(), target = null, error = null, drop = null, allowed = null) }
        resolveJob?.cancel()
        val seq = ++resolveSeq // even if the blocking resolve I/O can't cancel, a stale result is discarded
        if (value.isBlank()) {
            _ui.update { it.copy(isResolving = false) }
            return
        }
        resolveJob = viewModelScope.launch {
            delay(550) // wait until the user stops typing / finishes the paste
            resolveNow(seq)
        }
    }

    private suspend fun resolveNow(seq: Int) {
        val link = _ui.value.link.trim()
        if (link.isBlank()) {
            if (seq == resolveSeq) _ui.update { it.copy(isResolving = false) }
            return
        }
        _ui.update { it.copy(isResolving = true, error = null, target = null, drop = null, allowed = null) }

        repository.resolveMintTarget(link).fold(
            onFailure = { e ->
                if (seq == resolveSeq) {
                    _ui.update { it.copy(isResolving = false, error = e.message ?: "Could not resolve the collection.") }
                }
            },
            onSuccess = { target ->
                if (seq != resolveSeq) return@fold
                val previous = _ui.value
                val options = target.chain.rpcOptions(previous.alchemyKey)
                val rpc = previous.selectedRpc?.takeIf { url -> options.any { it.url == url } } ?: options.first().url
                val bundle = if (previous.target?.chain != target.chain) target.chain.supportsBundle else previous.bundle
                _ui.update { it.copy(target = target, selectedRpc = rpc, bundle = bundle) }
                prewarm(rpc, target.chain)
                if (clockHeld) runner.chainClock.start(target.chain.rpcUrl)
                else { runner.chainClock.retain(target.chain.rpcUrl); clockHeld = true }

                repository.readDrop(target.chain, target.contract).fold(
                    onFailure = { e ->
                        if (seq == resolveSeq) {
                            _ui.update { it.copy(isResolving = false, error = e.message ?: "Couldn't read the drop config — retry.") }
                        }
                    },
                    onSuccess = { drop ->
                        if (seq != resolveSeq) return@fold
                        if (drop == null) {
                            _ui.update { it.copy(isResolving = false, error = "This collection isn't a mintable SeaDrop drop.") }
                        } else {
                            _ui.update { it.copy(drop = drop) }
                            repository.readAllowedFeeRecipient(target.chain, target.contract).fold(
                                onFailure = { e ->
                                    if (seq == resolveSeq) {
                                        _ui.update { it.copy(isResolving = false, error = e.message ?: "Couldn't read the drop's fee recipient — retry.") }
                                    }
                                },
                                onSuccess = { allowed ->
                                    if (seq == resolveSeq) _ui.update { it.copy(isResolving = false, allowed = allowed, error = null) }
                                },
                            )
                        }
                    },
                )
            },
        )
    }
}
