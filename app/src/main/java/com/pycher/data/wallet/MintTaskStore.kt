package com.pycher.data.wallet

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

/**
 * A saved mint task — a reusable snapshot of a New Task config. [link] is what re-resolves when reloaded;
 * [name]/[contract]/[chainName] are cached only for the list display. Nothing here is secret.
 */
/** A task's mint outcome: [Pending] in flight, then [Success] (with the broadcast tx hash) or [Failed]
 *  (with the reason). The status OWNS its payload — no nullable txHash that can mismatch the tag. */
@Serializable
sealed interface TaskStatus {
    @Serializable @SerialName("pending") object Pending : TaskStatus
    @Serializable @SerialName("success") data class Success(
        val txHash: String,
        val elapsedMs: Long = 0,
        val preflightMs: Long = 0,
        val deriveMs: Long = 0,
        val broadcastMs: Long = 0,
        val broadcastVia: String = "",
        val txHashes: List<String> = emptyList(),
    ) : TaskStatus
    @Serializable @SerialName("failed") data class Failed(val reason: String) : TaskStatus
    @Serializable @SerialName("partial") data class Partial(val txHashes: List<String>, val reason: String) : TaskStatus
}

/** What the task DID — a SeaDrop mint or a plain ETH transfer. One Activity feed shows both. */
@Serializable
enum class TaskKind {
    @SerialName("mint") MINT,
    @SerialName("send") SEND,
    @SerialName("nft_forward") NFT_FORWARD, // auto-send of just-minted NFTs to another wallet (the "Send to" toggle)
    @SerialName("multisend") MULTISEND,     // one-to-many disperse (one tx, many recipients) from the Multisender
}

@Serializable
data class MintTask(
    val id: String,
    val name: String,
    val link: String,
    /** The NFT contract for a mint; the RECIPIENT address for a send. */
    val contract: String,
    val chainName: String,
    /** NFT quantity for a mint; the ETH amount string for a send. */
    val amount: String,
    val walletAddress: String? = null,
    val status: TaskStatus = TaskStatus.Pending,
    val createdAt: Long = 0L,
    /** For a SNIPE task only: the drop's true open time (unix ms). */
    val openAtMs: Long = 0L,
    val kind: TaskKind = TaskKind.MINT,
    /** Fanout transport for a MULTISEND task; null for legacy and non-multisend tasks. */
    val transport: MultisendTransport? = null,
    /** Unit shown after [amount], for example a token symbol. */
    val unit: String = "",
) {
    /** The recipient address for SEND/NFT_FORWARD; MULTISEND has no single recipient. */
    val recipient: String? get() = contract.takeIf { kind == TaskKind.SEND || kind == TaskKind.NFT_FORWARD }
    /** The NFT contract for a MINT. */
    val nftContract: String? get() = contract.takeIf { kind == TaskKind.MINT }
    /** Unit suffix shared by Activity rows and logs. */
    val amountSuffix: String get() = when {
        unit.isNotBlank() -> " $unit"
        kind == TaskKind.SEND -> " ETH"
        kind == TaskKind.NFT_FORWARD -> " NFT"
        kind == TaskKind.MINT -> "×"
        else -> ""
    }
}

private val Context.mintTaskDataStore: DataStore<Preferences> by preferencesDataStore(name = "pycher_mint_tasks")

/** A task still PENDING this long after an interrupted prior run (the normal flow resolves in seconds) is
 *  reconciled to Failed by [MintTaskStore.reconcileStalePending], so it can't sit amber forever. */
private const val STALE_PENDING_MS = 60_000L

/** Max realistic in-flight time for an NFT_FORWARD (the ~6-min private receipt window + a per-token transfer margin)
 *  before [MintTaskStore.reconcileStalePending] treats it as interrupted. */
private const val FORWARD_STALE_MS = 420_000L

