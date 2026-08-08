package com.pycher.ui.wallet

import androidx.compose.animation.core.animateDpAsState
import com.pycher.ui.components.WalletRowContent
import com.pycher.ui.components.WalletCheckRow
import com.pycher.ui.components.Check
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.data.wallet.MintGas
import com.pycher.data.wallet.MintTarget
import com.pycher.data.wallet.PublicDrop
import com.pycher.data.wallet.WalletGroup
import com.pycher.data.wallet.WalletInfo
import com.pycher.data.wallet.weiToEth
import org.web3j.crypto.Keys
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.graphiteFieldColors
import com.pycher.ui.components.GroupChipsRow
import com.pycher.ui.components.displayName
import com.pycher.ui.components.fmtEthFromWei
import com.pycher.ui.components.shortAddress
import com.pycher.ui.theme.Inter
import com.pycher.ui.theme.sans
import com.pycher.ui.theme.JetBrainsMono
import com.pycher.ui.theme.NegRed

/* Brand accents that stay constant across light/dark (the toggle's "on" teal + the Base chain dot);
 * every other colour comes from MaterialTheme.colorScheme so the screen follows the app theme. */
private val MintAccent = Color(0xFF2DD4BF)

// The app's brand families (same as every other screen), so the Mint screen doesn't render in system fonts.
private val Sans = Inter
private val Mono = JetBrainsMono

/* ============================================================================
 *  Mint task screen — imported from the design's "Edit Task Mobile" mockup (a full mint-task
 *  configurator: target/chain/phase, NFT amount + price, wallets/RPC, gas + advanced knobs, and
 *  Simulate/Bundle/Send-to toggles). Opened from the wallet's Mint action. Themed via the app
 *  ColorScheme so it tracks light/dark like every other screen.
 *
 *  WIRED end-to-end: TARGET resolves an OpenSea link -> contract + chain (OpenSea API); the on-chain
 *  SeaDrop drop config (price/phase/cap) auto-fills; NETWORK picks the signing wallet + RPC; and the Mint
 *  button sends a real SeaDrop mintPublic tx behind a spend confirm. GAS/ADVANCED stay mockup for now.
 * ========================================================================== */
