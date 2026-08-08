package com.pycher.ui.wallet

import androidx.compose.foundation.background
import com.pycher.ui.components.shortAddress
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pycher.data.wallet.Chain
import com.pycher.data.wallet.MintTask
import com.pycher.data.wallet.TaskKind
import com.pycher.data.wallet.TaskStatus
import com.pycher.data.wallet.TokenHolding
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.JetBrainsMono
import com.pycher.ui.theme.NegRed
import com.pycher.ui.theme.PosGreen
import com.pycher.ui.theme.WarnAmber
import java.math.BigDecimal
import kotlinx.coroutines.delay
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Locale

private const val HIDDEN = "••••••"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WalletHome(
    state: WalletUiState,
    onSelectChain: (Chain) -> Unit,
    onRefresh: () -> Unit,
    onToggleHideBalance: () -> Unit,
    onReceive: () -> Unit,
    onSend: () -> Unit,
    onMint: () -> Unit,
    onMultisend: () -> Unit,
    onDeleteTask: (String) -> Unit,
) {
    val address = state.address.orEmpty()
    val activeWallet = state.wallets.firstOrNull { it.address.equals(address, ignoreCase = true) }
    var tab by remember { mutableStateOf(0) } // 0 = Tokens, 1 = Activity

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        ) {
            TotalBalanceCard(
                state = state,
                name = activeWallet?.name.orEmpty(),
                address = address,
                onSelectChain = onSelectChain,
                onToggleHideBalance = onToggleHideBalance,
                onReceive = onReceive,
                onSend = onSend,
                onMint = onMint,
                onMultisend = onMultisend,
            )
            Spacer(Modifier.height(16.dp))
            PortfolioTabs(selected = tab, onSelect = { tab = it })
            Spacer(Modifier.height(12.dp))
            if (tab == 0) TokensList(state) else ActivityList(state.tasks, onDeleteTask)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TotalBalanceCard(
    state: WalletUiState,
    name: String,
    address: String,
    onSelectChain: (Chain) -> Unit,
    onToggleHideBalance: () -> Unit,
    onReceive: () -> Unit,
    onSend: () -> Unit,
    onMint: () -> Unit,
    onMultisend: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val p = state.portfolio
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(scheme.surfaceVariant).padding(18.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("TOTAL BALANCE", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = scheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Icon(
                    if (state.hideBalance) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = "Toggle balance visibility",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp).clip(CircleShape).clickable(onClick = onToggleHideBalance),
                )
            }
            ChainPill(state.chain, onSelectChain)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            if (state.hideBalance) HIDDEN else fmtUsd(p?.totalUsd ?: BigDecimal.ZERO),
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            color = scheme.onSurface,
        )
        if (!state.hideBalance && p != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChangeBadge(p.changePct)
                Spacer(Modifier.width(8.dp))
                Text("${fmtSignedUsd(p.changeUsd)} today", style = FhText.CardMeta, color = scheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = scheme.outline)
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WalletAvatar(address, 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name.ifBlank { "Wallet" }, style = FhText.RowTitle, color = scheme.onSurface)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(shortAddress(address), style = FhText.CardMeta, color = scheme.onSurfaceVariant)
                    CopyIconButton(value = address, contentDescription = "Copy address", modifier = Modifier.size(26.dp))
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            WalletAction(Icons.Outlined.ArrowDownward, "Receive", onReceive)
            WalletAction(Icons.Outlined.ArrowUpward, "Send", onSend)
            WalletAction(Icons.Outlined.CallSplit, "Batch", onMultisend)
            WalletAction(Icons.Outlined.AutoAwesome, "Mint", onMint)
        }
    }
}

@Composable
private fun ChainPill(chain: Chain, onSelectChain: (Chain) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(scheme.background)
                .clickable { open = true }
                .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(chainColor(chain)))
            Spacer(Modifier.width(7.dp))
            Text(chain.displayName, style = FhText.CardMeta, color = scheme.onSurface)
            Spacer(Modifier.width(2.dp))
            Icon(Icons.Outlined.ExpandMore, contentDescription = "Switch network", tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Chain.entries.forEach { c ->
                DropdownMenuItem(
                    leadingIcon = { Box(Modifier.size(8.dp).clip(CircleShape).background(chainColor(c))) },
                    text = { Text(c.displayName, style = FhText.CardBody, color = scheme.onSurface) },
                    trailingIcon = { if (c == chain) Icon(Icons.Outlined.Check, contentDescription = "Active", tint = scheme.onSurface, modifier = Modifier.size(16.dp)) },
                    onClick = { open = false; if (c != chain) onSelectChain(c) },
                )
            }
        }
    }
}

