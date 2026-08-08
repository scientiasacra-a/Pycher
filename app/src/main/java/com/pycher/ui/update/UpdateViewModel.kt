package com.pycher.ui.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.data.update.AppUpdate
import com.pycher.data.update.UpdateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The self-update flow's state. [Idle] shows nothing; the others drive the [UpdateGate] dialog and all
 * carry the [update] they concern (null only for [Idle]).
 */
sealed interface UpdateState {
    val update: AppUpdate?

    data object Idle : UpdateState {
        override val update: AppUpdate? get() = null
    }

    data class Available(override val update: AppUpdate) : UpdateState

    /** [progress] is 0f..1f, or null while the total size is unknown (indeterminate bar). */
    data class Downloading(override val update: AppUpdate, val progress: Float?) : UpdateState

    /** The user must grant "install unknown apps" before the download can be installed. */
    data class NeedsPermission(override val update: AppUpdate) : UpdateState

    data class Failed(override val update: AppUpdate, val message: String) : UpdateState
}

/**
 * Drives the in-app self-updater. It collects [UpdateRepository.results] (which re-delivers on every check,
 * even for an unchanged version) so a re-offer after a cancel/dismiss works, and the Settings "Check for
 * updates" button can pop the gate too. [download] verifies via the repository, then installs via [installer].
 */
class UpdateViewModel(
    private val repository: UpdateRepository,
    private val installer: ApkInstaller,
) : ViewModel() {

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var downloadJob: Job? = null

    /** The version the user dismissed this session — so it won't re-prompt on every foreground. */
    private var dismissedVersion: String? = null

    init {
        viewModelScope.launch { repository.results.collect { offerIfIdle(it) } }
        recheck()
    }

    private fun offerIfIdle(update: AppUpdate?) {
        if (update != null && _state.value == UpdateState.Idle && update.versionName != dismissedVersion) {
            _state.value = UpdateState.Available(update)
        }
    }

    /** Re-check GitHub (e.g. on every app foreground). No-op while a download is in flight. */
    fun recheck() {
        if (_state.value is UpdateState.Downloading) return
        viewModelScope.launch { repository.check() }
    }

    /** Download + install the offered build. Re-callable from [UpdateState.Failed] / [NeedsPermission]. */
    fun download() {
        val current = _state.value
        if (current is UpdateState.Downloading) return // already downloading — ignore a double-tap
        val update = current.update ?: return // Idle carries none; the other states do
        // Can't install until the user has granted "install unknown apps"; route them there and re-offer
        // via Retry rather than downloading into a dead-end block screen.
        if (!installer.canInstall()) {
            installer.openInstallPermissionSettings()
            _state.value = UpdateState.NeedsPermission(update)
            return
        }
        _state.value = UpdateState.Downloading(update, null) // transition synchronously so a 2nd tap sees Downloading
        downloadJob = viewModelScope.launch {
            try {
                val file = repository.download(update) { p ->
                    // Only advance an active download — never resurrect a cancelled/finished state.
                    _state.update { if (it is UpdateState.Downloading) UpdateState.Downloading(update, p) else it }
                }
                ensureActive() // the (blocking) download isn't cancellable mid-read — bail here if cancelled
                installer.install(file)
                // Do NOT mark dismissed: if the OS install is cancelled/blocked, the next foreground check
                // re-offers instead of dead-ending. A successful install replaces the app anyway.
                _state.value = UpdateState.Idle
            } catch (e: CancellationException) {
                throw e // cancelled by the user — cancelDownload() already reset the state
            } catch (e: Exception) {
                _state.update { UpdateState.Failed(update, e.message ?: "Update failed.") }
            }
        }
    }

    /** Abort an in-flight download and return to the offer (so the user can retry or dismiss). */
    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        val downloading = _state.value as? UpdateState.Downloading
        _state.value = if (downloading != null) UpdateState.Available(downloading.update) else UpdateState.Idle
    }

    /** Dismiss the prompt; the Settings indicator still shows the update, and a NEWER version re-prompts. */
    fun dismiss() {
        dismissedVersion = _state.value.update?.versionName ?: dismissedVersion
        _state.value = UpdateState.Idle
    }
}