@Composable
fun MintScreen(
    onClose: () -> Unit = {},
    onCancel: () -> Unit = {},
    viewModel: MintViewModel = viewModel(factory = AppViewModelProvider.Factory),
) {
    val scheme = MaterialTheme.colorScheme
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val clockSync by viewModel.clockSync.collectAsStateWithLifecycle()
    var showMintConfirm by remember { mutableStateOf(false) }
    val canMint = ui.canMint
    // Shared snipe timing: the true 2s-grid open + a live chain-time tick. The open comes from the SAME VM method the
    // snipe scheduler fires against, so the countdown and the fire can't drift.
    val openTs = ui.eligibleOpenTs(clockSync?.gridOdd ?: true)
    var chainNowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(clockSync) {
        while (true) { chainNowMs = clockSync?.chainNowMs() ?: System.currentTimeMillis(); delay(250) }
    }
    // Derive preOpen so the SCREEN body only recomposes when it actually FLIPS (at open), not 4×/sec as chainNowMs
    // ticks. Keyed on openTs (re-created when the resolved drop's open changes); reads chainNowMs live inside.
    // SnipeSection reads the live clock itself (via the nowMs lambda), so only IT recomposes on each tick.
    val preOpen by remember(openTs) { derivedStateOf { openTs > 0L && openTs * 1000L - chainNowMs > 0L } }

    Column(
        Modifier
            .fillMaxSize()
            .background(scheme.background)
            .systemBarsPadding(),
    ) {
        AppBar(onClose = onClose)

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("TARGET") {
                LabeledField("Collection link", helper = "key in Settings") {
                    MintTextField(ui.link, viewModel::setLink, "https://opensea.io/collection/…")
                }
                if (ui.isResolving) {
                    Text("Resolving…", style = sans(13.sp, scheme.onSurfaceVariant), modifier = Modifier.fillMaxWidth())
                }
                ui.error?.let { e -> Text(e, style = sans(12.sp, NegRed), modifier = Modifier.fillMaxWidth()) }
                if (ui.storeUnavailable) {
                    Text(
                        "Mint records are unavailable on this build — minting is disabled to avoid an untracked spend.",
                        style = sans(12.sp, NegRed), modifier = Modifier.fillMaxWidth(),
                    )
                }
                // Chain + the on-chain SeaDrop drop config (price/cap/phase) are auto-filled from the resolve.
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LabeledField("Chain", Modifier.weight(1f)) {
                        FieldBox {
                            val chain = ui.target?.chain
                            if (chain == null) {
                                Text("—", style = sans(14.sp, scheme.onSurfaceVariant, FontWeight.Medium))
                            } else {
                                Box(Modifier.size(16.dp).clip(CircleShape).background(chainColor(chain)))
                                Spacer(Modifier.width(8.dp))
                                Text(chain.displayName, style = sans(14.sp, scheme.onSurface, FontWeight.Medium))
                            }
                        }
                    }
                    LabeledField("Mint Phase", Modifier.weight(1f)) {
                        FieldBox {
                            val resolved = ui.target != null
                            Text(if (resolved) "Public" else "—", style = sans(14.sp, if (resolved) scheme.onSurface else scheme.onSurfaceVariant, FontWeight.Medium))
                        }
                    }
                }
            }

            Section("MINT") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LabeledField("NFT Amount", Modifier.weight(1f), helper = ui.drop?.maxPerWallet?.takeIf { it > 0 }?.let { "max $it" }) {
                        MintInputBox(ui.amount, viewModel::setAmount, "1", KeyboardType.Number)
                    }
                    LabeledField("Price / NFT", Modifier.weight(1f), helper = "ETH") {
                        FieldBox {
                            val priceLabel = ui.drop?.let { if (it.mintPriceWei.signum() == 0) "Free" else weiToEth(it.mintPriceWei) } ?: "—"
                            Text(priceLabel, style = sans(14.sp, if (ui.drop != null) scheme.onSurface else scheme.onSurfaceVariant, FontWeight.Medium))
                        }
                    }
                }
            }

            Section("NETWORK") {
                // Pick wallets from a multi-select dropdown (tidy — collapses to "N selected"); each CHECKED wallet
                // then gets its own NFT-amount field below, defaulting to the form NFT Amount. Several wallets = the
                // SAME mint fired from each in parallel (own tx + nonce lock); the total cost scales per wallet.
                LabeledField(
                    "Wallets",
                    helper = ui.selectedWalletAddresses.size.takeIf { it > 0 }?.let { "$it selected" },
                ) {
                    val cap = ui.drop?.maxPerWallet
                    WalletMultiSelect(
                        wallets = ui.wallets,
                        groups = ui.groups,
                        selected = ui.selectedWalletAddresses,
                        amountOf = { ui.amountFor(it) },
                        amountValidOf = { ui.quantityFor(it) in 1..(cap ?: Int.MAX_VALUE) },
                        onToggle = viewModel::toggleWallet,
                        onSetAll = viewModel::setAllWallets,
                        onSelectGroup = viewModel::selectGroup,
                        onAmountChange = viewModel::setWalletAmount,
                    )
                }
                LabeledField("RPC Endpoint") {
                    val rpcs = ui.rpcOptions()
                    val current = rpcs.firstOrNull { it.url == ui.selectedRpc }
                    MintDropdown(
                        label = current?.label ?: "—",
                        placeholder = current == null,
                        options = rpcs.map { it.label to it.url },
                        onSelect = viewModel::setRpc,
                    )
                }
            }

            Section("GAS") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ui.simulate) {
                        // Simulate ON: gas is estimated + priced on-chain at mint time.
                        SmallField("Gas Limit", "auto", null, Modifier.weight(1f))
                        SmallField("Max Fee", "auto", "gwei", Modifier.weight(1f))
                        SmallField("Priority", "auto", "gwei", Modifier.weight(1f))
                    } else {
                        // Simulate OFF: enter EIP-1559 gas yourself (skips the estimate + gas-price read).
                        SmallField("Gas Limit", ui.gasLimit, null, Modifier.weight(1f), placeholder = "250000", onValueChange = viewModel::setGasLimit)
                        SmallField("Max Fee", ui.maxFee, "gwei", Modifier.weight(1f), placeholder = "30", onValueChange = viewModel::setMaxFee)
                        SmallField("Priority", ui.priority, "gwei", Modifier.weight(1f), placeholder = "2", onValueChange = viewModel::setPriority)
                    }
                }
            }

            SnipeSection(
                ui = ui,
                openTs = openTs,
                nowMs = { chainNowMs },
                onBias = viewModel::setArrivalBias,
                onLatency = viewModel::setOneWayLatency,
            )
        }

        Footer(
            ui.simulate, viewModel::setSimulate,
            ui.bundle, viewModel::setBundle,
            bundleSupported = ui.target?.chain?.supportsBundle == true, // greyed on Base (no builder market)
            ui.action, viewModel::setAction,
            wallets = ui.wallets,
            actionDest = ui.actionDest,
            onActionDest = viewModel::setActionDest,
            onCancel = onCancel,
            canMint = canMint,
            snipeMode = preOpen,
            // Immediate mint pre-signs during the dialog's dead time; a snipe arms on confirm instead (a pre-open
            // pre-sign of a Manual-gas tx would be fine, but a Simulate one would estimate-revert — so defer to confirm).
            onMint = { showMintConfirm = true; if (!preOpen) viewModel.startArming() },
        )
    }

    val target = ui.target
    val drop = ui.drop
    val gas = ui.mintGas
    if (showMintConfirm && target != null && drop != null && gas != null) {
        // Live gas estimate fetched when the dialog opens; shows "estimating…" until it lands (never blocks the mint).
        val gasWei by produceState<java.math.BigInteger?>(initialValue = null, showMintConfirm) { value = viewModel.estimateMintFeeWei() }
        MintConfirmDialog(
            target = target,
            drop = drop,
            totalNfts = ui.totalNfts,
            gas = gas,
            gasWei = gasWei,
            walletCount = ui.selectedWalletAddresses.size,
            snipe = preOpen,
            bundle = ui.effectiveBundle,
            onDismiss = { showMintConfirm = false; viewModel.cancelArming() },
            onConfirm = { showMintConfirm = false; viewModel.confirmMint(preOpen); onClose() },
        )
    }
}