@Composable
private fun ChangeBadge(pct: Double) {
    val up = pct >= 0
    val c = if (up) PosGreen else NegRed
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text("${if (up) "▲" else "▼"} ${"%.1f".format(Locale.US, kotlin.math.abs(pct))}%", color = c, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PortfolioTabs(selected: Int, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf("Tokens", "Activity").forEachIndexed { i, label ->
            val active = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) scheme.background else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = if (active) scheme.onSurface else scheme.onSurfaceVariant, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun TokensList(state: WalletUiState) {
    val scheme = MaterialTheme.colorScheme
    val holdings = state.portfolio?.holdings.orEmpty()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceVariant)) {
        if (holdings.isEmpty()) {
            Text(
                if (state.portfolio == null) "Loading balances…" else "No tokens yet. Pull down to refresh.",
                style = FhText.CardBody,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            holdings.forEachIndexed { i, h ->
                TokenRow(h, state.hideBalance)
                if (i < holdings.lastIndex) HorizontalDivider(color = scheme.outline, modifier = Modifier.padding(start = 62.dp))
            }
        }
    }
}

@Composable
private fun TokenRow(h: TokenHolding, hide: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(Color(h.colorArgb)), contentAlignment = Alignment.Center) {
            Text(h.symbol.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(h.name, style = FhText.RowTitle, color = scheme.onSurface)
            Text("${if (hide) "••••" else fmtAmount(h.amount)} ${h.symbol}", style = FhText.CardMeta, color = scheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(if (hide) "••••" else h.usdValue?.let(::fmtUsd) ?: "—", style = FhText.RowTitle, color = scheme.onSurface)
            h.change24h?.let { Text(fmtPct(it), style = FhText.CardMeta, color = if (it >= 0) PosGreen else NegRed) }
        }
    }
}

@Composable
private fun ActivityPlaceholder() {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceVariant).padding(vertical = 36.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.ReceiptLong, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(12.dp))
        Text("Activity — coming soon", style = FhText.RowTitle, color = scheme.onSurface)
        Spacer(Modifier.height(4.dp))
        Text("Your transaction history will appear here.", style = FhText.CardBody, color = scheme.onSurfaceVariant)
    }
}

/** The Activity tab — saved mint tasks newest-first, each with a status badge. */
@Composable
private fun ActivityList(tasks: List<MintTask>, onDelete: (String) -> Unit) {
    if (tasks.isEmpty()) {
        ActivityPlaceholder()
        return
    }
    val scheme = MaterialTheme.colorScheme
    val ordered = tasks.asReversed() // the store appends, so reverse for newest-first display
    var logTask by remember { mutableStateOf<MintTask?>(null) }
    // Tick to keep the relative "time ago" + any pending-snipe countdown fresh — 1s while a countdown is live
    // (needs second precision), otherwise a lazy 30s.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val liveCountdown = ordered.any { it.status == TaskStatus.Pending && it.openAtMs > now }
    LaunchedEffect(liveCountdown) {
        while (true) { delay(if (liveCountdown) 1_000L else 30_000L); now = System.currentTimeMillis() }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceVariant)) {
        ordered.forEachIndexed { i, task ->
            ActivityRow(task, now, onLog = { logTask = task }, onDelete = { onDelete(task.id) })
            if (i < ordered.lastIndex) HorizontalDivider(color = scheme.outline, modifier = Modifier.padding(horizontal = 14.dp))
        }
    }
    logTask?.let { task -> TaskLogDialog(task, onDismiss = { logTask = null }) }
}

