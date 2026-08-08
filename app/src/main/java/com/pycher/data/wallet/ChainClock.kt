package com.pycher.data.wallet

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One observation of the chain's clock, anchored to the device's MONOTONIC clock (never the wall clock, which
 *  can drift and step). A block whose header timestamp is [blockTsMs] was first seen sealed at monotonic
 *  [anchorElapsedMs]; chain-now interpolates linearly off that (chain time ≈ wall time). [gridOdd] = the Base 2s
 *  grid parity (mainnet block timestamps are odd seconds). [confidenceMs] is a rough ± bound (poll gap + one-way
 *  latency). */
data class ClockSync(
    val blockTsMs: Long,
    val anchorElapsedMs: Long,
    val oneWayMs: Long,
    val gridOdd: Boolean,
    val confidenceMs: Long,
) {
    /** Chain time (unix ms) NOW, interpolated off the monotonic clock. */
    fun chainNowMs(elapsedNowMs: Long = SystemClock.elapsedRealtime()): Long =
        blockTsMs + (elapsedNowMs - anchorElapsedMs)

    /** The monotonic [SystemClock.elapsedRealtime] instant corresponding to chain-unix-ms [targetChainMs]. */
    fun elapsedAtChainMs(targetChainMs: Long): Long = anchorElapsedMs + (targetChainMs - blockTsMs)
}

/**
 * Tracks the Base sequencer's clock via the ALREADY-WARM mint RPC, so a snipe can fire against chain time rather
 * than the untrustworthy device wall clock. It polls the latest block fast and pins the grid on each *transition*
 * (a new block number): the instant a block with header ts = T is first seen, chain-now ≈ T, recorded against the
 * MONOTONIC clock. That anchor + the 2s grid predicts future block-seal instants. [sntpOffsetMs] (a UTC anchor
 * from [SntpClient]) is only a sanity cross-check + confidence bound — the contract cares about the sequencer's
 * stamped time, so chain time is primary.
 */
class ChainClock(
    private val scope: CoroutineScope,
    private val sntp: SntpClient,
    /** Fetch [rpcUrl]'s latest block as (number, headerTimestampSeconds), or null on any RPC error. */
    private val sampleLatestBlock: suspend (rpcUrl: String) -> Pair<Long, Long>?,
) {
    private val _sync = MutableStateFlow<ClockSync?>(null)
    val sync: StateFlow<ClockSync?> = _sync.asStateFlow()

    @Volatile private var pollJob: Job? = null
    private var lastBlockNumber = -1L
    @Volatile private var rpcUrl: String = ""
    private var consumers = 0 // guarded by the monitor lock (all lifecycle methods are @Synchronized)

    /** Mark one active consumer (the Mint countdown or a pending snipe) and sample [rpcUrl]. Balance with [release]
     *  so the poll loop stops once nothing needs it (no forever-poll on the app scope). Synchronized so a retain
     *  can't be lost against a concurrent release (which would stop the clock under a live snipe → it fires late). */
    @Synchronized
    fun retain(rpcUrl: String) {
        consumers++
        start(rpcUrl)
    }

    /** Drop one consumer; stop polling ONLY when the last one goes away (count hits 0). No blind reset — the
     *  @Synchronized guard makes decrement + stop atomic against a concurrent retain. */
    @Synchronized
    fun release() {
        consumers = (consumers - 1).coerceAtLeast(0)
        if (consumers == 0) stop()
    }

    /** Start sampling chain time off [rpcUrl] (the drop's chain endpoint — ideally the sequencer-adjacent public
     *  RPC that the fire will win on). Restarting with a new url resets the anchor. Poll lifecycle is ref-counted
     *  via [retain]/[release]; use [start] directly only to switch the url of an already-retained clock. */
    @Synchronized
    fun start(rpcUrl: String) {
        if (pollJob?.isActive == true && this.rpcUrl == rpcUrl) return
        pollJob?.cancel()
        this.rpcUrl = rpcUrl
        lastBlockNumber = -1L
        _sync.value = null
        scope.launch { sntp.refresh() } // best-effort UTC anchor for the confidence chip
        pollJob = scope.launch {
            while (isActive) {
                runCatching { pollOnce() }
                // Poll faster than the 2s block time so a transition is caught within the interval — that gap is
                // the dominant clock uncertainty, so keep it small but not hammering the RPC.
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    @Synchronized
    fun stop() {
        pollJob?.cancel()
        pollJob = null
        _sync.value = null // don't leave a stale anchor for the next consumer to fire against
    }

    private suspend fun pollOnce() {
        val url = rpcUrl.ifBlank { return }
        val before = SystemClock.elapsedRealtime()
        val sample = sampleLatestBlock(url) ?: return
        val after = SystemClock.elapsedRealtime()
        val (number, tsSec) = sample
        if (number <= lastBlockNumber) return // only pin the grid on a genuine NEW block (a transition)
        val firstSeen = lastBlockNumber >= 0 // the very first sample can't be timed as a transition; still anchor it
        lastBlockNumber = number
        val rtt = (after - before).coerceAtLeast(0)
        val oneWay = rtt / 2
        // A block header ts = T means the block sealed at ~T. We saw it at monotonic `after`, oneWay after it left
        // the node; the transition itself happened somewhere in [before, after]. Anchor T to (after - oneWay).
        val anchorElapsed = after - oneWay
        // Confidence: how stale the anchor could be = the poll gap (we might have missed the exact transition by up
        // to one interval) + the one-way latency. Tighter once we've seen a real transition.
        val confidence = (if (firstSeen) POLL_INTERVAL_MS else BLOCK_TIME_MS) + oneWay
        _sync.value = ClockSync(
            blockTsMs = tsSec * 1000L,
            anchorElapsedMs = anchorElapsed,
            oneWayMs = oneWay,
            gridOdd = (tsSec % 2L) != 0L,
            confidenceMs = confidence,
        )
    }

    /** The UTC-vs-device offset from SNTP (ms), or null if not yet synced — used only for the confidence chip. */
    fun sntpOffsetMs(): Long? = sntp.offsetMs()

    private companion object {
        const val POLL_INTERVAL_MS = 400L
        const val BLOCK_TIME_MS = 2000L
    }
}