@Composable
private fun MintTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val scheme = MaterialTheme.colorScheme
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, style = mono(12.sp, scheme.onSurfaceVariant.copy(alpha = 0.5f)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        textStyle = mono(13.sp, scheme.onSurface),
        singleLine = true,
        shape = RoundedCornerShape(11.dp),
        colors = graphiteFieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, capitalization = KeyboardCapitalization.None),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** An editable field with the SAME chrome + 38dp height as [FieldBox], so a typed value (e.g. NFT Amount)
 *  lines up with the read-only boxes beside it instead of towering over them. */
@Composable
private fun MintInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val scheme = MaterialTheme.colorScheme
    BaseBox(height = 38.dp, radius = 11.dp, padH = 13.dp) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = mono(14.sp, scheme.onSurface),
            cursorBrush = SolidColor(MintAccent),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, capitalization = KeyboardCapitalization.None),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(placeholder, style = mono(14.sp, scheme.onSurfaceVariant.copy(alpha = 0.5f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
private fun AppBar(onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .drawBottomHairline(scheme.outline)
            .padding(horizontal = 16.dp),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .size(34.dp)
                .clip(CircleShape)
                .background(scheme.surfaceVariant)
                .border(1.dp, scheme.outline, CircleShape)
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) { CloseIcon() }

        Text(
            "New Task",
            style = TextStyle(fontFamily = Sans, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface),
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                title,
                style = TextStyle(fontFamily = Sans, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp, color = scheme.onSurfaceVariant),
            )
            Box(Modifier.weight(1f).height(1.dp).background(scheme.outline))
        }
        content()
    }
}