@Composable
private fun ActivityRow(task: MintTask, nowMs: Long, onLog: () -> Unit, onDelete: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    // A Pending SNIPE waiting for its drop counts down to open; the full tx/timing detail lives in ⋮ → Log.
    val countdownMs = if (task.status == TaskStatus.Pending) task.openAtMs - nowMs else 0L
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusBadge(task.status)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(task.name, style = FhText.RowTitle, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            val meta = buildString {
                append(task.chainName); append(" · "); append(task.amount); append(task.amountSuffix)
                if (task.kind == TaskKind.MULTISEND) {
                    append(" · "); append(if (task.transport == com.pycher.data.wallet.MultisendTransport.DIRECT_TRANSFERS) "direct fanout" else "one transaction")
                }
                task.recipient?.let { append(" → "); append(shortAddress(it)) }
            }
            Text(meta, style = FhText.CardMeta, color = scheme.onSurfaceVariant)
            when (val status = task.status) {
                is TaskStatus.Failed -> Text(status.reason, style = FhText.CardMeta, color = NegRed, maxLines = 1, overflow = TextOverflow.Ellipsis)
                is TaskStatus.Partial -> Text("${status.txHashes.size} transfer${if (status.txHashes.size == 1) "" else "s"} completed · ${status.reason}", style = FhText.CardMeta, color = WarnAmber, maxLines = 2, overflow = TextOverflow.Ellipsis)
                else -> Unit
            }
        }
        Spacer(Modifier.width(10.dp))
        // Right column mirrors the finished rows' "12m ago": a pending snipe shows a compact amber countdown ("in
        // 3h 40m"), everything else its relative time — one clean line, no bulky boxes.
        when {
            countdownMs > 0L -> Text("in ${fmtCountdownShort(countdownMs)}", style = FhText.CardMeta, color = WarnAmber)
            task.createdAt > 0 -> Text(fmtRelativeTime(task.createdAt, nowMs), style = FhText.CardMeta, color = scheme.onSurfaceVariant.copy(alpha = 0.55f))
        }
        Box {
            var menuOpen by remember { mutableStateOf(false) }
            Box(Modifier.clip(CircleShape).clickable { menuOpen = true }.padding(6.dp)) {
                Icon(Icons.Outlined.MoreVert, "Task options", tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Log") },
                    leadingIcon = { Icon(Icons.Outlined.Description, contentDescription = null) },
                    onClick = { menuOpen = false; onLog() },
                )
                DropdownMenuItem(
                    text = { Text("Delete") },
                    leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
    }
}

/** Full, copyable details for one mint task — the row truncates the tx / error, this shows all of it. */
@Composable
private fun TaskLogDialog(task: MintTask, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    val log = remember(task) { buildTaskLog(task) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text(task.name, style = FhText.RowTitle, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text(log, color = scheme.onSurfaceVariant, fontFamily = JetBrainsMono, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(log)) }) {
                Text("Copy", color = scheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close", color = scheme.onSurfaceVariant) } },
    )
}

/** A readable multi-line log for a mint task — full contract/tx/error, not the row's truncated view. */
private fun buildTaskLog(task: MintTask): String {
    val statusLabel = when (task.status) {
        TaskStatus.Pending -> "Pending"
        is TaskStatus.Success -> "Success"
        is TaskStatus.Partial -> "Partial"
        is TaskStatus.Failed -> "Failed"
    }
    return buildString {
        appendLine("Status:     $statusLabel")
        task.recipient?.let {
            appendLine("Action:     ${if (task.kind == TaskKind.NFT_FORWARD) "NFT transfer" else "ETH transfer"}")
            appendLine("To:         $it")
        }
        task.nftContract?.let {
            appendLine("Collection: ${task.name}")
            appendLine("Contract:   $it")
        }
        appendLine("Chain:      ${task.chainName}")
        if (task.kind == TaskKind.MULTISEND) {
            appendLine("Transport:  ${if (task.transport == com.pycher.data.wallet.MultisendTransport.DIRECT_TRANSFERS) "Direct transfers" else "Disperse contract"}")
        }
        appendLine("Amount:     ${task.amount}${task.amountSuffix}")
        task.walletAddress?.let { appendLine("Wallet:     $it") }
        if (task.link.isNotBlank()) appendLine("Link:       ${task.link}")
        if (task.createdAt > 0) appendLine("Created:    ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date(task.createdAt))}")
        when (val st = task.status) {
            is TaskStatus.Success -> {
                appendLine()
                appendLine("tx:         ${st.txHash}")
                st.txHashes.drop(1).forEachIndexed { i, hash -> appendLine("tx[${i + 2}]:      $hash") }
                if (st.elapsedMs > 0) appendLine("Elapsed:    ${st.elapsedMs} ms")
                if (st.preflightMs > 0 || st.broadcastMs > 0) appendLine("Timing:     preflight ${st.preflightMs} ms · derive ${st.deriveMs} ms · broadcast ${st.broadcastMs} ms")
                if (st.broadcastVia.isNotBlank()) appendLine("Broadcast:  won via ${st.broadcastVia}")
            }
            is TaskStatus.Partial -> {
                appendLine()
                appendLine("Partial:    ${st.txHashes.size} transfer(s) completed")
                st.txHashes.forEachIndexed { i, hash -> appendLine("tx[${i + 1}]:      $hash") }
                appendLine("Error:      ${st.reason}")
            }
            is TaskStatus.Failed -> {
                appendLine()
                appendLine("Error:")
                append(st.reason)
            }
            TaskStatus.Pending -> Unit
        }
    }.trimEnd()
}

/** Compact countdown to a pending snipe's open — the two most significant units: "3h 40m", "40m 11s", "11s".
 *  Minimal + it reads as a duration, matching the row's relative-time style rather than bulky boxes. */
private fun fmtCountdownShort(remainingMs: Long): String {
    val total = (remainingMs / 1000).coerceAtLeast(0)
    val d = total / 86_400; val h = (total % 86_400) / 3600; val m = (total % 3600) / 60; val s = total % 60
    return when {
        d > 0 -> "${d}d ${h}h"
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m ${s}s"
        else -> "${s}s"
    }
}

/** Relative "time ago" for the Activity row (the exact time lives in ⋮ → Log): "just now", "5m ago", "2h ago",
 *  "3d ago", then an absolute date for anything older than a week. [nowMs] is ticked so it stays fresh. */
private fun fmtRelativeTime(epochMs: Long, nowMs: Long): String {
    val diff = nowMs - epochMs
    return when {
        diff < 60_000L -> "just now"
        diff < 3_600_000L -> "${diff / 60_000L}m ago"
        diff < 86_400_000L -> "${diff / 3_600_000L}h ago"
        diff < 7L * 86_400_000L -> "${diff / 86_400_000L}d ago"
        else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(java.util.Date(epochMs))
    }
}

/** Leading status badge — a colour-coded circle + icon that reads a task's outcome at a glance (green check =
 *  success, amber clock = pending, red X = failed). Replaces an inline text pill for a cleaner activity list. */
@Composable
private fun StatusBadge(status: TaskStatus) {
    val (color, icon) = when (status) {
        is TaskStatus.Success -> PosGreen to Icons.Outlined.Check
        is TaskStatus.Partial -> WarnAmber to Icons.Outlined.Warning
        is TaskStatus.Failed -> NegRed to Icons.Outlined.Close
        TaskStatus.Pending -> WarnAmber to Icons.Outlined.Schedule
    }
    Box(Modifier.size(38.dp).clip(CircleShape).background(color.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun WalletAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(scheme.background)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = scheme.onSurface, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = FhText.CardMeta, color = scheme.onSurfaceVariant)
    }
}

/** Brand dot colour per chain — shared with the Mint screen's Chain field. */
internal fun chainColor(chain: Chain): Color = when (chain) {
    Chain.ETHEREUM -> Color(0xFF627EEA)
    Chain.BASE -> Color(0xFF0052FF)
    Chain.ROBINHOOD -> Color(0xFF00A86B)
}

private val usdFormat = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
private val amountFormat = DecimalFormat("#,##0.######", DecimalFormatSymbols(Locale.US))

private fun fmtUsd(v: BigDecimal): String = "$" + usdFormat.format(v)
private fun fmtSignedUsd(v: BigDecimal): String = (if (v.signum() < 0) "-$" else "+$") + usdFormat.format(v.abs())
private fun fmtPct(p: Double): String = "%+.1f%%".format(Locale.US, p)
private fun fmtAmount(v: BigDecimal): String = amountFormat.format(v)
