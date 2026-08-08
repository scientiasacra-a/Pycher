package com.pycher.ui.wallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.data.wallet.Chain
import com.pycher.data.wallet.MintTask
import com.pycher.data.wallet.MintTaskStore
import com.pycher.data.wallet.NewWallet
import com.pycher.data.wallet.TaskKind
import com.pycher.data.wallet.TaskStatus
import com.pycher.data.wallet.Portfolio
import com.pycher.data.wallet.WalletGroup
import com.pycher.data.wallet.WalletGroupStore
import com.pycher.data.wallet.WalletInfo
import com.pycher.data.wallet.WalletRepository
import com.pycher.data.wallet.WalletStoreCorruptException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal

/** The one secret currently revealed on screen. Mutually exclusive by construction — only one kind can
 *  be shown at a time, so FLAG_SECURE is on iff [WalletUiState.reveal] is non-null. */
sealed interface RevealedSecret {
    // toString redacted so a revealed seed/key can never leak via a log line or crash trace.
    data class Mnemonic(val phrase: String) : RevealedSecret { override fun toString() = "Mnemonic(***)" }
    data class PrivateKey(val key: String) : RevealedSecret { override fun toString() = "PrivateKey(***)" }
}

/**
 * [reveal] is the single secret currently shown (seed / private key / all keys) — set ONLY by the
 * export* methods (generate no longer reveals a backup) and cleared via [consumeReveal]. [isBusy] covers
 * create/restore/send in-flight; [txHash] is the last broadcast tx. One-shot [error]s surface via the
 * screen's snackbar.
 */
data class WalletUiState(
    val address: String? = null,
    val wallets: List<WalletInfo> = emptyList(),
    val chain: Chain = Chain.ETHEREUM,
    val portfolio: Portfolio? = null,
    val hideBalance: Boolean = false,
    val isRefreshing: Boolean = false,
    val reveal: RevealedSecret? = null,
    val isBusy: Boolean = false,
    val txHash: String? = null,
    val storeError: Boolean = false,
    val error: String? = null,
    val tasks: List<MintTask> = emptyList(),
    /** The user's categories (wallet groups) — a new wallet must be filed under one, and the screen shows the
     *  "add a category first" alert when this is empty. */
    val groups: List<WalletGroup> = emptyList(),
)

