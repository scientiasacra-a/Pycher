package com.pycher.ui.multisend

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem

import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.data.wallet.Erc20Token
import com.pycher.data.wallet.WalletInfo
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.Check
import com.pycher.ui.components.Chip
import com.pycher.ui.components.CompactField
import com.pycher.ui.components.GraphiteAlertDialog
import com.pycher.ui.components.GroupChipsRow
import com.pycher.ui.components.PycherTopBar
import com.pycher.ui.components.WalletCheckRow
import com.pycher.ui.components.WalletRowContent
import com.pycher.ui.components.fmtAmount
import com.pycher.ui.components.fmtEthFromWei
import com.pycher.ui.components.rememberBiometricGate
import com.pycher.ui.components.shortAddress
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.NegRed
import com.pycher.ui.theme.sans
import com.pycher.ui.wallet.WalletAvatar
import java.math.BigDecimal

/**
 * Multisender — send to many addresses (or gather from many wallets) in one action. ONE_TO_MANY goes out in a single
 * disperse tx (one signature); MANY_TO_ONE consolidates by having each source wallet sign its own transfer. Real money
 * — the Send button is behind the device biometric.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultisenderScreen(onClose: () -> Unit, viewModel: MultisendViewModel = viewModel(factory = AppViewModelProvider.Factory)) {
    val scheme = MaterialTheme.colorScheme
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val biometricGate = rememberBiometricGate()
    var confirm by remember { mutableStateOf(false) }
    var addToken by remember { mutableStateOf(false) }

    // On a successful submit the batch runs in the background (Activity shows progress) — close the screen.
    LaunchedEffect(ui.submitted) { if (ui.submitted) onClose() }

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PycherTopBar(
                "Multisender",
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = scheme.onSurface) } },
            )
        },
        bottomBar = {
            // Insets zeroed on the Scaffold, so pad for the system nav bar (and the keyboard) here.
            Column(Modifier.fillMaxWidth().background(scheme.surface).navigationBarsPadding().imePadding().padding(16.dp)) {
                val warn = ui.error ?: ui.sendBlockReason
                warn?.let { Text(it, style = sans(12.sp, NegRed), modifier = Modifier.padding(bottom = 8.dp)) }
                SendButton(enabled = ui.canSend) { confirm = true }
            }
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ModeToggle(ui.mode, viewModel::setMode)
            NetworkPicker(ui.chain, viewModel::setChain)

            AssetPicker(ui.tokens, ui.asset, viewModel::setAsset, viewModel::removeCustomToken, onAddToken = { addToken = true })
            when (ui.mode) {
                SendMode.ONE_TO_MANY -> OneToMany(ui, viewModel)
                SendMode.MANY_TO_ONE -> ManyToOne(ui, viewModel)
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    if (confirm) {
        val n = if (ui.mode == SendMode.ONE_TO_MANY) ui.validRecipients.size else ui.sources.size
        // Live estimate (total sent + gas) fetched when the dialog opens (never blocks the send).
        val est by produceState<MultisendEstimate?>(initialValue = null, confirm) { value = viewModel.estimate() }
        GraphiteAlertDialog(
            title = "Confirm multisend",
            confirmLabel = "Send",
            onConfirm = { confirm = false; biometricGate("Confirm multisend", "Verify it's you to send funds") { viewModel.submit() } },
            onDismiss = { confirm = false },
            dismissLabel = "Cancel",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (ui.mode == SendMode.ONE_TO_MANY)
                        "Send ${ui.assetSymbol} from 1 wallet to $n recipients in ${if (ui.chain == com.pycher.data.wallet.Chain.ROBINHOOD) "$n direct transactions" else "one transaction"} on ${ui.chain.displayName}. This is real — funds leave your wallet."
                    else
                        "Send ${if (ui.sweep) "the full ${ui.assetSymbol} balance" else "${ui.amountEach} ${ui.assetSymbol}"} from $n wallet${if (n == 1) "" else "s"} to ${shortAddress(ui.destination)} on ${ui.chain.displayName}. Real transactions from each wallet.",
                    style = FhText.CardBody, color = scheme.onSurfaceVariant,
                )
                val approx = ui.mode == SendMode.MANY_TO_ONE && ui.sweep // a sweep total is an estimate (balance can move)
                EstRow("Total sent", est?.totalSent?.let { "${if (approx) "~" else ""}${fmtAmount(it)} ${ui.assetSymbol}" }, est == null)
                EstRow("Est. gas fee", est?.feeWei?.let { "~${fmtEthFromWei(it)} ETH" }, est == null)
            }
        }
    }

    if (addToken) AddTokenDialog(error = ui.error, onDismiss = { addToken = false }, onAdd = { viewModel.addCustomToken(it); addToken = false })
}

/** Paste an ERC-20 contract address to add it as a selectable asset. */
@Composable
private fun AddTokenDialog(error: String?, onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var contract by remember { mutableStateOf("") }
    GraphiteAlertDialog(
        title = "Add token",
        confirmLabel = "Add",
        onConfirm = { if (contract.isNotBlank()) onAdd(contract.trim()) },
        onDismiss = onDismiss,
        dismissLabel = "Cancel",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Paste the token's contract address on this chain.", style = FhText.CardBody, color = scheme.onSurfaceVariant)
            CompactField(contract, { contract = it.trim() }, "0x… contract", Modifier.fillMaxWidth())
            error?.let { Text(it, style = sans(12.sp, NegRed)) }
        }
    }
}

