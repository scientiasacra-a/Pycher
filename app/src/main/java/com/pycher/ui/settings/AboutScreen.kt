package com.pycher.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tag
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.BuildConfig
import com.pycher.R
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.GraphiteAlertDialog
import com.pycher.ui.components.HubCard
import com.pycher.ui.components.HubDivider
import com.pycher.ui.components.HubRow
import com.pycher.ui.components.PycherTopBar
import com.pycher.ui.theme.FhText

private const val RELEASES_URL = "https://github.com/scientiasacra-a/Pycher/releases"

/**
 * The About screen — a pushed detail page (back arrow → brand mark → info rows), styled after a clean library-app
 * About page in Pycher's own colours. Version / Check for updates / What's new / Open-source licenses / Privacy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onClose: () -> Unit,
    viewModel: SettingsViewModel = viewModel(factory = AppViewModelProvider.Factory),
) {
    val update by viewModel.availableUpdate.collectAsStateWithLifecycle(initialValue = null)
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    val checkFailed by viewModel.checkFailed.collectAsStateWithLifecycle()
    val lastCrash by viewModel.lastCrash.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshDiagnostics() } // pick up breadcrumbs written since app start
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showLicenses by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    var crashCopied by remember { mutableStateOf(false) }
    var diagCopied by remember { mutableStateOf(false) }
    var versionCopied by remember { mutableStateOf(false) }

    val versionLine = "Stable ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TIME})"

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PycherTopBar(
                "About",
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = scheme.onSurface)
                    }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()),
        ) {
            // Brand header — mark + name, calm and centered; the details live in the cards below.
            Column(
                Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher_foreground),
                    contentDescription = "Pycher",
                    colorFilter = ColorFilter.tint(scheme.onSurface),
                    modifier = Modifier.size(88.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text("Pycher", style = FhText.RowTitle, color = scheme.onSurface, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            }

            // App card — version + updates + release notes.
            HubCard {
                HubRow(
                    icon = Icons.Outlined.Tag,
                    title = "Version",
                    subtitle = if (versionCopied) "Copied — paste it into a bug report" else versionLine,
                    trailingIcon = Icons.Outlined.ContentCopy,
                ) { clipboard.setText(AnnotatedString("Pycher $versionLine")); versionCopied = true }
                HubDivider()
                HubRow(
                    icon = Icons.Outlined.SystemUpdate,
                    title = "Check for updates",
                    subtitle = when {
                        checking -> "Checking…"
                        update != null -> "Update ${update!!.versionName} available — tap to get it"
                        checkFailed -> "Couldn't check — tap to retry"
                        else -> "Tap to check now"
                    },
                    trailingIcon = null,
                ) { viewModel.checkForUpdates(force = true) }
                HubDivider()
                HubRow(
                    icon = Icons.Outlined.AutoAwesome,
                    title = "What's new", subtitle = "What changed in each release",
                    trailingIcon = Icons.AutoMirrored.Outlined.OpenInNew,
                ) { context.openUrl(RELEASES_URL) }
            }

            Spacer(Modifier.height(14.dp))

            // Legal card.
            HubCard {
                HubRow(
                    icon = Icons.Outlined.Code,
                    title = "Open source licenses", subtitle = "The libraries Pycher is built on",
                ) { showLicenses = true }
                HubDivider()
                HubRow(
                    icon = Icons.Outlined.Shield,
                    title = "Privacy policy", subtitle = "Your keys never leave this device",
                ) { showPrivacy = true }
            }

            // Crash card — only when the previous session actually crashed.
            lastCrash?.let { crash ->
                Spacer(Modifier.height(14.dp))
                HubCard {
                    HubRow(
                        icon = Icons.Outlined.BugReport,
                        title = if (crashCopied) "Crash log copied" else "Copy last crash log",
                        subtitle = "The previous session crashed — copy the trace to report it",
                        trailingIcon = Icons.Outlined.ContentCopy,
                    ) { clipboard.setText(AnnotatedString(crash)); crashCopied = true }
                    HubDivider()
                    HubRow(
                        icon = Icons.Outlined.DeleteOutline,
                        title = "Clear crash log", trailingIcon = null,
                    ) { viewModel.clearCrash(); crashCopied = false }
                }
            }

            // Diagnostics card — breadcrumbs (e.g. the NFT-forward trace) to help debug an issue off-device.
            diagnostics?.let { diag ->
                Spacer(Modifier.height(14.dp))
                HubCard {
                    HubRow(
                        icon = Icons.Outlined.BugReport,
                        title = if (diagCopied) "Diagnostics copied" else "Copy diagnostics",
                        subtitle = "Recent task trace — copy it to share for debugging",
                        trailingIcon = Icons.Outlined.ContentCopy,
                    ) { clipboard.setText(AnnotatedString(diag)); diagCopied = true }
                    HubDivider()
                    HubRow(
                        icon = Icons.Outlined.DeleteOutline,
                        title = "Clear diagnostics", trailingIcon = null,
                    ) { viewModel.clearDiagnostics(); diagCopied = false }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showLicenses) LicensesDialog { showLicenses = false }
    if (showPrivacy) PrivacyDialog { showPrivacy = false }
}

@Composable
private fun LicensesDialog(onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    GraphiteAlertDialog(title = "Open source licenses", confirmLabel = "Close", onConfirm = onDismiss, onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                "Pycher is built on these open-source libraries, under their respective licenses:",
                style = FhText.CardBody, color = scheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp),
            )
            LIBRARIES.forEach { (name, license) ->
                Text(name, style = FhText.RowTitle, color = scheme.onSurface, modifier = Modifier.padding(top = 6.dp))
                Text(license, style = FhText.CardBody, color = scheme.onSurfaceVariant)
            }
        }
    }
}

private val LIBRARIES = listOf(
    "Jetpack Compose · AndroidX" to "Apache License 2.0",
    "Kotlin · kotlinx.coroutines · kotlinx.serialization" to "Apache License 2.0",
    "web3j" to "Apache License 2.0",
    "OkHttp" to "Apache License 2.0",
    "Coil" to "Apache License 2.0",
    "ZXing" to "Apache License 2.0",
    "Bouncy Castle" to "Bouncy Castle License (MIT-style)",
)

@Composable
private fun PrivacyDialog(onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    GraphiteAlertDialog(title = "Privacy policy", confirmLabel = "Close", onConfirm = onDismiss, onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                "Pycher is a non-custodial wallet. Your seed phrase and private keys are generated and encrypted " +
                        "on this device (Android Keystore) and never leave it — no account, no sign-up, no analytics, " +
                        "no personal data collected or transmitted.\n\n" +
                        "The app talks to third-party services only to do its job, sending no personal data:\n" +
                        "• GitHub — check for app updates\n" +
                        "• OpenSea API — resolve a collection link to its contract (the public slug only)\n" +
                        "• Ethereum, Base, or Robinhood Chain RPC (Alchemy or public) — read balances + broadcast your transactions\n" +
                        "• CoinGecko — token prices\n\n" +
                        "Your wallet address is inherently public on-chain once you transact. Keep your seed phrase safe: " +
                        "anyone with it controls your funds.",
                style = FhText.CardBody, color = scheme.onSurfaceVariant,
            )
        }
    }
}

private fun android.content.Context.openUrl(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
