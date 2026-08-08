package com.pycher.ui.categories

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.data.wallet.WalletGroup
import com.pycher.data.wallet.WalletGroupStore
import com.pycher.data.wallet.WalletInfo
import com.pycher.data.wallet.WalletRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CategoriesUiState(
    val groups: List<WalletGroup> = emptyList(),
    val wallets: List<WalletInfo> = emptyList(),
)

/** Backs the Categories screen: the live group list + the wallet list to assign from. All ops are
 *  fire-and-forget writes to [WalletGroupStore]; the collected flow refreshes the UI. */
class CategoriesViewModel(
    private val store: WalletGroupStore,
    repository: WalletRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow(CategoriesUiState())
    val ui: StateFlow<CategoriesUiState> = _ui.asStateFlow()

    init {
        store.groups.onEach { g -> _ui.update { it.copy(groups = g) } }.launchIn(viewModelScope)
        // A corrupt wallet store throws (WalletStoreCorruptException) — degrade to an empty list here instead of
        // crashing; the Wallet tab owns surfacing that error.
        viewModelScope.launch {
            runCatching { repository.wallets() }.onSuccess { w -> _ui.update { it.copy(wallets = w) } }
        }
    }

    fun addGroup(name: String) = viewModelScope.launch { store.add(name) }
    fun removeGroup(name: String) = viewModelScope.launch { store.remove(name) }
    fun toggleMember(name: String, address: String) = viewModelScope.launch { store.toggleMember(name, address) }
}
