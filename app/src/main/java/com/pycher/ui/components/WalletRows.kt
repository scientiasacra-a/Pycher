package com.pycher.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pycher.data.wallet.WalletGroup
import com.pycher.data.wallet.WalletInfo
import com.pycher.ui.theme.sans
import com.pycher.ui.wallet.WalletAvatar

/** The graphite pill chip (asset picker, category chips, sweep toggle). [onLongClick] adds a secondary action
 *  (e.g. remove a custom token). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Chip(label: String, active: Boolean, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.clip(RoundedCornerShape(20.dp))
            .background(if (active) scheme.onSurface.copy(alpha = 0.13f) else Color.Transparent)
            .border(1.dp, scheme.outline, RoundedCornerShape(20.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) { Text(label, style = sans(13.sp, if (active) scheme.onSurface else scheme.onSurfaceVariant, FontWeight.Medium), maxLines = 1) }
}

/** The monochrome checkbox: an outlined box when off, filled with a tick when on. */
@Composable
fun Check(on: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(20.dp).clip(RoundedCornerShape(6.dp))
            .background(if (on) scheme.onSurface else Color.Transparent)
            .border(1.5.dp, if (on) scheme.onSurface else scheme.outline, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) { if (on) Text("✓", style = sans(12.sp, scheme.surface, FontWeight.Bold)) }
}

/** Wallet name (+ an optional [subtitle], e.g. its balance) — the row body every wallet list shares. */
@Composable
fun WalletRowContent(wallet: WalletInfo, subtitle: String?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier) {
        Text(wallet.displayName, style = sans(14.sp, scheme.onSurface), maxLines = 1, overflow = TextOverflow.Ellipsis)
        subtitle?.let { Text(it, style = sans(11.5.sp, scheme.onSurfaceVariant), maxLines = 1) }
    }
}

/** One checkable wallet row — check + avatar + name/[subtitle] — with an optional [trailing] control (e.g. a
 *  per-wallet amount field). The check/avatar/name area toggles; [trailing] keeps its own gestures. */
@Composable
fun WalletCheckRow(
    wallet: WalletInfo,
    checked: Boolean,
    subtitle: String?,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClick = onToggle).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Check(checked)
            Spacer(Modifier.width(12.dp)); WalletAvatar(wallet.address, 24.dp); Spacer(Modifier.width(10.dp))
            WalletRowContent(wallet, subtitle, Modifier.weight(1f))
        }
        trailing?.let { Spacer(Modifier.width(10.dp)); it() }
    }
}

/** One-tap Category chips ("<name> · <count>"): [isActive] judges a group's member addresses (post-[exclude]),
 *  [onSelect] gets the tapped group's name. Renders nothing when no group has usable members — shared by the Mint
 *  wallet picker and both Multisender checklists. */
@Composable
fun GroupChipsRow(
    groups: List<WalletGroup>,
    wallets: List<WalletInfo>,
    /** Inset applied INSIDE the scroll (AFTER horizontalScroll), so overflowing chips scroll flush to the
     *  container edge instead of clipping at the inset boundary. */
    contentPadding: PaddingValues = PaddingValues(0.dp),
    exclude: (String) -> Boolean = { false },
    isActive: (List<String>) -> Boolean,
    onSelect: (String) -> Unit,
) {
    val usable = groups.mapNotNull { g ->
        val addrs = wallets.map { it.address }.filter { it in g.members && !exclude(it) }
        if (addrs.isEmpty()) null else g.name to addrs
    }
    if (usable.isEmpty()) return // nothing renders (no phantom space)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(contentPadding), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        usable.forEach { (name, addrs) -> Chip("$name · ${addrs.size}", isActive(addrs)) { onSelect(name) } }
    }
}
