package com.pycher.data.wallet

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the fire-and-forget mint lifecycle on the long-lived app [scope]: persist the task as PENDING,
 * broadcast the SeaDrop mint, then record Success (tx hash) or Failed — so the mint FINISHES even though the
 * Mint screen closes the instant it's started, and the outcome surfaces in the wallet's Activity tab.
 *
 * Dedups by task id so one confirmation can never broadcast twice — and, unlike a ViewModel field, the guard
 * outlives the screen — while still letting independent collection mints run concurrently. This is the
 * canonical home for the Result -> [TaskStatus] mapping; the ViewModel only builds the [MintTask].
 */
class MintTaskRunner(
    private val repository: WalletRepository,
    private val taskStore: MintTaskStore,
    private val scope: CoroutineScope,
    /** Chain-clock used by the snipe scheduler to fire against the sequencer's time, not the device wall clock. */
    val chainClock: ChainClock,
) {
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()
    // Scheduled (not-yet-fired) snipes by task id, so a re-arm can cancel + replace the prior one.
    private val snipeJobs = ConcurrentHashMap<String, Job>()

    // True while ANY mint/snipe/forward is in flight — the foreground service ([TaskRunnerService]) tracks this to keep
    // the process alive (so a backgrounded app can't kill the post-mint NFT forward mid-transfer).
    private val _activeWork = MutableStateFlow(false)
    val activeWork: StateFlow<Boolean> = _activeWork.asStateFlow()
    private fun syncActive() { _activeWork.value = inFlight.isNotEmpty() }

    /** True when the task store can't record a new mint (see [MintTaskStore.quarantined]) — the Mint screen
     *  gates on this so a spend that couldn't be logged is never confirmed. */
    val quarantined: Flow<Boolean> get() = taskStore.quarantined

    /** Pre-build + sign the tx on the app scope DURING the confirm dialog (off the tap-to-broadcast path). The
     *  returned handle is passed to [run], which broadcasts it (or rebuilds if its nonce was superseded). */
    fun arm(req: MintRequest): Deferred<Result<ArmedTx>> = scope.async { repository.armMint(req) }

    /** Persist a multisend before execution and preserve direct-transfer partial outcomes. */
    fun runRecordedMultisend(task: MintTask, action: suspend () -> Result<MultisendOutcome>) {
        if (task.walletAddress == null || !inFlight.add(task.id)) return
        syncActive()
        scope.launch {
            try {
                if (!taskStore.add(task)) return@launch
                action().fold(
                    onSuccess = { outcome ->
                        val status = when {
                            outcome.failureReason != null && outcome.hashes.isNotEmpty() -> TaskStatus.Partial(outcome.hashes, outcome.failureReason)
                            outcome.failureReason != null -> TaskStatus.Failed(outcome.failureReason)
                            else -> TaskStatus.Success(outcome.hashes.lastOrNull().orEmpty(), txHashes = outcome.hashes)
                        }
                        taskStore.updateStatus(task.id, status)
                    },
                    onFailure = { error -> taskStore.updateStatus(task.id, TaskStatus.Failed(error.message ?: "Multisend failed.")) },
                )
            } finally {
                inFlight.remove(task.id)
                syncActive()
            }
        }
    }

    /** Generic recorded one-shot spend, retained for ordinary ETH/ERC-20 sends. */
    fun runRecorded(task: MintTask, action: suspend () -> Result<String>) {
        if (task.walletAddress == null || !inFlight.add(task.id)) return
        syncActive()
        scope.launch {
            try {
                if (!taskStore.add(task)) return@launch
                val result = action()
                taskStore.updateStatus(task.id, result.fold({ TaskStatus.Success(it) }, { TaskStatus.Failed(it.message ?: "Failed.") }))
            } finally {
                inFlight.remove(task.id)
                syncActive()
            }
        }
    }

    /**
     * Save [task] as PENDING and mint it per [req] — then flip the task to Success (tx hash) or Failed. No-op if
     * this task is already running, or if the task can't be persisted (we never broadcast a spend that wouldn't
     * leave an Activity record). The ViewModel builds [task] and [req] together, so req.from == task.walletAddress.
     */
    fun run(task: MintTask, req: MintRequest, armed: Deferred<Result<ArmedTx>>? = null, actionDest: String? = null) {
        if (task.walletAddress == null) return // a mint task always carries its signer
        if (!inFlight.add(task.id)) return     // one broadcast per task — never duplicate
        syncActive()
        scope.launch {
            try {
                val mintHash = executeMint(task, req, armed)
                if (mintHash != null) forwardMintedNfts(task, req, actionDest, mintHash)
            } finally { inFlight.remove(task.id); syncActive() }
        }
    }

    /** Atomically claim [ids] in the in-flight set — adds ALL or NONE (rolls back on the first already-present id), so
     *  a concurrent double-run is rejected as a unit. Returns false when any id was already in flight. */
    private fun claimInFlight(ids: List<String>): Boolean {
        val added = mutableListOf<String>()
        for (id in ids) if (inFlight.add(id)) added += id else break
        if (added.size != ids.size) { added.forEach { inFlight.remove(it) }; return false }
        return true
    }

    /** The shared id-keyed SNIPE scheduling scaffold (used by [runSnipe] and [runBundleSnipe]): cancel any prior
     *  schedule for [ids] so a re-arm wins, claim them in-flight, LAZY-launch [body] (a still-unfired re-armed job is
     *  cancelled before it runs, so it never clears the replacement's in-flight state), and register + clean up the
     *  jobs. [body] owns its own chain-clock retain/release — the retain window differs per caller. */
    private fun scheduleSnipe(ids: List<String>, body: suspend () -> Unit) {
        ids.forEach { snipeJobs.remove(it)?.cancel(); inFlight.remove(it) } // re-arm: drop the prior schedule
        if (!claimInFlight(ids)) return
        syncActive()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try { body() } finally { ids.forEach { inFlight.remove(it) }; syncActive() }
        }
        ids.forEach { snipeJobs[it] = job }
        job.invokeOnCompletion { ids.forEach { snipeJobs.remove(it, job) } } // clear only if still ours
        job.start()
    }

    private fun validBundle(tasks: List<MintTask>, reqs: List<MintRequest>): Boolean =
        tasks.isNotEmpty() && tasks.size == reqs.size && tasks.none { it.walletAddress == null }

    /**
     * BUNDLE (immediate): mint EVERY [reqs] wallet as ONE atomic Flashbots bundle — all land in a single L1 block, or
     * none. Each wallet keeps its OWN Activity row ([tasks]); on inclusion they all flip to Success (with that wallet's
     * tx hash), on timeout all to Failed. Runs on the app scope so it finishes after the Mint screen closes.
     */
    fun runBundle(tasks: List<MintTask>, reqs: List<MintRequest>, actionDest: String? = null) {
        if (!validBundle(tasks, reqs)) return
        val ids = tasks.map { it.id }
        if (!claimInFlight(ids)) return // one bundle per set of tasks — never double-submit
        syncActive()
        scope.launch {
            try { submitBundle(tasks, reqs, actionDest) } finally { ids.forEach { inFlight.remove(it) }; syncActive() }
        }
    }

    /**
     * BUNDLE (snipe): like [runBundle] but WAIT (via the chain clock, never before the open) for the safe fire moment
     * before submitting. Re-arming with the same stable task ids cancels the prior schedule — the same scaffold as
     * [runSnipe] ([scheduleSnipe]).
     */
    fun runBundleSnipe(
        tasks: List<MintTask>,
        reqs: List<MintRequest>,
        firstEligibleTs: Long,
        arrivalBiasMs: Long,
        oneWayOverrideMs: Long?,
        actionDest: String? = null,
    ) {
        if (!validBundle(tasks, reqs)) return
        val chain = reqs.first().chain
        scheduleSnipe(tasks.map { it.id }) {
            // Retain the chain clock only around awaitFire + the bundle submit; RELEASE before the Action forward
            // (its minutes-long receipt poll doesn't need the sequencer clock) — the same window as [runSnipe].
            submitBundle(tasks, reqs, actionDest) {
                try {
                    chainClock.retain(chain.rpcUrl)                                 // sample the sequencer clock
                    awaitFire(firstEligibleTs, arrivalBiasMs, oneWayOverrideMs)     // never before the open
                    repository.mintBundle(reqs)
                } finally {
                    chainClock.release()
                }
            }
        }
    }

    /** The shared bundle body (the [executeMint] of the bundle path): record every task PENDING, submit the bundle
     *  via [produceOutcome] (the immediate mint by default; a snipe's variant also awaits the open), then flip to Success
     *  (with its own landed tx hash) + forward its NFTs, or all to Failed. tasks / reqs / out.txHashes are index-aligned
     *  by construction (the VM builds tasks + reqs in order; [BundleEngine] derives the hashes from the same-order
     *  signed txs), so they index directly — and [forwardMintedNfts] self-guards on a null/self destination. */
    private suspend fun submitBundle(
        tasks: List<MintTask>,
        reqs: List<MintRequest>,
        actionDest: String?,
        // Owns the actual submit — the immediate mint by default; a snipe passes a lambda that ALSO owns awaitFire +
        // the chain-clock retain/release, so the clock is released BEFORE the (minutes-long) forward runs below.
        produceOutcome: suspend () -> Result<BundleOutcome> = { repository.mintBundle(reqs) },
    ) {
        if (!tasks.all { taskStore.add(it) }) { // add-first: never submit a spend that couldn't be recorded
            tasks.forEach { taskStore.updateStatus(it.id, TaskStatus.Failed("Couldn't record the mint — nothing was sent.")) }
            return
        }
        produceOutcome().fold(
            { out ->
                tasks.forEachIndexed { i, t -> taskStore.updateStatus(t.id, TaskStatus.Success(out.txHashes[i])) }
                if (actionDest != null) reqs.forEachIndexed { i, req -> forwardMintedNfts(tasks[i], req, actionDest, out.txHashes[i]) }
            },
            { e -> tasks.forEach { taskStore.updateStatus(it.id, TaskStatus.Failed(e.message ?: "Bundle failed.")) } },
        )
    }

    /** The canonical persist → (wait) → arm → broadcast → record body, shared by [run] and [runSnipe]. [beforeBroadcast]
     *  is the only difference between an immediate mint (nothing) and a snipe (await the safe fire moment). Returns the
     *  mint's tx hash on success (for the caller's optional Action forward), or null if it wasn't recorded/failed. */
    private suspend fun executeMint(
        task: MintTask,
        req: MintRequest,
        armed: Deferred<Result<ArmedTx>>?,
        beforeBroadcast: suspend () -> Unit = {},
    ): String? {
        if (!taskStore.add(task)) return null // couldn't record it — never spend with no Activity row
        beforeBroadcast()
        val armedTx = armed?.await()?.getOrNull() // pre-signed during the dialog; null => build inside mint()
        val startedAt = System.nanoTime() // monotonic — immune to a wall-clock/NTP change mid-mint
        val result = repository.mint(req, armedTx)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000 // total to broadcast (the speed log)
        taskStore.updateStatus(
            task.id,
            result.fold(
                { TaskStatus.Success(it.txHash, elapsedMs, it.preflightMs, it.deriveMs, it.broadcastMs, it.broadcastVia) },
                { TaskStatus.Failed(it.message ?: "Mint failed.") },
            ),
        )
        return result.getOrNull()?.txHash
    }

    /** ACTION: after a SUCCESSFUL mint, auto-forward the just-minted NFTs to [actionDest] as its own Activity row (its
     *  gas is a spend, so record BEFORE the transfers, same invariant as a mint/send). No-op when Action is off or the
     *  destination IS the minting wallet (the NFTs are already there). Best-effort: the NFTs stay safe in the minting
     *  wallet regardless, so a partial/failed forward is surfaced as a clear Activity status, never a silent loss. */
    private suspend fun forwardMintedNfts(mintTask: MintTask, req: MintRequest, actionDest: String?, mintTxHash: String) {
        if (actionDest == null || actionDest.equals(req.from, ignoreCase = true)) return
        val fwd = MintTask(
            id = "forward-${mintTask.id}",
            name = mintTask.name,
            link = "",
            contract = actionDest, // the recipient wallet (shown in the row + log)
            chainName = req.chain.displayName,
            amount = req.quantity.toString(), // intended count; the collection's minted qty
            walletAddress = req.from,
            createdAt = System.currentTimeMillis(),
            kind = TaskKind.NFT_FORWARD,
        )
        com.pycher.CrashLogger.breadcrumb("fwd START id=${mintTask.id} from=…${req.from.takeLast(6)} dest=…${actionDest.takeLast(6)} mintTx=…${mintTxHash.takeLast(8)}")
        if (!taskStore.add(fwd)) { com.pycher.CrashLogger.breadcrumb("fwd ABORT: taskStore.add returned false (store quarantined)"); return }
        val result = repository.forwardMintedNfts(req.from, req.chain, req.nftContract, actionDest, mintTxHash, req.rpcUrl)
        com.pycher.CrashLogger.breadcrumb("fwd repo RETURNED success=${result.isSuccess} " + (result.exceptionOrNull()?.message ?: result.getOrNull()?.let { "moved=${it.moved}/${it.total}" } ?: ""))
        taskStore.updateStatus(
            fwd.id,
            result.fold(
                // A partial forward (some tokens couldn't broadcast) is NOT a green success — say what actually moved
                // so the user knows to move the rest manually from the hot minting wallet.
                { out ->
                    if (out.moved >= out.total) TaskStatus.Success(out.lastHash)
                    else TaskStatus.Failed("Forwarded ${out.moved} of ${out.total} — ${out.total - out.moved} still in the minting wallet.")
                },
                { TaskStatus.Failed(it.message ?: "NFT forward failed.") },
            ),
        )
        com.pycher.CrashLogger.breadcrumb("fwd updateStatus DONE for id=${fwd.id}")
    }

    /**
     * SNIPE: like [run], but WAIT until the safe fire moment before broadcasting — schedule against the chain clock
     * so the tx ARRIVES at the sequencer just after [firstEligibleTs] (the 2s-grid open), NEVER before it (an early
     * include reverts NotActive and burns the armed nonce). [arrivalBiasMs] is how far after the open to aim
     * (default caller-provided, floored to [MIN_BIAS_MS] so a clock error can't fire early); [oneWayOverrideMs] lets
     * the user pin the one-way latency instead of the measured RTT/2. Runs on the app scope, so it fires even after
     * the Mint screen closes. Degrades to firing at first-sync if the clock never syncs within [SYNC_TIMEOUT_MS].
     */
    fun runSnipe(
        task: MintTask,
        req: MintRequest,
        armed: Deferred<Result<ArmedTx>>?,
        firstEligibleTs: Long,
        arrivalBiasMs: Long,
        oneWayOverrideMs: Long?,
        actionDest: String? = null,
    ) {
        if (task.walletAddress == null) return
        // A snipe task id is stable per (wallet, contract, open), so a RE-ARM (e.g. corrected amount/gas) carries the
        // same id: [scheduleSnipe] cancels the prior scheduled snipe so the NEW request wins.
        scheduleSnipe(listOf(task.id)) {
            // Retain the chain clock only around the mint (awaitFire needs it); RELEASE before the Action forward,
            // whose minutes-long receipt poll doesn't need the sequencer clock.
            val mintHash = try {
                chainClock.retain(req.chain.rpcUrl) // sample the sequencer-adjacent public RPC for the grid + latency
                // Same body as run(), with the snipe's only difference: wait for the safe fire moment before broadcast.
                executeMint(task, req, armed) { awaitFire(firstEligibleTs, arrivalBiasMs, oneWayOverrideMs) }
            } finally {
                chainClock.release()
            }
            if (mintHash != null) forwardMintedNfts(task, req, actionDest, mintHash)
        }
    }

    /**
     * Block until it is SAFE to broadcast so the tx can never be included before [firstEligibleTs] (an early include
     * reverts NotActive and burns the armed nonce). Provably never-early: it gates on a CONSERVATIVE chain-now
     * (chainNow − confidence, so our own estimate error can't fire us early) reaching the open + [arrivalBiasMs],
     * and any latency "lead" is HARD-CAPPED at the bias so the broadcast instant is never earlier than the open in
     * chain time — regardless of how wrong the measured/override one-way latency is. If the chain clock never syncs,
     * it degrades to an SNTP/wall-clock gate (still never fires blind). An already-open drop fires promptly.
     */
    private suspend fun awaitFire(firstEligibleTs: Long, arrivalBiasMs: Long, oneWayOverrideMs: Long?) {
        val openMs = firstEligibleTs * 1000L
        val bias = arrivalBiasMs.coerceAtLeast(MIN_BIAS_MS)
        val syncDeadline = SystemClock.elapsedRealtime() + SYNC_TIMEOUT_MS
        while (true) {
            val sync = chainClock.sync.value
            if (sync == null) {
                if (SystemClock.elapsedRealtime() >= syncDeadline) return awaitFireFallback(openMs, bias)
                delay(120)
                continue
            }
            val conf = sync.confidenceMs.coerceAtLeast(0L)
            // The latency lead is capped at [bias] so broadcast chain-time never precedes the open; the +conf keeps
            // even a worst-case clock error on the safe side. A bad one-way estimate can only make us LATE, never early.
            val lead = (oneWayOverrideMs ?: sync.oneWayMs).coerceIn(0L, bias)
            val fireElapsed = sync.elapsedAtChainMs(openMs + bias + conf - lead)
            val remaining = fireElapsed - SystemClock.elapsedRealtime()
            when {
                remaining > 1000L -> delay(remaining.coerceAtMost(2000L)) // far out: sleep, then re-sync (lag grows)
                remaining > SPIN_MS -> delay(remaining - SPIN_MS)
                else -> {
                    while (SystemClock.elapsedRealtime() < fireElapsed) { /* short monotonic spin (≤ SPIN_MS) */ }
                    // Independent hard clamp on the TRUSTED conservative bound (chainNow − confidence), NOT the lead:
                    // never broadcast until we're confident real chain-time has passed the open.
                    while (true) {
                        val s = chainClock.sync.value
                        if (s == null) return awaitFireFallback(openMs, bias) // clock lost — gate on SNTP/wall, never fire blind
                        val consChainNow = s.chainNowMs() - s.confidenceMs.coerceAtLeast(0L)
                        if (consChainNow >= openMs) break
                        delay((openMs - consChainNow).coerceIn(1L, 500L))
                    }
                    return
                }
            }
        }
    }

    /** No chain clock: gate on SNTP-corrected UTC (Base timestamps ≈ UTC) with a safety margin, or as a last resort
     *  the untrusted device wall clock with a LARGE margin. Never fires blind for a not-yet-open drop. */
    private suspend fun awaitFireFallback(openMs: Long, bias: Long) {
        val sntpOffset = chainClock.sntpOffsetMs()
        while (true) {
            val utcNowMs = if (sntpOffset != null) SystemClock.elapsedRealtime() + sntpOffset else System.currentTimeMillis()
            val margin = if (sntpOffset != null) maxOf(bias, SNTP_MARGIN_MS) else WALL_MARGIN_MS
            val remaining = (openMs + margin) - utcNowMs
            if (remaining <= 0L) return
            delay(remaining.coerceIn(20L, 1000L))
        }
    }

    private companion object {
        const val MIN_BIAS_MS = 100L
        const val SPIN_MS = 40L
        const val SYNC_TIMEOUT_MS = 8000L
        const val SNTP_MARGIN_MS = 500L
        // Last resort only (no chain clock AND no SNTP): the device wall clock is untrusted, so use a wide margin to
        // absorb typical drift rather than risk an early fire. This path is rare — Base's clock almost always syncs.
        const val WALL_MARGIN_MS = 5000L
    }
}
