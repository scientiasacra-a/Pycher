package com.pycher.ui.nft

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pycher.data.wallet.CachedNft
import com.pycher.data.wallet.Chain
import com.pycher.data.wallet.MarketListingStore
import com.pycher.data.wallet.MintTaskStore
import com.pycher.data.wallet.MintedNft
import com.pycher.data.wallet.NftCacheStore
import com.pycher.data.wallet.StoredListing
import com.pycher.data.wallet.TaskKind
import com.pycher.data.wallet.TaskStatus
import com.pycher.data.wallet.WalletInfo
import com.pycher.data.wallet.WalletRepository
import com.pycher.data.wallet.stored
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

/** How many of the most recent successful mints the gallery resolves (each unresolved one costs a receipt read +
 *  per-token calls + a metadata fetch — bounded so an old, long history can't hammer the RPC). */
private const val MAX_MINTS_RESOLVED = 30

/** A mint younger than this gets a POLLED receipt read (it may not be indexed yet right after firing), so a fresh
 *  mint shows up on the very next visit to the tab instead of needing a later manual refresh. */
private const val RECENT_MINT_MS = 5 * 60_000L
private const val RECENT_RECEIPT_WAIT_MS = 8_000L

data class NftUiState(
    val items: List<MintedNft> = emptyList(),
    val wallets: List<WalletInfo> = emptyList(),
    /** Collection icons (OpenSea profile images), keyed "CHAIN:contract" — covers for unrevealed drops. */
    val icons: Map<String, String> = emptyMap(),
    /** Active listings the app created, keyed CHAIN:contract:tokenId (an NFT with an entry shows "Listed"). */
    val listings: Map<String, StoredListing> = emptyMap(),
    /** Background resolution in flight — a full-screen spinner only while there is NOTHING cached to show. */
    val resolving: Boolean = true,
    /** A list/unlist in flight (blocks the sheet's buttons); [actionError] surfaces a failure. */
    val actionBusy: Boolean = false,
    val actionError: String? = null,
)

/**
 * Backs the NFT gallery: every SUCCESSFUL mint in the Activity history already carries its tx hash, so the
 * freshly-minted NFTs are recovered on demand — receipt → token IDs → tokenURI/owner — with no indexer API.
 * Resolved results are CACHED ([NftCacheStore]) and rendered instantly + incrementally: a revisit shows the cached
 * grid at once while only NEW mints resolve (and owners re-check) in the background. Read-only.
 */
