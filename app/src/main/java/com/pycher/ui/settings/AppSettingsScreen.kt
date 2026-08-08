package com.pycher.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.data.network.DnsProvider
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.GraphiteAlertDialog
import com.pycher.ui.components.HubCard
import com.pycher.ui.components.HubDivider
import com.pycher.ui.components.HubRow
import com.pycher.ui.components.PycherTopBar
import com.pycher.ui.components.graphiteFieldColors
import com.pycher.ui.components.rememberBiometricGate
import com.pycher.ui.theme.FhText
import com.pycher.ui.wallet.ConfirmRevealDialog

/** The Settings screen (pushed from More) — the app's API keys. Appearance lives on the More page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSettingsScreen(
    onClose: () -> Unit,
    viewModel: SettingsViewModel = viewModel(factory = AppViewModelProvider.Factory),
) {
    val openSeaKey by viewModel.openSeaApiKey.collectAsStateWithLifecycle()
    val alchemyKey by viewModel.alchemyApiKey.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val exportFileResult by viewModel.exportFileResult.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val snackbarHostState = remember { SnackbarHostState() }
    var showKeyDialog by remember { mutableStateOf(false) }
    var showAlchemyDialog by remember { mutableStateOf(false) }
    var showDnsDialog by remember { mutableStateOf(false) }
    var showExportFileConfirm by remember { mutableStateOf(false) }
    // Fingerprint / device-credential gate for exporting the raw keys (same gate the Wallet tab uses for its secrets).
    val biometricGate = rememberBiometricGate()

    LaunchedEffect(exportFileResult) {
        exportFileResult?.let { snackbarHostState.showSnackbar(it); viewModel.consumeExportFileResult() }
    }

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PycherTopBar(
                "Settings",
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = scheme.onSurface) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(8.dp))
            // API keys and network card — same grouped-card + tinted-chip language as More/About.
            HubCard {
                HubRow(
                    icon = Icons.Outlined.VpnKey,
                    title = "OpenSea API key",
                    subtitle = if (openSeaKey.isBlank()) "Add your key to resolve mint links" else "Added — tap to change",
                ) { showKeyDialog = true }
                HubDivider()
                HubRow(
                    icon = Icons.Outlined.Bolt,
                    title = "Alchemy RPC key",
                    subtitle = if (alchemyKey.isBlank()) "Add your key for a faster mint RPC" else "Added — tap to change",
                ) { showAlchemyDialog = true }
                HubDivider()
                HubRow(
                    icon = Icons.Outlined.Dns,
                    title = "Private DNS",
                    subtitle = "${settings.dnsProvider.label} · applies to Pycher only",
                ) { showDnsDialog = true }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Both keys are optional and stored encrypted on this device.",
                style = FhText.CardMeta, color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp),
            )

            Spacer(Modifier.height(20.dp))
            SectionLabel("Security")
            // Security card — export the raw private keys of every wallet to a plaintext .txt in Downloads,
            // biometric-gated + a loud warning (the file is unencrypted).
            HubCard {
                HubRow(
                    icon = Icons.Outlined.Download,
                    title = "Export all private keys",
                    subtitle = "Save every wallet's raw key to a .txt in Downloads — risky",
                ) { showExportFileConfirm = true }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showKeyDialog) {
        ApiKeyDialog(
            title = "OpenSea API key",
            blurb = "Used on the Mint screen to resolve a collection link to its on-chain contract. Get a free key at opensea.io/account (Developer → API keys). Only the key + the public collection slug are ever sent — never your wallet.",
            placeholder = "Paste your OpenSea API key",
            current = openSeaKey,
            onDismiss = { showKeyDialog = false },
            onSave = { viewModel.setOpenSeaApiKey(it); showKeyDialog = false },
        )
    }
    if (showAlchemyDialog) {
        ApiKeyDialog(
            title = "Alchemy RPC key",
            blurb = "A free Alchemy key gives the mint a fast, rate-limit-free private RPC for both reads and broadcast. Get one at dashboard.alchemy.com (create an app → API key). When set, an \"Alchemy\" endpoint becomes the default RPC on the Mint screen.",
            placeholder = "Paste your Alchemy API key",
            current = alchemyKey,
            onDismiss = { showAlchemyDialog = false },
            onSave = { viewModel.setAlchemyApiKey(it); showAlchemyDialog = false },
        )
    }
    if (showDnsDialog) {
        DnsProviderDialog(
            current = settings.dnsProvider,
            onSelect = { viewModel.setDnsProvider(it); showDnsDialog = false },
            onDismiss = { showDnsDialog = false },
        )
    }
    if (showExportFileConfirm) {
        ConfirmRevealDialog(
            title = "Save all keys to Downloads?",
            body = "This writes the raw private keys of ALL your wallets to a plaintext .txt file in your Downloads folder.",
            warning = "Any app with storage access — and any cloud/Drive backup — can then read them and drain every wallet. Only do this on a device you fully control, store the file offline, and delete it from Downloads afterwards.",
            confirmLabel = "Save file",
            destructive = true,
            onDismiss = { showExportFileConfirm = false },
            onConfirm = {
                showExportFileConfirm = false
                biometricGate("Save all private keys", "Verify it's you to export all keys") {
                    viewModel.exportAllKeysToFile { writeKeysToDownloads(context, it) }
                }
            },
        )
    }
}

/** A small all-caps section label above a card group. */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = FhText.CardMeta,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 24.dp, bottom = 8.dp),
    )
}

/** A reusable "paste an API key" dialog (OpenSea, Alchemy, …) — title + explanatory [blurb] + a single field. */
@Composable
private fun ApiKeyDialog(
    title: String,
    blurb: String,
    placeholder: String,
    current: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var key by remember { mutableStateOf(current) }
    GraphiteAlertDialog(
        title = title,
        confirmLabel = "Save", onConfirm = { onSave(key.trim()) },
        dismissLabel = "Cancel", onDismiss = onDismiss,
    ) {
        Column {
            Text(blurb, style = FhText.CardBody, color = scheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                placeholder = { Text(placeholder, color = scheme.onSurfaceVariant.copy(alpha = 0.5f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = graphiteFieldColors(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
@Composable
private fun DnsProviderDialog(
    current: DnsProvider,
    onSelect: (DnsProvider) -> Unit,
    onDismiss: () -> Unit,
) {
    GraphiteAlertDialog(
        title = "Private DNS",
        confirmLabel = "Done",
        onConfirm = onDismiss,
        onDismiss = onDismiss,
    ) {
        Column {
            Text(
                "Only Pycher uses this resolver. DoH failures fall back to the device DNS.",
                style = FhText.CardBody,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            DnsProvider.entries.forEach { provider ->
                HubRow(
                    icon = Icons.Outlined.Dns,
                    title = provider.label,
                    subtitle = provider.description,
                    trailingIcon = if (provider == current) Icons.Outlined.Check else null,
                    onClick = { onSelect(provider) },
                )
            }
        }
    }
}
