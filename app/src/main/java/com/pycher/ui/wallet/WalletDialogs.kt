package com.pycher.ui.wallet

import android.view.WindowManager
import com.pycher.data.wallet.WalletGroup
import com.pycher.ui.components.Chip
import com.pycher.ui.components.fmtAmount
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pycher.ui.components.graphiteFieldColors
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.JetBrainsMono
import com.pycher.ui.theme.WarnAmber
import java.math.BigDecimal

/**
 * Paste-a-secret dialog used to import a wallet — a seed phrase (multi-line) or a private key
 * (single-line). The pasted value's real validation happens in the repository, which derives the
 * address and surfaces any error; the dialog only gates the confirm button on non-blank input.
 */
/** The single-select category chips shared by [ImportWalletDialog] and [NewWalletDialog]: a "Category" label + a
 *  height-capped, scrollable FlowRow of group chips (so a long category list can't push the dialog buttons off-screen).
 *  Tapping a chip files the new/imported wallet(s) under exactly that category. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryPicker(groups: List<WalletGroup>, selected: String?, onSelect: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Spacer(Modifier.height(16.dp))
    Text("Category", style = FhText.CardMeta, color = scheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    FlowRow(
        modifier = Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        groups.forEach { g -> Chip(g.name, active = selected == g.name) { onSelect(g.name) } }
    }
}

@Composable
internal fun ImportWalletDialog(
    title: String,
    placeholder: String,
    confirmLabel: String,
    singleLine: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (value: String, category: String?) -> Unit,
    // Non-null → the user MUST pick a category (chips shown); its name is passed to [onConfirm]. Null → no category
    // (Restore, including the store-error recovery path, which must never be gated behind categories).
    groups: List<WalletGroup>? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var value by remember { mutableStateOf("") }
    // Auto-select the sole category (when required) so a one-category user isn't forced into a pointless extra tap.
    var category by remember { mutableStateOf(groups?.singleOrNull()?.name) }
    val ready = value.isNotBlank() && (groups == null || category != null)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
        text = {
            SecureDialogWindow() // a seed/private key is typed here — block screenshots + screen recording
            Column {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    placeholder = { Text(placeholder, color = scheme.onSurfaceVariant.copy(alpha = 0.5f)) },
                    shape = RoundedCornerShape(12.dp),
                    colors = graphiteFieldColors(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (groups != null) CategoryPicker(groups, category) { category = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (ready) onConfirm(value, category) }, enabled = ready) {
                Text(confirmLabel, color = if (ready) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.5f))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = scheme.onSurfaceVariant) } },
    )
}

/** Set FLAG_SECURE on the host DIALOG window (a Compose dialog has its OWN window, so the Activity's FLAG_SECURE
 *  does NOT cover it). Call inside a dialog whose content includes a secret (e.g. a typed seed phrase / key). */
@Composable
private fun SecureDialogWindow() {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.parent as? DialogWindowProvider)?.window
        window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { } // the dialog window is destroyed on dismiss, so no explicit clear is needed
    }
}

/**
 * A confirm button that fires [onConfirm] at most once: `enabled = !fired` blocks a tap after recomposition,
 * the inner `if (!fired)` blocks a second tap landing in the same frame before it. The single home for the
 * no-double-broadcast / no-double-reveal guard every money or destructive confirm dialog relies on.
 */
@Composable
internal fun OneShotConfirmButton(onConfirm: () -> Unit, content: @Composable RowScope.() -> Unit) {
    var fired by remember { mutableStateOf(false) }
    TextButton(enabled = !fired, onClick = { if (!fired) { fired = true; onConfirm() } }, content = content)
}