/** Snipe STATUS panel (display-only): countdown + absolute open time (driven by the chain clock, not the device
 *  wall clock), and the editable arrival-bias + one-way-latency knobs. The action itself is the single footer
 *  button, which turns into "Arm auto-mint" while [openTs] is still in the future. */
@Composable
private fun SnipeSection(
    ui: MintUiState,
    openTs: Long,
    nowMs: () -> Long,
    onBias: (Long) -> Unit,
    onLatency: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val remainingMs = openTs * 1000L - nowMs()
    val hasDrop = openTs > 0L
    val preOpen = hasDrop && remainingMs > 0L

    // The section ALWAYS shows the same layout (OPEN + Delay + Latency) — before a drop is resolved the OPEN box just
    // reads "—", so the form doesn't appear/disappear as you paste a link.
    Section("SNIPE — AUTO-MINT AT OPEN") {
        SmallField(
            label = if (preOpen) "OPENS IN" else "OPEN",
            value = when { !hasDrop -> "—"; preOpen -> fmtCountdown(remainingMs); else -> "now" },
            unit = if (hasDrop) fmtOpenStamp(openTs, preOpen) else "resolve a drop",
            filled = hasDrop,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallField(
                "Delay (bias)", ui.arrivalBiasMs.toString(), "ms", Modifier.weight(1f), placeholder = "200",
                onValueChange = { onBias(it.filter { c -> c.isDigit() }.toLongOrNull() ?: 0L) },
            )
            SmallField("Latency", ui.oneWayLatencyMs, "ms", Modifier.weight(1f), placeholder = "auto", onValueChange = onLatency)
        }
        Text(
            when {
                !hasDrop -> "Paste a collection link above. If its mint hasn't opened yet, this arms an auto-mint the instant it does."
                !preOpen -> "Already open — the button below is Save & Mint (no arming needed)."
                ui.simulate -> "Tap Arm auto-mint below. Simulate estimates gas at open (slightly slower); set Manual gas to pre-sign for the fastest fire. Fires +${ui.arrivalBiasMs}ms after open, never early — runs even if you close this screen."
                else -> "Tap Arm auto-mint below — pre-signed with your Manual gas, fires +${ui.arrivalBiasMs}ms after open, never early. Runs even if you close this screen."
            },
            style = sans(11.sp, scheme.onSurfaceVariant),
        )
    }
}

