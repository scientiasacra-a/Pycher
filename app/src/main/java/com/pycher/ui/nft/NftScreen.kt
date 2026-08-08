package com.pycher.ui.nft

import androidx.activity.compose.BackHandler
import androidx.compose.material3.ModalBottomSheet
import com.pycher.data.wallet.StoredListing
import com.pycher.ui.components.Chip
import com.pycher.ui.components.CompactField
import com.pycher.ui.components.fmtAmount
import com.pycher.ui.components.rememberBiometricGate
import com.pycher.ui.theme.NegRed
import java.math.BigDecimal
import java.math.BigInteger
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import com.pycher.ui.components.fmtEthFromWei
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.pycher.data.wallet.MintedNft
import com.pycher.data.wallet.WalletInfo
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.PycherTopBar
import com.pycher.ui.components.displayName
import com.pycher.ui.components.shortAddress
import com.pycher.ui.theme.sans

/** One collection group at the gallery's top level: its NFTs plus the ready-made cover/name. */
private data class CollectionGroup(val key: String, val name: String, val nfts: List<MintedNft>) {
    val cover: MintedNft? get() = nfts.firstOrNull { it.imageUrl != null } ?: nfts.firstOrNull()
    val chainName: String get() = nfts.first().chain.displayName
}

/**
 * NFT gallery — grouped by COLLECTION: the top level shows one card per collection (cover + count); tapping it
 * opens that collection's full grid. Data comes straight from the Activity history's tx hashes (receipt →
 * token IDs → tokenURI), no indexer. Read-only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NftScreen(viewModel: NftViewModel = viewModel(factory = AppViewModelProvider.Factory)) {
    val scheme = MaterialTheme.colorScheme
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val biometricGate = rememberBiometricGate()
    var openKey by remember { mutableStateOf<String?>(null) } // the collection being viewed (null = top level)
    var selected by remember { mutableStateOf<MintedNft?>(null) } // the NFT whose manage sheet is open

    // Refresh on every tab ENTER (guarded in the VM), so a mint fired moments ago shows up right away —
    // the cached grid still renders instantly while only the new mint resolves.
    LaunchedEffect(Unit) { viewModel.refresh() }

    // Group per collection: same contract on the same chain = one collection. Memoized on the item list, so the
    // groupBy + map + sort doesn't re-run on every recomposition (ui emits on many non-item changes, e.g. listing state).
    val groups = remember(ui.items) {
        ui.items
            .groupBy { "${it.chain.name}:${it.contract.lowercase()}" }
            .map { (key, nfts) -> CollectionGroup(key, nfts.first().collection.ifBlank { shortAddress(nfts.first().contract) }, nfts) }
            .sortedByDescending { g -> g.nfts.maxOf { it.mintedAt } }
    }
    val open = groups.firstOrNull { it.key == openKey }

    // System back closes the open collection first (back to the collection level), not the tab.
    BackHandler(enabled = open != null) { openKey = null }

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PycherTopBar(
                title = open?.name ?: "NFTs",
                navigationIcon = {
                    if (open != null) {
                        IconButton(onClick = { openKey = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = scheme.onSurface) }
                    }
                },
            )
        },
    ) { pad ->
        // Pull down from the top to refresh (no toolbar button); the indicator also shows while the on-enter
        // background resolution is still running.
        PullToRefreshBox(
            isRefreshing = ui.resolving && groups.isNotEmpty(),
            onRefresh = { viewModel.refresh(manual = true) },
            modifier = Modifier.fillMaxSize().padding(pad),
        ) {
            when {
                ui.resolving && groups.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = scheme.onSurface)
                }
                groups.isEmpty() -> Box(
                    // Scrollable so the pull-to-refresh gesture works on the empty state too.
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "No minted NFTs yet.\nSuccessful mints from Activity show up here.",
                        style = sans(14.sp, scheme.onSurfaceVariant), textAlign = TextAlign.Center,
                    )
                }
                open != null -> NftGrid(open.nfts, ui.wallets, ui.icons[open.key], ui.listings) { selected = it } // one collection
                else -> CollectionGrid(groups, ui.icons) { openKey = it }
            }
        }
    }

    // Tap an NFT → manage sheet (list on OpenSea / unlist).
    selected?.let { nft ->
        val listing = ui.listings["${nft.chain.name}:${nft.contract.lowercase()}:${nft.tokenId}"]
        // Fetch the gas estimate once the sheet opens (re-fetch if it flips listed↔unlisted).
        val feeWei by produceState<BigInteger?>(initialValue = null, nft.tokenId, listing != null) { value = viewModel.estimateFeeWei(nft) }
        ManageSheet(
            nft = nft,
            listing = listing,
            isMine = ui.wallets.any { it.address.equals(nft.owner, ignoreCase = true) },
            busy = ui.actionBusy, error = ui.actionError, feeWei = feeWei,
            onList = { price, days -> biometricGate("List on OpenSea", "Verify it's you to sign the listing") { viewModel.list(nft, price, days) } },
            onEditPrice = { price, days -> biometricGate("Update price", "Verify it's you to re-sign the listing") { viewModel.editPrice(nft, price, days) } },
            onUnlist = { biometricGate("Unlist", "Verify it's you to cancel the listing") { viewModel.unlist(nft) } },
            onDismiss = { viewModel.clearActionError(); selected = null },
        )
    }
}

/** Top level: one card per collection — cover image, name, "N NFT · chain". */
@Composable
private fun CollectionGrid(groups: List<CollectionGroup>, icons: Map<String, String>, onOpen: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(groups, key = { it.key }) { g ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceVariant)
                    .clickable { onOpen(g.key) },
            ) {
                // Revealed art wins; else the collection's OpenSea icon with a "Not revealed" badge; else a
                // generic placeholder.
                val art = g.cover?.imageUrl
                val icon = icons[g.key]
                CardImage(art ?: icon, badge = "Not revealed".takeIf { art == null && icon != null }, caption = "Not revealed")
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(g.name, style = sans(13.sp, scheme.onSurface, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${g.nfts.size} NFT${if (g.nfts.size == 1) "" else "s"} · ${g.chainName}",
                        style = sans(11.sp, scheme.onSurfaceVariant), maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Inside a collection: every NFT it holds (tap one to list/unlist). */
@Composable
private fun NftGrid(nfts: List<MintedNft>, wallets: List<WalletInfo>, icon: String?, listings: Map<String, StoredListing>, onSelect: (MintedNft) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(nfts, key = { "${it.chain.name}:${it.contract}:${it.tokenId}" }) { nft ->
            val listed = listings["${nft.chain.name}:${nft.contract.lowercase()}:${nft.tokenId}"] != null
            NftCard(nft, wallets, icon, listed) { onSelect(nft) }
        }
    }
}

@Composable
private fun NftCard(nft: MintedNft, wallets: List<WalletInfo>, icon: String? = null, listed: Boolean = false, onClick: () -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceVariant).clickable(onClick = onClick),
    ) {
        CardImage(
            nft.imageUrl ?: icon,
            badge = if (listed) "Listed" else "Not revealed".takeIf { nft.imageUrl == null && icon != null },
            caption = "#${nft.tokenId}",
        )
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(nft.title, style = sans(13.sp, scheme.onSurface, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${nft.chain.displayName} · ${ownerLabel(nft.owner, wallets)}",
                style = sans(11.sp, scheme.onSurfaceVariant), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Bottom sheet to list an owned NFT on OpenSea (price + duration) or cancel an existing listing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManageSheet(
    nft: MintedNft,
    listing: StoredListing?,
    isMine: Boolean,
    busy: Boolean,
    error: String?,
    feeWei: BigInteger?,
    onList: (price: String, days: Int) -> Unit,
    onEditPrice: (price: String, days: Int) -> Unit,
    onUnlist: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var price by remember { mutableStateOf("") }
    var days by remember { mutableStateOf(7) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = scheme.surface) {
        Column(Modifier.fillMaxWidth().padding(20.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(nft.title, style = sans(17.sp, scheme.onSurface, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            when {
                listing != null -> {
                    val currentEth = fmtAmount(BigDecimal(BigInteger(listing.priceWei)).movePointLeft(18))
                    // Pre-fill with the current price so "edit" reads as a starting point.
                    LaunchedEffect(listing.key) { if (price.isBlank()) price = currentEth; days = 7 }
                    Text("Listed for $currentEth ETH on OpenSea.", style = sans(13.sp, scheme.onSurfaceVariant))
                    CompactField(price, { price = it }, "New price (ETH)", Modifier.fillMaxWidth(), numeric = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1 to "1 day", 7 to "7 days", 30 to "30 days").forEach { (d, label) -> Chip(label, days == d) { days = d } }
                    }
                    // Changing price cancels the old order on-chain (gas) then relists (gasless signature).
                    GasRow("Est. gas fee", feeWei?.let { "~${fmtEthFromWei(it)} ETH · re-list · ${nft.chain.displayName}" })
                    SheetButton("Update price", enabled = !busy && price.isNotBlank() && price != currentEth) { onEditPrice(price, days) }
                    SheetButton("Unlist", enabled = !busy, secondary = true, onClick = onUnlist)
                }
                !isMine -> Text(
                    "This NFT is held by another wallet — only the wallet that owns it can list it.",
                    style = sans(13.sp, scheme.onSurfaceVariant),
                )
                else -> {
                    CompactField(price, { price = it }, "Price (ETH)", Modifier.fillMaxWidth(), numeric = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1 to "1 day", 7 to "7 days", 30 to "30 days").forEach { (d, label) ->
                            Chip(label, days == d) { days = d }
                        }
                    }
                    // Listing itself is a gasless signature; the only gas is the one-time collection approval (0 once done).
                    val gasLabel = when {
                        feeWei == null -> null
                        feeWei.signum() == 0 -> "None — approved, just a signature"
                        else -> "~${fmtEthFromWei(feeWei)} ETH · one-time approval · ${nft.chain.displayName}"
                    }
                    GasRow("Est. gas fee", gasLabel)
                    SheetButton("List on OpenSea", enabled = !busy && price.isNotBlank()) { onList(price, days) }
                }
            }
            if (busy) Text("Working… (an approval may need to confirm first)", style = sans(12.sp, scheme.onSurfaceVariant))
            error?.let { Text(it, style = sans(12.sp, NegRed)) }
        }
    }
}

/** A label/value gas line in the manage sheet ("estimating…" until the estimate lands). */
@Composable
private fun GasRow(label: String, value: String?) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = sans(12.5.sp, scheme.onSurfaceVariant))
        Text(value ?: "estimating…", style = sans(12.5.sp, scheme.onSurface, FontWeight.Medium))
    }
}

@Composable
private fun SheetButton(label: String, enabled: Boolean, secondary: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val base = Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(13.dp))
    if (secondary) {
        Box(
            base.border(1.dp, scheme.outline, RoundedCornerShape(13.dp)).clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = sans(15.sp, scheme.onSurface, FontWeight.SemiBold)) }
    } else {
        Box(
            base.background(if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.4f)).clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = sans(15.sp, scheme.background, FontWeight.SemiBold)) }
    }
}

/** Square artwork slot: the image when it resolved (with an optional [badge] pill — e.g. "Not revealed" over a
 *  collection icon standing in for unrevealed art), else a quiet monochrome image icon + [caption]. */
@Composable
private fun CardImage(imageUrl: String?, badge: String? = null, caption: String? = null) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().aspectRatio(1f).background(scheme.onSurface.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            badge?.let {
                Text(
                    it, style = sans(10.5.sp, scheme.surface, FontWeight.SemiBold),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(8.dp)).background(scheme.onSurface.copy(alpha = 0.75f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Outlined.Image, contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(38.dp),
                )
                caption?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = sans(11.5.sp, scheme.onSurfaceVariant), maxLines = 1)
                }
            }
        }
    }
}

/** Who holds the NFT now: one of the user's own wallets by name, an external short address, or unknown. */
private fun ownerLabel(owner: String?, wallets: List<WalletInfo>): String {
    if (owner == null) return "owner unknown"
    val mine = wallets.firstOrNull { it.address.equals(owner, ignoreCase = true) }
    return mine?.displayName ?: shortAddress(owner)
}