class NftViewModel(
    private val repository: WalletRepository,
    private val taskStore: MintTaskStore,
    private val cacheStore: NftCacheStore,
    private val listingStore: MarketListingStore,
) : ViewModel() {

    private val _ui = MutableStateFlow(NftUiState())
    val ui: StateFlow<NftUiState> = _ui.asStateFlow()

    private var refreshJob: Job? = null

    init {
        // "Listed" state is live from the store — no refresh needed to reflect a just-created/cancelled listing.
        listingStore.listings.onEach { m -> _ui.update { it.copy(listings = m) } }.launchIn(viewModelScope)
    }

    /** List [nft] on OpenSea at [priceEth] for [durationDays]. Confirm + biometric happen in the UI first. */
    fun list(nft: MintedNft, priceEth: String, durationDays: Int) {
        val owner = nft.owner ?: return
        val priceWei = priceEth.toBigDecimalOrNull()?.movePointRight(18)?.toBigInteger()
        if (priceWei == null || priceWei.signum() <= 0) { _ui.update { it.copy(actionError = "Enter a valid price") }; return }
        _ui.update { it.copy(actionBusy = true, actionError = null) }
        viewModelScope.launch {
            val r = repository.listNft(owner, nft.chain, nft.contract, nft.tokenId, priceWei, durationDays * 86_400L)
            r.onSuccess { order -> listingStore.put(order.stored(nft.chain, priceWei)) }
            _ui.update { it.copy(actionBusy = false, actionError = r.exceptionOrNull()?.message) }
        }
    }

    /** Change [nft]'s listing price: cancel the old order + relist at [priceEth]. Confirm + biometric in the UI. */
    fun editPrice(nft: MintedNft, priceEth: String, durationDays: Int) {
        val listing = _ui.value.listings[nftKey(nft)] ?: return
        val owner = nft.owner ?: return
        val priceWei = priceEth.toBigDecimalOrNull()?.movePointRight(18)?.toBigInteger()
        if (priceWei == null || priceWei.signum() <= 0) { _ui.update { it.copy(actionError = "Enter a valid price") }; return }
        _ui.update { it.copy(actionBusy = true, actionError = null) }
        viewModelScope.launch {
            val r = repository.editListingPrice(listing.toOrder(), owner, nft.chain, nft.contract, nft.tokenId, priceWei, durationDays * 86_400L)
            r.onSuccess { order -> listingStore.put(order.stored(nft.chain, priceWei)) }
            _ui.update { it.copy(actionBusy = false, actionError = r.exceptionOrNull()?.message) }
        }
    }

    /** Cancel [nft]'s listing on-chain. */
    fun unlist(nft: MintedNft) {
        val listing = _ui.value.listings[nftKey(nft)] ?: return
        _ui.update { it.copy(actionBusy = true, actionError = null) }
        viewModelScope.launch {
            val r = repository.unlistNft(listing.toOrder(), nft.chain)
            r.onSuccess { listingStore.remove(listing.key) }
            _ui.update { it.copy(actionBusy = false, actionError = r.exceptionOrNull()?.message) }
        }
    }

    fun clearActionError() = _ui.update { it.copy(actionError = null) }
    fun listingFor(nft: MintedNft): StoredListing? = _ui.value.listings[nftKey(nft)]
    private fun nftKey(nft: MintedNft) = "${nft.chain.name}:${nft.contract.lowercase()}:${nft.tokenId}"

    /** The gas fee (wei) the manage sheet shows: the on-chain cancel when [nft] is listed, else the one-time
     *  approval (ZERO once approved — the listing is just a signature). null on a read failure. */
    suspend fun estimateFeeWei(nft: MintedNft): BigInteger? {
        val listing = _ui.value.listings[nftKey(nft)]
        return if (listing != null) repository.estimateUnlistFee(listing.toOrder(), nft.chain).getOrNull()
        else nft.owner?.let { repository.estimateListFee(it, nft.chain, nft.contract).getOrNull() }
    }

    /** Refresh: instant cache publish → resolve uncached mints (newest first). Only a [manual] pull-to-refresh ALSO
     *  re-checks the owner of every already-cached NFT (an N-wide eth_call sweep); the on-enter refresh skips it, so
     *  reopening a large gallery costs zero owner reads. Guarded so passes can't stack. */
    fun refresh(manual: Boolean = false) {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            _ui.update { it.copy(resolving = true) }
            val wallets = repository.wallets()
            val mints = taskStore.tasks.first()
                .filter { it.kind == TaskKind.MINT && it.status is TaskStatus.Success && it.walletAddress != null }
                .sortedByDescending { it.createdAt }
                .take(MAX_MINTS_RESOLVED)
            cacheStore.retainOnly(mints.map { it.id }.toSet())

            // 1) Publish the cache IMMEDIATELY — the grid renders before any network work.
            val resolved = ConcurrentHashMap<String, List<MintedNft>>()
            val icons = ConcurrentHashMap(cacheStore.icons.first())
            val cached = cacheStore.cache.first()
            mints.forEach { t -> cached[t.id]?.let { resolved[t.id] = it.mapNotNull(::toMinted) } }
            publish(resolved, wallets, icons)

            // 2) Resolve mints that are UNCACHED — or cached WITHOUT images (a stalled gateway last time must not
            //    freeze placeholders in forever) — plus re-check cached owners, publishing as each lands.
            val toResolve = mints.filter { t -> resolved[t.id].let { it == null || it.isEmpty() || it.any { n -> n.imageUrl == null } } }
            val gate = Semaphore(4)
            coroutineScope {
                // Collection ICONS (the OpenSea profile image) — the cover for a drop whose art isn't revealed yet.
                // One authenticated slug lookup per collection, cached forever after.
                mints.mapNotNull { t ->
                    val chain = Chain.entries.firstOrNull { it.displayName == t.chainName } ?: return@mapNotNull null
                    Triple("${chain.name}:${t.contract.lowercase()}", t.link, t)
                }.distinctBy { it.first }
                    .filter { (key, link, _) -> !icons.containsKey(key) && link.isNotBlank() }
                    .forEach { (key, link, _) ->
                        launch {
                            gate.withPermit {
                                repository.collectionIcon(link)?.let { url ->
                                    icons[key] = url
                                    cacheStore.putIcon(key, url)
                                    publish(resolved, wallets, icons)
                                }
                            }
                        }
                    }
                toResolve.forEach { t ->
                    launch {
                        gate.withPermit {
                            val chain = Chain.entries.firstOrNull { it.displayName == t.chainName } ?: return@withPermit
                            val recent = System.currentTimeMillis() - t.createdAt < RECENT_MINT_MS
                            val nfts = repository.nftGallery.forMint(
                                chain = chain, contract = t.contract, minter = t.walletAddress!!,
                                txHash = (t.status as TaskStatus.Success).txHash,
                                collection = t.name, mintedAt = t.createdAt,
                                receiptWaitMs = if (recent) RECENT_RECEIPT_WAIT_MS else 0L,
                            )
                            val old = resolved[t.id]
                            // Never cache an empty/failed pass (next refresh retries) and never DOWNGRADE a cached
                            // entry — only replace it when the fresh pass resolved at least as many images.
                            if (nfts.isNotEmpty() && (old == null || nfts.count { it.imageUrl != null } >= old.count { it.imageUrl != null })) {
                                resolved[t.id] = nfts
                                cacheStore.put(t.id, nfts.map(::toCached))
                                publish(resolved, wallets, icons)
                            }
                        }
                    }
                }
                // Owner re-check on the fully-cached entries (1 cheap eth_call per token, no metadata re-fetch), so an
                // auto-forwarded/moved NFT's owner label stays truthful. Only on a MANUAL pull-to-refresh — the common
                // on-enter revisit skips this N-call sweep.
                if (manual) mints.filter { resolved.containsKey(it.id) && it !in toResolve }.forEach { t ->
                    launch {
                        gate.withPermit {
                            val current = resolved[t.id] ?: return@withPermit
                            val updated = current.map { nft ->
                                repository.nftGallery.ownerOf(nft.chain, nft.contract, nft.tokenId)?.let { nft.copy(owner = it) } ?: nft
                            }
                            if (updated != current) {
                                resolved[t.id] = updated
                                cacheStore.put(t.id, updated.map(::toCached))
                                publish(resolved, wallets, icons)
                            }
                        }
                    }
                }
            }
            _ui.update { it.copy(resolving = false) }
        }
    }

    private fun publish(resolved: Map<String, List<MintedNft>>, wallets: List<WalletInfo>, icons: Map<String, String>) {
        val items = resolved.values.flatten().sortedWith(compareByDescending<MintedNft> { it.mintedAt }.thenBy { it.tokenId })
        _ui.update { it.copy(items = items, wallets = wallets, icons = icons.toMap()) }
    }

    private fun toCached(n: MintedNft) = CachedNft(n.chain.name, n.contract, n.tokenId.toString(), n.collection, n.title, n.imageUrl, n.owner, n.mintedAt)
    private fun toMinted(c: CachedNft): MintedNft? {
        val chain = runCatching { Chain.valueOf(c.chainName) }.getOrNull() ?: return null
        val id = c.tokenId.toBigIntegerOrNull() ?: return null
        // Old cache entries predate the collection field — recover the name from the fallback title shape.
        val collection = c.collection.ifBlank { c.title.substringBeforeLast(" #", c.title) }
        return MintedNft(chain, c.contract, id, collection, c.title, c.imageUrl, c.owner, c.mintedAt)
    }
}

private fun String.toBigIntegerOrNull(): BigInteger? = runCatching { BigInteger(this) }.getOrNull()
