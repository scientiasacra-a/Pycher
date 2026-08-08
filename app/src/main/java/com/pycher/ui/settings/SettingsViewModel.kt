package com.pycher.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.CrashLogger
import com.pycher.data.network.DnsProvider
import com.pycher.data.settings.Settings
import com.pycher.data.settings.SettingsRepository
import com.pycher.data.settings.ThemeMode
import com.pycher.data.update.AppUpdate
import com.pycher.data.update.UpdateRepository
import com.pycher.data.wallet.WalletKey
import com.pycher.data.wallet.WalletRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val walletRepository: WalletRepository,
    private val updateRepository: UpdateRepository,
) : ViewModel() {

    val settings: StateFlow<Settings> =
        settingsRepository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Settings())

    /** The newer build GitHub offers (or null) — drives the Settings update indicator. */
    val availableUpdate: SharedFlow<AppUpdate?> = updateRepository.results
    val checking: StateFlow<Boolean> = updateRepository.checking
    val checkFailed: StateFlow<Boolean> = updateRepository.checkFailed

    /** Re-check GitHub; [force] bypasses the automatic check throttle. */
    fun checkForUpdates(force: Boolean = false) {
        viewModelScope.launch { updateRepository.check(force) }
    }

    /** The user's OpenSea API key for resolving collection links. */
    private val _openSeaApiKey = MutableStateFlow("")
    val openSeaApiKey: StateFlow<String> = _openSeaApiKey.asStateFlow()

    /** The user's Alchemy API key for a fast private mint RPC. */
    private val _alchemyApiKey = MutableStateFlow("")
    val alchemyApiKey: StateFlow<String> = _alchemyApiKey.asStateFlow()

    private val _lastCrash = MutableStateFlow(CrashLogger.lastCrash)
    val lastCrash: StateFlow<String?> = _lastCrash.asStateFlow()
    private val _diagnostics = MutableStateFlow(CrashLogger.diagnostics)
    val diagnostics: StateFlow<String?> = _diagnostics.asStateFlow()
    private val _exportFileResult = MutableStateFlow<String?>(null)
    val exportFileResult: StateFlow<String?> = _exportFileResult.asStateFlow()

    fun clearCrash() {
        CrashLogger.clear()
        _lastCrash.value = null
    }

    fun refreshDiagnostics() { _diagnostics.value = CrashLogger.diagnostics }
    fun clearDiagnostics() { CrashLogger.clearDiagnostics(); _diagnostics.value = null }
    fun consumeExportFileResult() { _exportFileResult.value = null }

    fun exportAllKeysToFile(write: suspend (List<WalletKey>) -> Result<String>) {
        viewModelScope.launch {
            // Mark wallets backed up only after the plaintext file write succeeds.
            val outcome = walletRepository.allPrivateKeys().fold(
                onSuccess = { keys -> write(keys).also { if (it.isSuccess) walletRepository.markAllBackedUp() } },
                onFailure = { Result.failure(it) },
            )
            _exportFileResult.value = outcome.fold({ "Saved to $it" }, { it.message ?: "Could not save the file." })
        }
    }

    init {
        viewModelScope.launch { _openSeaApiKey.value = walletRepository.openSeaApiKey().orEmpty() }
        viewModelScope.launch { _alchemyApiKey.value = walletRepository.alchemyApiKey().orEmpty() }
        checkForUpdates()
    }

    fun setOpenSeaApiKey(key: String) {
        viewModelScope.launch {
            walletRepository.setOpenSeaApiKey(key)
            _openSeaApiKey.value = key.trim()
        }
    }

    fun setAlchemyApiKey(key: String) {
        viewModelScope.launch {
            walletRepository.setAlchemyApiKey(key)
            _alchemyApiKey.value = key.trim()
        }
    }

    fun setThemeMode(mode: ThemeMode) { viewModelScope.launch { settingsRepository.setThemeMode(mode) } }
    fun setDnsProvider(provider: DnsProvider) { viewModelScope.launch { settingsRepository.setDnsProvider(provider) } }
}
