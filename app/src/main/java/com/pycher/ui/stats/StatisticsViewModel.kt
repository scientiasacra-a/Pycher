package com.pycher.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.data.wallet.MintTask
import com.pycher.data.wallet.MintTaskStore
import com.pycher.data.wallet.TaskKind
import com.pycher.data.wallet.TaskStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.math.BigDecimal
import java.math.RoundingMode

/** Aggregate numbers derived from the saved Activity (mints + sends). All REAL — computed from [MintTaskStore]. */
data class WalletStats(
    val totalMints: Int = 0,
    val totalSends: Int = 0,
    val successes: Int = 0,
    val failures: Int = 0,
    val pending: Int = 0,
    val nftsMinted: Int = 0,
    val ethSent: String = "0",
    val successRatePct: Int? = null, // null when nothing has completed yet
    val fastestMintMs: Long? = null,
    val isEmpty: Boolean = true,
)

class StatisticsViewModel(store: MintTaskStore) : ViewModel() {
    val stats: StateFlow<WalletStats> =
        store.tasks.map { compute(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WalletStats())
}

private fun compute(tasks: List<MintTask>): WalletStats {
    if (tasks.isEmpty()) return WalletStats()
    val mints = tasks.filter { it.kind == TaskKind.MINT }
    val sends = tasks.filter { it.kind == TaskKind.SEND }
    val successes = tasks.count { it.status is TaskStatus.Success }
    val failures = tasks.count { it.status is TaskStatus.Failed }
    val pending = tasks.count { it.status is TaskStatus.Pending }
    val completed = successes + failures
    val nftsMinted = mints.filter { it.status is TaskStatus.Success }.sumOf { it.amount.toIntOrNull() ?: 0 }
    val ethSent = sends.filter { it.status is TaskStatus.Success }
        .fold(BigDecimal.ZERO) { acc, t -> acc + (t.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO) }
    val fastest = mints.mapNotNull { (it.status as? TaskStatus.Success)?.elapsedMs?.takeIf { ms -> ms > 0 } }.minOrNull()
    return WalletStats(
        totalMints = mints.size,
        totalSends = sends.size,
        successes = successes,
        failures = failures,
        pending = pending,
        nftsMinted = nftsMinted,
        ethSent = ethSent.setScale(6, RoundingMode.FLOOR).stripTrailingZeros().toPlainString(),
        successRatePct = if (completed > 0) successes * 100 / completed else null,
        fastestMintMs = fastest,
        isEmpty = false,
    )
}
