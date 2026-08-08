package com.pycher.ui.wallet

import android.content.ClipData
import com.pycher.ui.components.fmtAmount
import com.pycher.ui.components.shortAddress
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pycher.data.wallet.WalletInfo
import com.pycher.ui.components.graphiteCard
import com.pycher.ui.components.graphiteFieldColors
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.JetBrainsMono
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SendSheet(
    busy: Boolean,
    availableEth: BigDecimal?,
    computeMax: suspend () -> BigDecimal?,
    onReview: (String, BigDecimal) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var to by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var maxLoading by remember { mutableStateOf(false) }
    val parsedAmount = amount.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Send ETH", style = FhText.RowTitle, color = scheme.onSurface, modifier = Modifier.padding(bottom = 14.dp))
            OutlinedTextField(
                value = to,
                onValueChange = { to = it },
                label = { Text("Recipient address (0x…)") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = graphiteFieldColors(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = amount,
                onValueChange = { amount = it },
                label = { Text("Amount (ETH)") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = graphiteFieldColors(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                // Live balance under the field, and a Max that fills balance − the transfer's gas fee (a fresh
                // on-chain read, matching the send's own pre-check — so a Max send won't bounce on gas).
                supportingText = availableEth?.let { { Text("Available: ${fmtAmount(it)} ETH", style = FhText.CardMeta, color = scheme.onSurfaceVariant) } },
                trailingIcon = {
                    TextButton(
                        enabled = !maxLoading && !busy,
                        onClick = {
                            scope.launch {
                                maxLoading = true
                                computeMax()?.let { max -> amount = fmtAmount(max) }
                                maxLoading = false
                            }
                        },
                    ) {
                        if (maxLoading) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp), color = scheme.onSurfaceVariant)
                        else Text("Max", color = scheme.onSurface, fontWeight = FontWeight.SemiBold)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { parsedAmount?.let { onReview(to.trim(), it) } },
                enabled = !busy && to.isNotBlank() && parsedAmount != null,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = scheme.surfaceVariant, contentColor = scheme.onSurface),
            ) {
                if (busy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp), color = scheme.onSurface)
                else Text("Review & send")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReceiveSheet(address: String, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Receive", style = FhText.RowTitle, color = scheme.onSurface)
            Text(
                "Scan this code or share your address to receive ETH and tokens on Ethereum, Base and other EVM networks.",
                style = FhText.CardBody,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp, bottom = 16.dp),
            )
            // Build the QR off the main thread (a 262k-pixel bitmap) so the Receive sheet's slide-in stays smooth;
            // reserve the 176dp box so the white card doesn't resize when the code lands.
            val qr by produceState<ImageBitmap?>(null, address) {
                value = withContext(Dispatchers.Default) { qrBitmap(address, 512).asImageBitmap() }
            }
            Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(14.dp)) {
                Box(Modifier.size(176.dp)) {
                    qr?.let { Image(it, contentDescription = "Address QR code", modifier = Modifier.matchParentSize()) }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                address,
                fontFamily = JetBrainsMono,
                fontSize = 13.sp,
                color = scheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().graphiteCard(),
            )
            Spacer(Modifier.height(12.dp))
            CopyButton(value = address, label = "Copy address", modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * Wallet manager — opened from the account chip: switch between wallets, generate a new one, and reach
 * each wallet's per-row ⋮ menu (copy address, export seed phrase, export private key). Consolidates the
 * old account dropdown + gear menu into one panel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WalletManagerSheet(
    wallets: List<WalletInfo>,
    active: String?,
    onSelect: (String) -> Unit,
    onGenerate: () -> Unit,
    onImportKey: () -> Unit,
    onRename: (String, String) -> Unit,
    onExportSeed: (String) -> Unit,
    onExportKey: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Wallets", style = FhText.RowTitle, color = scheme.onSurface, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp))
            wallets.forEach { w ->
                WalletManagerRow(
                    wallet = w,
                    active = w.address.equals(active, ignoreCase = true),
                    onSelect = { onSelect(w.address) },
                    onCopy = { clipboard.setText(AnnotatedString(w.address)) },
                    onRename = { onRename(w.address, w.name) },
                    onExportSeed = { onExportSeed(w.address) },
                    onExportKey = { onExportKey(w.address) },
                    onDelete = { onDelete(w.address) },
                )
            }
            ManagerAction(Icons.Outlined.Add, "Generate new wallet", scheme.onSurface, onGenerate)
            ManagerAction(Icons.Outlined.Download, "Import private key", scheme.onSurface, onImportKey)
        }
    }
}

@Composable
private fun WalletManagerRow(
    wallet: WalletInfo,
    active: Boolean,
    onSelect: () -> Unit,
    onCopy: () -> Unit,
    onRename: () -> Unit,
    onExportSeed: () -> Unit,
    onExportKey: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect)
            .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
    ) {
        WalletAvatar(wallet.address, 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (wallet.name.isBlank()) {
                Text(shortAddress(wallet.address), fontFamily = JetBrainsMono, fontSize = 14.sp, color = scheme.onSurface)
            } else {
                Text(wallet.name, fontSize = 14.sp, color = scheme.onSurface)
                Text(shortAddress(wallet.address), fontFamily = JetBrainsMono, fontSize = 12.sp, color = scheme.onSurfaceVariant)
            }
        }
        if (active) Icon(Icons.Outlined.Check, contentDescription = "Active", tint = scheme.onSurface, modifier = Modifier.size(18.dp))
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Outlined.MoreVert, contentDescription = "Wallet options", tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Copy address", style = FhText.CardBody, color = scheme.onSurface) },
                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onCopy() },
                )
                DropdownMenuItem(
                    text = { Text("Rename", style = FhText.CardBody, color = scheme.onSurface) },
                    leadingIcon = { Icon(Icons.Outlined.Edit, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onRename() },
                )
                if (wallet.hasSeed) {
                    DropdownMenuItem(
                        text = { Text("Export seed phrase", style = FhText.CardBody, color = scheme.onSurface) },
                        leadingIcon = { Icon(Icons.Outlined.Description, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) },
                        onClick = { menuOpen = false; onExportSeed() },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Export private key", style = FhText.CardBody, color = scheme.onSurface) },
                    leadingIcon = { Icon(Icons.Outlined.Key, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onExportKey() },
                )
                DropdownMenuItem(
                    text = { Text("Delete wallet", style = FhText.CardBody, color = scheme.error) },
                    leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = scheme.error, modifier = Modifier.size(18.dp)) },
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
    }
}

@Composable
private fun ManagerAction(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, style = FhText.CardBody, color = tint)
    }
}