/** One label/value line of the confirm estimate — shows "estimating…" until [loading] resolves, "—" if unavailable. */
@Composable
private fun EstRow(label: String, value: String?, loading: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = sans(13.sp, scheme.onSurfaceVariant))
        Text(value ?: if (loading) "estimating…" else "—", style = sans(13.sp, scheme.onSurface, FontWeight.SemiBold))
    }
}
@Composable
private fun NetworkPicker(chain: com.pycher.data.wallet.Chain, onChain: (com.pycher.data.wallet.Chain) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Column {
        Label("NETWORK")
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant)
                .clickable { open = true }.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(chain.displayName, style = sans(14.sp, scheme.onSurface, FontWeight.Medium), modifier = Modifier.weight(1f))
                Icon(Icons.Outlined.ExpandMore, contentDescription = "Choose network", tint = scheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                com.pycher.data.wallet.Chain.entries.forEach { candidate ->
                    DropdownMenuItem(
                        text = { Text(candidate.displayName) },
                        trailingIcon = { if (candidate == chain) Icon(Icons.Outlined.Check, contentDescription = "Selected") },
                        onClick = { open = false; if (candidate != chain) onChain(candidate) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeToggle(mode: SendMode, onMode: (SendMode) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SegTab("One → Many", mode == SendMode.ONE_TO_MANY, Modifier.weight(1f)) { onMode(SendMode.ONE_TO_MANY) }
        SegTab("Many → One", mode == SendMode.MANY_TO_ONE, Modifier.weight(1f)) { onMode(SendMode.MANY_TO_ONE) }
    }
}

@Composable
private fun SegTab(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier.clip(RoundedCornerShape(9.dp)).background(if (selected) scheme.onSurface.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick).padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = sans(13.sp, if (selected) scheme.onSurface else scheme.onSurfaceVariant, FontWeight.Medium)) }
}

@Composable
private fun AssetPicker(
    tokens: List<Erc20Token>,
    selected: Erc20Token?,
    onAsset: (Erc20Token?) -> Unit,
    onRemoveToken: (Erc20Token) -> Unit,
    onAddToken: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Label("ASSET")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("ETH", selected == null) { onAsset(null) }
        tokens.forEach { t ->
            // Custom tokens can be removed with a long-press.
            Chip(t.symbol, (selected?.contract).equals(t.contract, ignoreCase = true), onLongClick = if (t.isCustom) ({ onRemoveToken(t) }) else null) { onAsset(t) }
        }
        // Minimalist "+" to add an ERC-20 by contract.
        Box(
            Modifier.clip(RoundedCornerShape(20.dp)).border(1.dp, scheme.outline, RoundedCornerShape(20.dp)).clickable(onClick = onAddToken).padding(horizontal = 13.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Outlined.Add, "Add token", tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) }
    }
}

@Composable
private fun OneToMany(ui: MultisendUiState, vm: MultisendViewModel) {
    val scheme = MaterialTheme.colorScheme
    Label("FROM")
    WalletPickerSingle(ui.wallets, ui.source, ui.balances, ui.assetSymbol, vm::setSource)
    Label("RECIPIENTS")
    // Category chips — tap one to check all of that group's wallets as recipients at once (source excluded).
    GroupChipsRow(
        ui.groups, ui.wallets,
        exclude = { it.equals(ui.source, ignoreCase = true) },
        isActive = { addrs -> addrs.all { ui.walletAmount(it) != null } },
        onSelect = vm::toggleGroupRecipients,
    )
    // Set the SAME amount for every recipient in one go (no per-wallet editing). MAX splits the balance across all
    // selected recipients.
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        CompactField(
            ui.bulkAmount, vm::setBulkAmount, "Amount for all (${ui.assetSymbol})", Modifier.weight(1f), numeric = true,
            trailing = {
                Text(
                    "MAX", style = sans(11.sp, scheme.onSurface, FontWeight.SemiBold),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(scheme.onSurface.copy(alpha = 0.10f)).clickable { vm.sendMaxForAll() }.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            },
        )
        Box(
            Modifier.clip(RoundedCornerShape(12.dp)).background(scheme.onSurface.copy(alpha = 0.10f))
                .clickable { vm.applyBulkAmount() }.padding(horizontal = 16.dp, vertical = 13.dp),
        ) { Text("Apply to all", style = sans(13.sp, scheme.onSurface, FontWeight.Medium)) }
    }
    // Default recipients = a checklist of YOUR OWN wallets (each checked one gets an amount). The source can't be a
    // recipient, so it's excluded.
    val pickable = ui.wallets.filter { !it.address.equals(ui.source, ignoreCase = true) }
    if (pickable.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceVariant)) {
            pickable.forEachIndexed { i, w ->
                val amount = ui.walletAmount(w.address)
                WalletCheckRow(
                    wallet = w, checked = amount != null, subtitle = balanceLabel(ui.balances[w.address], ui.assetSymbol),
                    onToggle = { vm.toggleWalletRecipient(w.address) },
                    trailing = if (amount != null) {
                        { CompactField(amount, { vm.updateRecipient(w.address, amount = it) }, "0.0", Modifier.width(92.dp), numeric = true, alignEnd = true) }
                    } else null,
                )
                if (i < pickable.lastIndex) HorizontalDivider(color = scheme.outline.copy(alpha = 0.5f), modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
    // Manual (external) address rows — only via "Add recipient".
    ui.manualRecipients.forEach { r ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CompactField(r.address, { vm.updateRecipient(r.id, address = it) }, "0x… address", Modifier.weight(1.6f))
            CompactField(r.amount, { vm.updateRecipient(r.id, amount = it) }, "0.0", Modifier.weight(1f), numeric = true, alignEnd = true)
            IconButton(onClick = { vm.removeRecipient(r.id) }) { Icon(Icons.Outlined.Close, "Remove", tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) }
        }
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { vm.addManual() }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(Icons.Outlined.Add, null, tint = scheme.onSurface, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Add recipient (external address)", style = sans(13.sp, scheme.onSurface, FontWeight.Medium))
    }
}

@Composable
private fun ManyToOne(ui: MultisendUiState, vm: MultisendViewModel) {
    val scheme = MaterialTheme.colorScheme
    Label("FROM WALLETS")
    // One-tap group chips (Categories with existing wallets) — a chip is active while the selection IS that group.
    GroupChipsRow(ui.groups, ui.wallets, isActive = { addrs -> ui.sources == addrs.toSet() }, onSelect = vm::selectGroup)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceVariant)) {
        ui.wallets.forEachIndexed { i, w ->
            WalletCheckRow(
                wallet = w, checked = w.address in ui.sources, subtitle = balanceLabel(ui.balances[w.address], ui.assetSymbol),
                onToggle = { vm.toggleSource(w.address) },
            )
            if (i < ui.wallets.lastIndex) HorizontalDivider(color = scheme.outline.copy(alpha = 0.5f), modifier = Modifier.padding(start = 12.dp))
        }
    }
    Label("TO")
    CompactField(ui.destination, vm::setDestination, "0x… destination", Modifier.fillMaxWidth())
    Label("AMOUNT")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("Sweep max", ui.sweep) { vm.setSweep(true) }
        Chip("Amount each", !ui.sweep) { vm.setSweep(false) }
    }
    if (!ui.sweep) {
        CompactField(ui.amountEach, vm::setAmountEach, "0.0 ${ui.assetSymbol} per wallet", Modifier.fillMaxWidth(), numeric = true)
    }
}