class WalletViewModel(
    private val repository: WalletRepository,
    private val taskStore: MintTaskStore,
    private val groupStore: WalletGroupStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(WalletUiState())
    val uiState: StateFlow<WalletUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                val addr = repository.address()
                _uiState.update { it.copy(address = addr, wallets = repository.wallets(), chain = repository.activeChain()) }
                if (addr != null) refresh()
            } catch (e: Exception) {
                // Wallet store unreadable (e.g. corrupt list) — surface an error, never fall through to
                // the no-wallet screen where a "Generate" would overwrite + orphan the existing wallets.
                _uiState.update { it.copy(storeError = true) }
            }
        }
        // Resolve any task stranded PENDING by an interrupted prior run, then feed the live list to Activity.
        reconcileTasks()
        taskStore.tasks.onEach { tasks -> _uiState.update { it.copy(tasks = tasks) } }.launchIn(viewModelScope)
        // Categories, live — gates wallet creation (must pick one) and drives the "add a category first" alert.
        groupStore.groups.onEach { g -> _uiState.update { it.copy(groups = g) } }.launchIn(viewModelScope)
    }

    /** Flip any task left PENDING by an interrupted run (a mint/forward whose background job died with the process)
     *  to Failed. Called on init AND on every app foreground (ON_RESUME) — a warm resume never re-ran init, so an
     *  orphaned forward used to sit Pending forever. */
    fun reconcileTasks() {
        viewModelScope.launch { taskStore.reconcileStalePending() }
    }

    /** Become [address] (the new active wallet) and reload its balance: ALWAYS clears the prior wallet's
     *  portfolio first, so a stale balance never paints under the new address while the refresh is in flight.
     *  Routing every wallet-activate path through here keeps "clear portfolio on activate" impossible to
     *  forget. [address] null = the no-wallet state (no balance to fetch). */
    private fun activate(
        address: String?,
        wallets: List<WalletInfo> = _uiState.value.wallets,
        storeError: Boolean = false,
        error: String? = null,
    ) {
        _uiState.update {
            it.copy(address = address, wallets = wallets, portfolio = null, isBusy = false, storeError = storeError, error = error)
        }
        if (address != null) refresh()
    }

    /** Remove a saved mint task from the Activity list. */
    fun deleteTask(id: String) {
        viewModelScope.launch { taskStore.remove(id) }
    }

    /** Generate [count] new wallets (each with its own seed) and file every one under [category] (a Categories
     *  label the user picked in the New-wallet dialog — required, so a wallet is never left uncategorised). Added
     *  WITHOUT a forced backup reveal — the user backs up each seed when ready from its ⋮ menu (Export seed phrase). */
    fun create(count: Int, category: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, error = null) }
            var newest: NewWallet? = null
            var successes = 0
            var lastError: Throwable? = null
            val created = mutableListOf<String>()
            repeat(count.coerceAtLeast(1)) {
                repository.createWallet().onSuccess { newest = it; successes++; created += it.address }.onFailure { lastError = it }
            }
            val made = newest
            if (made == null) {
                _uiState.update { it.copy(isBusy = false, error = lastError?.message ?: "Could not create wallet.") }
                return@launch
            }
            // File every freshly-created wallet under the chosen category (idempotent add) before activating.
            groupStore.addMembers(category, created)
            // Surface a partial failure rather than swallowing it (the persisted list is still shown).
            activate(
                address = made.address,
                wallets = repository.wallets(),
                error = if (successes < count) "Created $successes of $count wallets." else null,
            )
        }
    }

    fun restore(mnemonic: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, error = null) }
            repository.restoreWallet(mnemonic)
                .onSuccess { addr -> activate(addr, repository.wallets()) }
                .onFailure { e -> _uiState.update { it.copy(isBusy = false, error = e.message ?: "Invalid seed phrase.") } }
        }
    }

    /** Import a wallet from a raw private key — added to the list, filed under [category] (a Categories label the
     *  user picked; required by the UI, like create), and made active. */
    fun importPrivateKey(privateKey: String, category: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, error = null) }
            repository.importPrivateKey(privateKey)
                .onSuccess { addr ->
                    groupStore.addMembers(category, listOf(addr))
                    activate(addr, repository.wallets())
                }
                .onFailure { e -> _uiState.update { it.copy(isBusy = false, error = e.message ?: "Could not import private key.") } }
        }
    }

    /** Recover from an unreadable store: wipe the corrupt data, then restore from the seed phrase. */
    fun recover(mnemonic: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, error = null) }
            repository.wipeAndRestore(mnemonic)
                .onSuccess { addr -> activate(addr, repository.wallets()) }
                .onFailure { e -> _uiState.update { it.copy(isBusy = false, error = e.message ?: "Invalid seed phrase.") } }
        }
    }

    /** Switch the active wallet, then reload its balance. */
    fun selectWallet(address: String) {
        viewModelScope.launch {
            repository.selectWallet(address)
            activate(address)
        }
    }

    /** Rename [address]'s wallet, then refresh the list. */
    fun rename(address: String, name: String) {
        viewModelScope.launch {
            repository.rename(address, name)
            val all = repository.wallets()
            _uiState.update { it.copy(wallets = all) }
        }
    }

    /** Delete [address]'s wallet, switching to the next remaining one (or the no-wallet state if it was
     *  the last). */
    fun deleteWallet(address: String) {
        viewModelScope.launch {
            repository.deleteWallet(address)
                .onSuccess { newActive -> activate(newActive, repository.wallets()) }
                .onFailure { e ->
                    // A corrupt store routes to the recovery screen (as init does), not a transient toast.
                    if (e is WalletStoreCorruptException) _uiState.update { it.copy(storeError = true) }
                    else _uiState.update { it.copy(error = e.message ?: "Could not delete wallet.") }
                }
        }
    }

    /** Switch the active chain (Ethereum / Base), then reload the balance on it. */
    fun selectChain(chain: Chain) {
        viewModelScope.launch {
            repository.setActiveChain(chain)
            _uiState.update { it.copy(chain = chain, portfolio = null) }
            refresh()
        }
    }

    /** The estimated gas fee of a transfer on the active chain, or null while unavailable — the confirm dialog
     *  shows "estimating…" until it lands (a fee-read failure must never block a send the user confirmed). */
    suspend fun transferFee(): BigDecimal? = repository.transferFee(_uiState.value.chain).getOrNull()

    /** The most the active wallet can send right now (balance − the transfer's gas fee), or null on a read
     *  failure (surfaced via [WalletUiState.error]). Backs the Send sheet's Max button. */
    suspend fun maxSendable(): BigDecimal? {
        val from = _uiState.value.address ?: return null
        return repository.maxSendable(from, _uiState.value.chain)
            .onFailure { e -> _uiState.update { it.copy(error = e.message ?: "Couldn't fetch the max amount.") } }
            .getOrNull()
    }

    /** Reveal [address]'s seed phrase (reuses the backup screen). */
    fun exportSeed(address: String) {
        viewModelScope.launch {
            repository.exportMnemonic(address)
                .onSuccess { m ->
                    val all = repository.wallets() // backedUp flag flipped — refresh so the warning clears
                    _uiState.update { it.copy(reveal = RevealedSecret.Mnemonic(m), wallets = all) }
                }
                .onFailure { e -> _uiState.update { it.copy(error = e.message ?: "Could not load seed phrase.") } }
        }
    }

    /** Reveal [address]'s raw private key. */
    fun exportPrivateKey(address: String) {
        viewModelScope.launch {
            repository.exportPrivateKey(address)
                .onSuccess { k ->
                    val all = repository.wallets()
                    _uiState.update { it.copy(reveal = RevealedSecret.PrivateKey(k), wallets = all) }
                }
                .onFailure { e -> _uiState.update { it.copy(error = e.message ?: "Could not load private key.") } }
        }
    }

    private var refreshGen = 0

    fun refresh() {
        // Only the MOST-RECENTLY-LAUNCHED fetch may write state: a monotonic token discards any stale result
        // — a slow fetch finishing after a newer one (even for the same wallet/chain), or one whose wallet/
        // network changed while in flight. It also dedups rapid concurrent refreshes.
        val address = _uiState.value.address ?: return
        val chain = _uiState.value.chain
        val gen = ++refreshGen
        _uiState.update { it.copy(isRefreshing = true) }
        viewModelScope.launch {
            repository.portfolio(address, chain)
                .onSuccess { p -> if (gen == refreshGen) _uiState.update { it.copy(portfolio = p) } }
                .onFailure { e -> if (gen == refreshGen) _uiState.update { it.copy(error = e.message ?: "Could not load balances.") } }
            if (gen == refreshGen) _uiState.update { it.copy(isRefreshing = false) }
        }
    }

    /** Toggle the hide-balances (eye) state on the home. */
    fun toggleHideBalance() = _uiState.update { it.copy(hideBalance = !it.hideBalance) }

    fun send(to: String, amount: BigDecimal) {
        // Capture the from-address the user just reviewed in ConfirmSendDialog, so the tx is always
        // signed from THAT wallet even if the active wallet is switched/generated while it's in flight.
        val from = _uiState.value.address ?: return
        val chain = _uiState.value.chain
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, error = null, txHash = null) }
            // Record the transfer in Activity FIRST — the same rule as mints: never broadcast a spend that
            // wouldn't leave an Activity row. A failed add means the store is quarantined → refuse to send.
            val task = MintTask(
                id = java.util.UUID.randomUUID().toString(),
                name = "Send ETH",
                link = "",
                contract = to, // the recipient (shown in the row + log)
                chainName = chain.displayName,
                amount = amount.toPlainString(),
                walletAddress = from,
                createdAt = System.currentTimeMillis(),
                kind = TaskKind.SEND,
            )
            if (!taskStore.add(task)) {
                _uiState.update { it.copy(isBusy = false, error = "Couldn't record this transfer — nothing was sent. Update the app and retry.") }
                return@launch
            }
            repository.send(from, chain, to, amount)
                .onSuccess { hash ->
                    taskStore.updateStatus(task.id, TaskStatus.Success(hash))
                    _uiState.update { it.copy(isBusy = false, txHash = hash) }
                    refresh()
                }
                .onFailure { e ->
                    val reason = e.message ?: "Transaction failed."
                    taskStore.updateStatus(task.id, TaskStatus.Failed(reason))
                    _uiState.update { it.copy(isBusy = false, error = reason) }
                }
        }
    }

    /** Drop the revealed secret — used both by a reveal screen's "done" action and on screen-leave
     *  (the secure-window lifecycle), so a revealed seed/key never outlives the screen. */
    fun consumeReveal() = _uiState.update { it.copy(reveal = null) }
    fun consumeTxHash() = _uiState.update { it.copy(txHash = null) }
    fun consumeError() = _uiState.update { it.copy(error = null) }
}