/** Copy [value] to the system clipboard. When [sensitive] (a seed phrase / private key), mark the clip sensitive
 *  — Android 13+ then keeps it out of the clipboard preview + history — and auto-clear it after ~60s if it is
 *  still the current clip (a copied secret must not linger for any other app to read via getPrimaryClip). */
internal fun copyToClipboard(context: Context, value: String, sensitive: Boolean) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(if (sensitive) "secret" else "Pycher", value).apply {
        if (sensitive) description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true) // ClipDescription.EXTRA_IS_SENSITIVE (API 33+)
        }
    }
    cm.setPrimaryClip(clip)
    if (sensitive) Handler(Looper.getMainLooper()).postDelayed({
        val current = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
        if (current == value) { // only clear OUR secret, never something the user copied afterwards
            if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }, 60_000)
}

/** Icon-only copy button that flips to a check for ~1.5s after a tap — same feedback as [CopyButton].
 *  Pass [sensitive] = true for a seed/private key so the clip is marked sensitive + auto-cleared. */
@Composable
internal fun CopyIconButton(value: String, contentDescription: String, modifier: Modifier = Modifier, sensitive: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    IconButton(onClick = { copyToClipboard(context, value, sensitive); copied = true }, modifier = modifier) {
        Icon(
            if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
            contentDescription = contentDescription,
            tint = if (copied) scheme.onSurface else scheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** Outlined copy button that flips to "Copied" for ~1.5s after a tap — in-app feedback with no toast.
 *  Pass [sensitive] = true for a seed/private key so the clip is marked sensitive + auto-cleared. */
@Composable
internal fun CopyButton(value: String, label: String, modifier: Modifier = Modifier, sensitive: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    OutlinedButton(
        onClick = { copyToClipboard(context, value, sensitive); copied = true },
        modifier = modifier,
        border = BorderStroke(1.dp, scheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onSurfaceVariant),
    ) {
        Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (copied) "Copied" else label)
    }
}

/** Render [content] as a black-on-white QR bitmap (for the Receive address). */
private fun qrBitmap(content: String, sizePx: Int): Bitmap {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
    // Fill an IntArray and bulk-write once — 262k per-pixel setPixel() JNI calls were the slow part.
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) {
        val row = y * sizePx
        for (x in 0 until sizePx) {
            pixels[row + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
    }
    return Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        .apply { setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx) }
}