/** Persists the user's saved mint tasks (a JSON list in a plain DataStore). */
class MintTaskStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val key = stringPreferencesKey("tasks")

    val tasks: Flow<List<MintTask>> = context.mintTaskDataStore.data.map { decode(it[key]) }

    /** True when the stored blob holds task elements that NONE of this build can decode: [mutate] skips the
     *  write (so the bytes aren't clobbered), which means a new task can't be recorded. The Mint screen gates
     *  on this so it never broadcasts a spend it can't log. */
    val quarantined: Flow<Boolean> = context.mintTaskDataStore.data.map { prefs ->
        val raw = prefs[key]
        // Quarantine if ANY element fails to decode (not only all of them) — so a single undecodable task blocks the
        // write instead of being silently dropped + lost when the surviving tasks are re-serialized.
        raw != null && rawElementCount(raw) > 0 && decode(raw).size < rawElementCount(raw)
    }

    /** Append [task]; returns false if the write was skipped to avoid clobbering an undecodable blob. */
    suspend fun add(task: MintTask): Boolean = mutate { it + task }

    suspend fun remove(id: String) {
        mutate { list -> list.filterNot { it.id == id } }
    }

    /** Set [id]'s mint outcome. No-op if the task was deleted meanwhile. */
    suspend fun updateStatus(id: String, status: TaskStatus) {
        mutate { list -> list.map { if (it.id == id) it.copy(status = status) else it } }
    }

    /** Resolve tasks stranded PENDING by an interrupted prior run (process killed mid-mint): anything older
     *  than [STALE_PENDING_MS] flips to Failed so it can't sit amber forever — the user verifies it. Owns the
     *  clock + policy here, alongside the createdAt field it reasons about. */
    suspend fun reconcileStalePending() {
        val now = System.currentTimeMillis()
        val cutoff = now - STALE_PENDING_MS
        // An NFT_FORWARD is legitimately PENDING far longer than a mint: it waits up to the private receipt window
        // (~6 min) then broadcasts a transfer per token. Judging it by the 60s cutoff would flip a still-running
        // forward to "Interrupted" and prompt a wasteful manual re-send. Give it the whole realistic in-flight window.
        val forwardCutoff = now - FORWARD_STALE_MS
        mutate { list ->
            list.map {
                // A SNIPE waiting for a FUTURE open is NOT stale — don't kill a still-scheduled countdown. Judge a
                // snipe by its open time (openAtMs — interrupted only once the open has passed), an NFT forward by its
                // long window, and an immediate mint by createdAt.
                val stale = when {
                    it.kind == TaskKind.NFT_FORWARD -> it.createdAt < forwardCutoff
                    it.openAtMs > 0L -> it.openAtMs < cutoff
                    else -> it.createdAt < cutoff
                }
                if (it.status == TaskStatus.Pending && stale) {
                    val reason = if (it.kind == TaskKind.NFT_FORWARD)
                        "Auto-forward interrupted — the app closed before it finished. Your NFTs are safe in the minting wallet; move them manually."
                    else "Interrupted — the app closed before this finished; check on-chain."
                    it.copy(status = TaskStatus.Failed(reason))
                } else {
                    it
                }
            }
        }
    }

    /** Apply [transform] atomically; returns true if it persisted, false if the write was SKIPPED because the
     *  stored blob holds elements this build can't decode. Skipping keeps those bytes intact under [key] for a
     *  future compatible build (clobbering would lose them); the false return lets the caller refuse to act
     *  (e.g. not broadcast a mint that couldn't be recorded). */
    private suspend fun mutate(transform: (List<MintTask>) -> List<MintTask>): Boolean {
        var wrote = false
        context.mintTaskDataStore.edit { prefs ->
            val raw = prefs[key]
            val current = decode(raw)
            // Skip the write if ANY stored element is undecodable — re-serializing the survivors would DROP the
            // undecodable one for good. Keeping the bytes intact lets a future compatible build recover them.
            if (raw != null && current.size < rawElementCount(raw)) {
                com.pycher.CrashLogger.breadcrumb("store.mutate SKIPPED quarantine: decoded=${current.size} raw=${rawElementCount(raw)}")
                return@edit
            }
            prefs[key] = json.encodeToString(transform(current))
            wrote = true
        }
        return wrote
    }

    /** Decode per-element so a single bad task can't wipe the whole list. */
    private fun decode(raw: String?): List<MintTask> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { runCatching { json.decodeFromJsonElement(MintTask.serializer(), it) }.getOrNull() }
    }

    private fun rawElementCount(raw: String): Int =
        runCatching { json.parseToJsonElement(raw).jsonArray.size }.getOrDefault(0)
}