@Composable
private fun WalletPickerSingle(
    wallets: List<WalletInfo>,
    selected: String?,
    balances: Map<String, BigDecimal>,
    symbol: String,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val chosen = wallets.firstOrNull { it.address.equals(selected, ignoreCase = true) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant).border(1.dp, scheme.outline, RoundedCornerShape(12.dp))
                .clickable { if (wallets.isNotEmpty()) open = !open }.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (chosen == null) Text("Select wallet", style = sans(14.sp, scheme.onSurfaceVariant))
            else {
                WalletAvatar(chosen.address, 24.dp); Spacer(Modifier.width(10.dp))
                WalletRowContent(chosen, balanceLabel(balances[chosen.address], symbol), Modifier.weight(1f))
            }
        }
        if (open) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant).border(1.dp, scheme.outline, RoundedCornerShape(12.dp)).padding(vertical = 4.dp)) {
                wallets.forEach { w ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(w.address); open = false }.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        WalletAvatar(w.address, 24.dp); Spacer(Modifier.width(10.dp))
                        WalletRowContent(w, balanceLabel(balances[w.address], symbol), Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** The per-wallet balance subtitle: "0.042 ETH", or "… ETH" until the read lands. */
private fun balanceLabel(balance: BigDecimal?, symbol: String): String =
    "${balance?.let { fmtAmount(it) } ?: "…"} $symbol"

@Composable
private fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(13.dp))
            .background(if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text("Review & Send", style = sans(15.sp, scheme.background, FontWeight.SemiBold)) }
}

@Composable
private fun Label(text: String) {
    Text(text, style = sans(11.sp, MaterialTheme.colorScheme.onSurfaceVariant, FontWeight.SemiBold))
}