@Composable
internal fun ConfirmSendDialog(
    to: String,
    amount: BigDecimal,
    feeEth: BigDecimal?, // live gas estimate; null while it loads (an estimate must never block a send)
    chainName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text("Confirm transfer", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
        text = {
            Column {
                Text("To", style = FhText.CardMeta, color = scheme.onSurfaceVariant)
                Text(to, fontFamily = JetBrainsMono, fontSize = 12.5.sp, color = scheme.onSurface, modifier = Modifier.padding(top = 4.dp))
                // What actually leaves the wallet: the amount + the network's gas fee, live-estimated. The amount
                // appears ONLY here (no duplicate intro line), and the chain shows as a plain Network row.
                Spacer(Modifier.height(14.dp))
                SendBreakdownRow("Network", chainName)
                SendBreakdownRow("Amount", "${fmtAmount(amount)} ETH")
                SendBreakdownRow("Network fee (est.)", feeEth?.let { "~${fmtAmount(it)} ETH" } ?: "estimating…")
                SendBreakdownRow("Total (est.)", feeEth?.let { "~${fmtAmount(amount + it)} ETH" } ?: "estimating…", bold = true)
            }
        },
        confirmButton = {
            OneShotConfirmButton(onConfirm) {
                Text("Send", color = scheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = scheme.onSurfaceVariant) } },
    )
}

/** One label/value line of the transfer cost breakdown (Amount / Network fee / Total). */
@Composable
private fun SendBreakdownRow(label: String, value: String, bold: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 3.dp)) {
        Text(label, style = FhText.CardMeta, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            value, style = FhText.CardMeta,
            color = if (bold) scheme.onSurface else scheme.onSurfaceVariant,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/**
 * Confirm dialog for a sensitive action: a neutral [body], an optional amber [warning] line, and a
 * confirm button tinted red when [destructive]. Covers the export-reveal confirms and the (destructive)
 * delete-wallet confirm from one place.
 */
@Composable
internal fun ConfirmRevealDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    warning: String? = null,
    destructive: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
        text = {
            Column {
                Text(body, style = FhText.CardBody, color = scheme.onSurfaceVariant)
                if (warning != null) Text(warning, style = FhText.CardBody, color = WarnAmber, modifier = Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = {
            OneShotConfirmButton(onConfirm) {
                Text(confirmLabel, color = if (destructive) scheme.error else scheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = scheme.onSurfaceVariant) } },
    )
}

@Composable
internal fun WalletNameDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text("Wallet name", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = graphiteFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) {
                Text("Save", color = if (name.isNotBlank()) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.5f))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = scheme.onSurfaceVariant) } },
    )
}

/**
 * New-wallet dialog: how many to generate (1–20) and — REQUIRED — which category to file them under. The caller
 * opens this only once at least one category exists (otherwise it shows [NoCategoriesDialog]); confirm stays
 * disabled until BOTH a valid count and a category are chosen, so a wallet is never created uncategorised.
 */
@Composable
internal fun NewWalletDialog(
    groups: List<WalletGroup>,
    onDismiss: () -> Unit,
    onConfirm: (count: Int, category: String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var count by remember { mutableStateOf("1") }
    // Auto-select the sole category so a one-category user isn't forced into a pointless extra tap (confirm ready).
    var category by remember { mutableStateOf(groups.singleOrNull()?.name) }
    val n = count.toIntOrNull()?.takeIf { it in 1..20 }
    val ready = n != null && category != null
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text("New wallet", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
        text = {
            Column {
                OutlinedTextField(
                    value = count,
                    onValueChange = { v -> count = v.filter { it.isDigit() }.take(2) },
                    label = { Text("Number of wallets (1–20)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = graphiteFieldColors(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                CategoryPicker(groups, category) { category = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (ready) onConfirm(n!!, category!!) }, enabled = ready) {
                Text("Create", color = if (ready) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.5f))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = scheme.onSurfaceVariant) } },
    )
}

/** Shown when the user tries to add a wallet but has no categories yet: a wallet must be filed under one, so this
 *  routes them to create a category first ([onAddCategory] navigates to the Categories screen). */
@Composable
internal fun NoCategoriesDialog(onDismiss: () -> Unit, onAddCategory: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surfaceVariant,
        title = { Text("Add a category first", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface) },
        text = {
            Text(
                "Every wallet is filed under a category. Create a category first, then you can add a wallet to it.",
                style = FhText.CardBody, color = scheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(onClick = onAddCategory) {
                Text("Add category", color = scheme.onSurface, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = scheme.onSurfaceVariant) } },
    )
}