/** Countdown "h:mm:ss" (or "mm:ss" under an hour) for [ms] remaining. */
private fun fmtCountdown(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/** The open instant as a tidy local-time stamp: "at 12:00:01" before the open, "opened 12:00:01" after — with
 *  the date appended ("· 3 Jul") only when it isn't today, so the common case stays short. */
private fun fmtOpenStamp(tsSec: Long, preOpen: Boolean): String {
    val d = java.util.Date(tsSec * 1000L)
    val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(d)
    val dayFmt = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
    val day = if (dayFmt.format(d) == dayFmt.format(java.util.Date())) ""
    else " · " + java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(d)
    return (if (preOpen) "at " else "opened ") + time + day
}

@Composable
private fun LabeledField(
    label: String,
    modifier: Modifier = Modifier,
    helper: String? = null,
    field: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (helper == null) {
            Text(label, style = sans(12.sp, scheme.onSurfaceVariant, FontWeight.Medium))
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Text(label, style = sans(12.sp, scheme.onSurfaceVariant, FontWeight.Medium))
                Text(helper, style = TextStyle(fontFamily = Mono, fontSize = 10.sp, color = scheme.onSurfaceVariant), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        field()
    }
}

@Composable
private fun FieldBox(content: @Composable RowScope.() -> Unit) =
    BaseBox(height = 38.dp, radius = 11.dp, padH = 13.dp, content = content)

@Composable
private fun SelectBox(onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) =
    BaseBox(height = 38.dp, radius = 11.dp, padH = 13.dp, onClick = onClick, content = content)

@Composable
private fun BaseBox(height: Dp, radius: Dp, padH: Dp, onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(radius)
    Row(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(scheme.surfaceVariant)
            .border(1.dp, scheme.outline, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = padH),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** A SelectBox that opens a dropdown of [options] (display label -> value); reports the chosen value via
 *  [onSelect]. Shows the [label] muted when it's a [placeholder] (nothing chosen yet). */
@Composable
private fun MintDropdown(label: String, placeholder: Boolean, options: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Box {
        SelectBox(onClick = { if (options.isNotEmpty()) open = true }) {
            Text(
                label,
                style = mono(14.sp, if (placeholder) scheme.onSurfaceVariant else scheme.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Chevron()
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (itemLabel, value) ->
                DropdownMenuItem(
                    text = { Text(itemLabel, style = sans(14.sp, scheme.onSurface)) },
                    onClick = { open = false; onSelect(value) },
                )
            }
        }
    }
}

/** Multi-select wallet picker. The field shows "N wallets selected" (or the single wallet's name); tapping it
 *  EXPANDS an INLINE rounded panel right BELOW the field (it pushes the rest of the form down within the scroll —
 *  no floating popup over the form above). The panel: a "Select all"/"Clear all" action on top, the user's wallet
 *  [groups] (Categories) as one-tap chips — tapping one selects exactly that group — then one row per wallet =
 *  a checkbox + name (tap to toggle) with the wallet's OWN NFT-amount field aligned on the right (shown only
 *  when checked; defaults to the form amount, red border if 0/over cap). Editing the amount never toggles. */
@Composable
private fun WalletMultiSelect(
    wallets: List<WalletInfo>,
    groups: List<WalletGroup>,
    selected: Set<String>,
    amountOf: (String) -> String,
    amountValidOf: (String) -> Boolean,
    onToggle: (String) -> Unit,
    onSetAll: (Boolean) -> Unit,
    onSelectGroup: (String) -> Unit,
    onAmountChange: (String, String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val label = when {
        wallets.isEmpty() -> "No wallets"
        selected.isEmpty() -> "Select wallets"
        selected.size == 1 -> wallets.firstOrNull { it.address in selected }?.let { it.displayName } ?: "1 selected"
        else -> "${selected.size} wallets selected"
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SelectBox(onClick = { if (wallets.isNotEmpty()) open = !open }) {
            Text(
                label,
                style = mono(14.sp, if (selected.isEmpty()) scheme.onSurfaceVariant else scheme.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Chevron()
        }
        if (open && wallets.isNotEmpty()) {
            val allSelected = selected.size == wallets.size
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(scheme.surfaceVariant)
                    .border(1.dp, scheme.outline, shape)
                    .padding(vertical = 6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().clickable { onSetAll(!allSelected) }.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (allSelected) "Clear all" else "Select all", style = sans(13.sp, MintAccent, FontWeight.Medium))
                }
                // One-tap group chips (Categories with at least one existing wallet). Tapping a chip selects
                // EXACTLY that group; the chip reads active while the selection matches it. Shared component —
                // the same row the Multisender checklists use.
                GroupChipsRow(
                    groups, wallets,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 2.dp),
                    isActive = { selected == it.toSet() },
                    onSelect = onSelectGroup,
                )
                wallets.forEach { w ->
                    val checked = w.address in selected
                    // Shared row (same as the Multisender checklists); the trailing slot is a FIXED-size amount box
                    // so the qty column stays aligned, editable only when the wallet is checked.
                    WalletCheckRow(
                        wallet = w, checked = checked, subtitle = null,
                        onToggle = { onToggle(w.address) },
                        trailing = {
                            Box(Modifier.width(54.dp).height(34.dp), contentAlignment = Alignment.Center) {
                                if (checked) WalletQtyField(amountOf(w.address), amountValidOf(w.address)) { onAmountChange(w.address, it) }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** A wallet's own compact NFT-amount field (number input). Red border when [valid] is false (0 or over the cap). */
@Composable
private fun WalletQtyField(amount: String, valid: Boolean, onChange: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.width(54.dp).height(34.dp).clip(shape)
            .background(scheme.background)
            .border(1.dp, if (valid) scheme.outline else NegRed, shape)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = amount,
            onValueChange = onChange,
            singleLine = true,
            textStyle = mono(13.sp, scheme.onSurface, FontWeight.Medium),
            cursorBrush = SolidColor(MintAccent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, capitalization = KeyboardCapitalization.None),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SmallField(
    label: String,
    value: String,
    unit: String?,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    placeholder: String? = null,
    onValueChange: ((String) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = sans(11.5.sp, scheme.onSurfaceVariant, FontWeight.Medium))
        val shape = RoundedCornerShape(10.dp)
        Row(
            Modifier
                .fillMaxWidth().height(38.dp).clip(shape)
                .background(scheme.surfaceVariant).border(1.dp, scheme.outline, shape)
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onValueChange == null) {
                // Read-only (mockup "auto" / fixed value).
                Text(value, style = mono(13.sp, if (filled) scheme.onSurface else scheme.onSurfaceVariant, if (filled) FontWeight.Medium else FontWeight.Normal))
                if (unit != null) {
                    Spacer(Modifier.weight(1f))
                    Text(unit, style = mono(10.sp, scheme.onSurfaceVariant))
                }
            } else {
                // Editable (manual gas).
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = mono(13.sp, scheme.onSurface, FontWeight.Medium),
                    cursorBrush = SolidColor(MintAccent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, capitalization = KeyboardCapitalization.None),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty() && placeholder != null) {
                                Text(placeholder, style = mono(13.sp, scheme.onSurfaceVariant.copy(alpha = 0.5f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            inner()
                        }
                    },
                )
                if (unit != null) Text(unit, style = mono(10.sp, scheme.onSurfaceVariant))
            }
        }
    }
}

@Composable
private fun Footer(
    simulate: Boolean, onSimulate: (Boolean) -> Unit,
    bundle: Boolean, onBundle: (Boolean) -> Unit,
    bundleSupported: Boolean,
    action: Boolean, onAction: (Boolean) -> Unit,
    wallets: List<WalletInfo>,
    actionDest: String?,
    onActionDest: (String?) -> Unit,
    onCancel: () -> Unit,
    canMint: Boolean, snipeMode: Boolean, onMint: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(scheme.surface)
            .drawTopHairline(scheme.outline)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TogglePill("Simulate", simulate, onSimulate, Modifier.weight(1f))
            TogglePill("Bundle", bundle, onBundle, Modifier.weight(1f), enabled = bundleSupported)
            TogglePill("Send to", action, onAction, Modifier.weight(1f))
        }
        // Send-to ON: pick the wallet the minted NFTs auto-forward to after each mint succeeds.
        if (action) ActionDestPicker(wallets, actionDest, onActionDest)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(13.dp))
                    .background(scheme.surfaceVariant).border(1.dp, scheme.outline, RoundedCornerShape(13.dp))
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) { Text("Cancel", style = sans(15.sp, scheme.onSurfaceVariant, FontWeight.Medium)) }
            Box(
                Modifier.weight(1.7f).height(48.dp).clip(RoundedCornerShape(13.dp))
                    .background(when { !canMint -> scheme.onSurface.copy(alpha = 0.4f); snipeMode -> MintAccent; else -> scheme.onSurface })
                    .clickable(enabled = canMint, onClick = onMint),
                contentAlignment = Alignment.Center,
            ) { Text(if (snipeMode) "Arm auto-mint" else "Save & Mint", style = sans(15.sp, scheme.background, FontWeight.SemiBold)) }
        }
    }
}

/** "Send minted NFTs to" — a single-select dropdown of the user's wallets, shown when the Send-to toggle is on.
 *  Expands an inline panel (same pattern as the wallet multi-select) so it never floats over the footer. */
@Composable
private fun ActionDestPicker(wallets: List<WalletInfo>, dest: String?, onDest: (String?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val chosen = wallets.firstOrNull { it.address.equals(dest, ignoreCase = true) }
    val label = when {
        wallets.isEmpty() -> "No wallets"
        chosen != null -> chosen.displayName
        else -> "Send minted NFTs to…"
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SelectBox(onClick = { if (wallets.isNotEmpty()) open = !open }) {
            Text(
                label,
                style = mono(14.sp, if (chosen == null) scheme.onSurfaceVariant else scheme.onSurface),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Chevron()
        }
        if (open && wallets.isNotEmpty()) {
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier.fillMaxWidth().clip(shape).background(scheme.surfaceVariant).border(1.dp, scheme.outline, shape).padding(vertical = 6.dp),
            ) {
                wallets.forEach { w ->
                    val selected = w.address.equals(dest, ignoreCase = true)
                    Row(
                        Modifier.fillMaxWidth().clickable { onDest(w.address); open = false }.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WalletAvatar(w.address, 24.dp)
                        Spacer(Modifier.width(10.dp))
                        WalletRowContent(w, null, Modifier.weight(1f))
                        if (selected) Check(true)
                    }
                }
            }
        }
    }
}

@Composable
private fun MintConfirmDialog(
    target: MintTarget,
    drop: PublicDrop,
    totalNfts: Int,
    gas: MintGas,
    gasWei: java.math.BigInteger?,
    walletCount: Int,
    snipe: Boolean,
    bundle: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // totalNfts already sums each wallet's own amount, so priceWei = price × that sum.
    val priceWei = drop.mintPriceWei.multiply(java.math.BigInteger.valueOf(totalNfts.toLong()))
    val priceLabel = if (priceWei.signum() == 0) "Free" else "${fmtEthFromWei(priceWei)} ETH"
    // Gas label: Manual = the exact worst-case reserve; Simulate = a live estimate of the EXPECTED spend (on L1 that's
    // baseFee+tip, what EIP-1559 actually charges — not the maxFee reserve). A pre-open snipe on Simulate can't be
    // estimated yet (eth_estimateGas reverts until the drop opens) — say so rather than spin on "estimating…".
    val gasLabel = if (gas is MintGas.Manual) "Gas (max)" else "Gas (est.)"
    val preOpenSimulate = snipe && gas is MintGas.Simulate
    val gasText = gasWei?.let { "~${fmtEthFromWei(it)} ETH" } ?: if (preOpenSimulate) "at open" else "estimating…"
    val totalText = gasWei?.let { "~${fmtEthFromWei(priceWei.add(it))} ETH" } ?: if (preOpenSimulate) "$priceLabel + gas at open" else "estimating…"
    val checksummed = remember(target.contract) { runCatching { Keys.toChecksumAddress(target.contract) }.getOrDefault(target.contract) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text(if (snipe) "Arm auto-mint" else "Confirm mint", style = sans(18.sp, scheme.onSurface, FontWeight.SemiBold)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    // The collection name is the headline (the dialog title already says "Confirm mint" — no need to
                    // repeat "Mint"); the count/wallets/chain fold into one quiet meta line.
                    Text(target.name, style = sans(16.sp, scheme.onSurface, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "$totalNfts NFT${if (totalNfts == 1) "" else "s"} · $walletCount wallet${if (walletCount == 1) "" else "s"} · ${target.chain.displayName}",
                        style = sans(12.sp, scheme.onSurfaceVariant),
                    )
                }

                // Inset block: the contract you're paying + the cost breakdown — grouped so it scans as one summary.
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.background).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        // The FULL checksummed contract — from the OpenSea lookup, so verify it before sending real ETH.
                        Text("CONTRACT", style = sans(9.5.sp, scheme.onSurfaceVariant, FontWeight.SemiBold))
                        Text(checksummed, style = mono(11.sp, scheme.onSurface))
                    }
                    HairlineDivider()
                    MintCostRow("Price", priceLabel, scheme.onSurfaceVariant)
                    MintCostRow(gasLabel, gasText, scheme.onSurfaceVariant)
                    HairlineDivider()
                    MintCostRow("Total (est.)", totalText, scheme.onSurface, bold = true)
                }

                Text(
                    when {
                        bundle -> "${if (snipe) "At open, mints" else "Mints"} all $walletCount wallet${if (walletCount == 1) "" else "s"} as ONE atomic bundle on ${target.chain.displayName} mainnet — real money."
                        snipe -> "Auto-mints the instant it opens — $walletCount real transaction${if (walletCount == 1) "" else "s"} on ${target.chain.displayName} mainnet."
                        else -> "Sends $walletCount real transaction${if (walletCount == 1) "" else "s"} on ${target.chain.displayName} mainnet."
                    },
                    style = sans(12.sp, NegRed),
                )
                // Bundle vs public — a compact one-line status, only on chains where Bundle applies (L1).
                if (target.chain.supportsBundle) {
                    Text(
                        if (bundle) "Bundle · all wallets in one block or none · private to Flashbots + builders · 0 gas if it doesn't land"
                        else "Public mempool · faster, but visible to bots",
                        style = sans(11.5.sp, scheme.onSurfaceVariant),
                    )
                }
            }
        },
        confirmButton = {
            OneShotConfirmButton(onConfirm) {
                Text(if (snipe) "Arm auto-mint" else "Save & Mint", style = sans(14.sp, MintAccent, FontWeight.SemiBold))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", style = sans(14.sp, scheme.onSurfaceVariant)) } },
    )
}

/** An ETH amount rounded for DISPLAY — up to 6 decimals, trailing zeros trimmed; a non-zero amount smaller than that
 *  shows "<0.000001" instead of the ugly full-precision string (e.g. the 18-decimal gas estimate). */
/** A thin hairline divider inside the mint-confirm cost block. */
@Composable
private fun HairlineDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
}

/** One label/value line of the mint cost breakdown (Price / Gas / Total). */
@Composable
private fun MintCostRow(label: String, value: String, valueColor: Color, bold: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = mono(13.sp, scheme.onSurfaceVariant), modifier = Modifier.weight(1f))
        Text(value, style = mono(13.sp, valueColor, if (bold) FontWeight.SemiBold else FontWeight.Normal))
    }
}

@Composable
private fun TogglePill(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(RoundedCornerShape(11.dp))
            .alpha(if (enabled) 1f else 0.4f)
            .background(scheme.surfaceVariant)
            .border(1.dp, scheme.outline, RoundedCornerShape(11.dp))
            .then(if (enabled) Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChange(!checked) } else Modifier)
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Label takes the remaining width (so the switch is always pinned right with a guaranteed gap) and can't
        // collide with the switch.
        Text(
            label,
            style = sans(12.sp, if (checked && enabled) scheme.onSurface else scheme.onSurfaceVariant, FontWeight.Medium),
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        MiniSwitch(checked && enabled)
    }
}

/** 32×20 track with a 14dp knob — the compact toggle used by the Simulate / Bundle / Send-to pills. */
@Composable
private fun MiniSwitch(on: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val knobX by animateDpAsState(if (on) 15.dp else 3.dp, label = "knob")
    Box(
        Modifier.width(32.dp).height(20.dp).clip(RoundedCornerShape(999.dp))
            .background(if (on) MintAccent else scheme.outline),
    ) {
        Box(Modifier.offset(x = knobX, y = 3.dp).size(14.dp).clip(CircleShape).background(scheme.onSurface))
    }
}

@Composable
private fun Chevron() {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(14.dp)) {
        val s = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        val p = Path().apply {
            moveTo(size.width * 0.25f, size.height * 0.375f)
            lineTo(size.width * 0.5f, size.height * 0.625f)
            lineTo(size.width * 0.75f, size.height * 0.375f)
        }
        drawPath(p, tint, style = s)
    }
}

@Composable
private fun CloseIcon() {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(16.dp)) {
        val w = 2.dp.toPx()
        drawLine(tint, Offset(size.width * .25f, size.height * .25f), Offset(size.width * .75f, size.height * .75f), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(tint, Offset(size.width * .75f, size.height * .25f), Offset(size.width * .25f, size.height * .75f), strokeWidth = w, cap = StrokeCap.Round)
    }
}

private fun Modifier.drawBottomHairline(color: Color) = drawBehind {
    val y = size.height - 0.5.dp.toPx()
    drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
}

private fun Modifier.drawTopHairline(color: Color) = drawBehind {
    val y = 0.5.dp.toPx()
    drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
}


private fun mono(size: TextUnit, color: Color, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Mono, fontSize = size, fontWeight = weight, color = color)
