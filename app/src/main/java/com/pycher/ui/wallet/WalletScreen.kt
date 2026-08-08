package com.pycher.ui.wallet

import androidx.compose.foundation.layout.Arrangement
import com.pycher.ui.components.displayName
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pycher.di.AppViewModelProvider
import com.pycher.ui.components.PycherTopBar
import com.pycher.ui.components.SecureWhileRevealed
import com.pycher.ui.components.rememberBiometricGate
import com.pycher.ui.theme.FhText
import com.pycher.ui.theme.WarnAmber
import java.math.BigDecimal

/**
 * Wallet tab orchestrator: hoists the screen's transient UI state (which dialog/sheet is open, the
 * pending send), wires FLAG_SECURE + the snackbar effects, and routes to one state composable. The
 * home, sheets, dialogs and reveal screens live in sibling files (WalletHome/Sheets/Dialogs/Reveal).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalletScreen(
    onNavigateToMint: () -> Unit = {},
    onNavigateToMultisend: () -> Unit = {},
    onNavigateToCategories: () -> Unit = {},
    viewModel: WalletViewModel = viewModel(factory = AppViewModelProvider.Factory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // On every foreground, reconcile tasks left PENDING by an interrupted background job (e.g. an NFT auto-forward
    // whose coroutine died when the app was backgrounded mid-run) — so they can't sit Pending forever on a warm resume.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.reconcileTasks() }
    val scheme = MaterialTheme.colorScheme
    val snackbarHostState = remember { SnackbarHostState() }
    var showRestore by remember { mutableStateOf(false) }
    var showImportKey by remember { mutableStateOf(false) }
    var pendingSend by remember { mutableStateOf<Pair<String, BigDecimal>?>(null) }
    var showWallets by remember { mutableStateOf(false) }
    var exportSeedAddr by remember { mutableStateOf<String?>(null) }
    var exportKeyAddr by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var deleteTarget by remember { mutableStateOf<String?>(null) }
    var showNewWallet by remember { mutableStateOf(false) }
    var showNoCategories by remember { mutableStateOf(false) }
    var showReceive by remember { mutableStateOf(false) }
    var showSend by remember { mutableStateOf(false) }
    // Fingerprint / device-credential gate for the money/secret actions (export + Send), so a stolen unlocked
    // phone can't drain or reveal keys instantly. NOT on the mint (would wreck the FCFS speed).
    val biometricGate = rememberBiometricGate()

    // A new wallet must be filed under a category: with none yet, prompt to add one first; otherwise open the
    // New-wallet dialog (count + category). Shared by the empty-state "Create wallet" and the manager "Generate".
    val requestNewWallet = { if (state.groups.isEmpty()) showNoCategories = true else showNewWallet = true }
    // Importing a private key files the wallet under a category too — same gate: no categories → prompt to add one.
    val requestImportKey = { if (state.groups.isEmpty()) showNoCategories = true else showImportKey = true }

    // FLAG_SECURE ONLY while a seed phrase / private key is being revealed — the rest of the wallet
    // (home, address, balance, Receive QR, manager) is public and screenshottable. Shared with the Settings
    // key-export reveal so the anti-capture gate has one implementation.
    SecureWhileRevealed(state.reveal != null)
    DisposableEffect(Unit) {
        onDispose { viewModel.consumeReveal() } // a revealed seed/key must not outlive the screen
    }

    LaunchedEffect(state.error) {
        state.error?.let { snackbarHostState.showSnackbar(it); viewModel.consumeError() }
    }
    LaunchedEffect(state.txHash) {
        state.txHash?.let {
            snackbarHostState.showSnackbar("Broadcast — tx ${it.take(12)}… (pending)")
            viewModel.consumeTxHash()
        }
    }

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            PycherTopBar("Wallet") {
                // Hamburger (menu) -> wallet manager. Only on the home, not the no-wallet / reveal / busy states.
                if (state.address != null && state.reveal == null && !state.storeError && !state.isBusy) {
                    IconButton(onClick = { showWallets = true }) {
                        Icon(Icons.Outlined.Menu, contentDescription = "Wallets", tint = scheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            val reveal = state.reveal
            when {
                state.storeError ->
                    StoreErrorState(onRestore = { showRestore = true })
                reveal != null ->
                    when (reveal) {
                        is RevealedSecret.Mnemonic -> BackupReveal(reveal.phrase, onDone = viewModel::consumeReveal)
                        is RevealedSecret.PrivateKey -> PrivateKeyReveal(reveal.key, onDone = viewModel::consumeReveal)
                    }
                state.address == null ->
                    NoWallet(
                        busy = state.isBusy,
                        onCreate = requestNewWallet,
                        onRestore = { showRestore = true },
                        onImportKey = requestImportKey,
                    )
                else ->
                    WalletHome(
                        state = state,
                        onSelectChain = viewModel::selectChain,
                        onRefresh = viewModel::refresh,
                        onToggleHideBalance = viewModel::toggleHideBalance,
                        onReceive = { showReceive = true },
                        onSend = { showSend = true },
                        onMint = onNavigateToMint,
                        onMultisend = onNavigateToMultisend,
                        onDeleteTask = viewModel::deleteTask,
                    )
            }
        }
    }

    if (showRestore) {
        ImportWalletDialog(
            title = "Restore wallet",
            placeholder = "12-word seed phrase",
            confirmLabel = "Restore",
            singleLine = false,
            onDismiss = { showRestore = false },
            // Restore takes no category (groups omitted). From the store-error screen, recovery wipes the
            // unreadable store before writing the restored wallet.
            onConfirm = { value, _ -> if (state.storeError) viewModel.recover(value) else viewModel.restore(value); showRestore = false },
        )
    }
    if (showImportKey) {
        ImportWalletDialog(
            title = "Import private key",
            placeholder = "Private key (0x…)",
            confirmLabel = "Import",
            singleLine = true,
            groups = state.groups, // the imported wallet must be filed under a picked category
            onDismiss = { showImportKey = false },
            // groups is non-null here, so the dialog's confirm gate guarantees a category was chosen (never null).
            onConfirm = { value, category -> showImportKey = false; viewModel.importPrivateKey(value, category!!) },
        )
    }
    pendingSend?.let { (to, amt) ->
        // Fetch the live gas estimate when the confirm opens; the dialog shows "estimating…" until it lands.
        val feeEth by produceState<BigDecimal?>(initialValue = null, to, amt) { value = viewModel.transferFee() }
        ConfirmSendDialog(
            to = to,
            amount = amt,
            feeEth = feeEth,
            chainName = state.chain.displayName,
            onDismiss = { pendingSend = null },
            onConfirm = { pendingSend = null; biometricGate("Confirm transfer", "Verify it's you to send ETH") { viewModel.send(to, amt) } },
        )
    }
    if (showReceive) {
        ReceiveSheet(address = state.address.orEmpty(), onDismiss = { showReceive = false })
    }
    if (showSend) {
        SendSheet(
            busy = state.isBusy,
            availableEth = state.portfolio?.holdings?.firstOrNull { it.symbol == "ETH" }?.amount,
            computeMax = viewModel::maxSendable,
            onReview = { to, amt -> showSend = false; pendingSend = to to amt },
            onDismiss = { showSend = false },
        )
    }
    if (showWallets) {
        WalletManagerSheet(
            wallets = state.wallets,
            active = state.address,
            onSelect = { showWallets = false; viewModel.selectWallet(it) },
            onGenerate = { showWallets = false; requestNewWallet() },
            onImportKey = { showWallets = false; requestImportKey() },
            onRename = { addr, name -> showWallets = false; renameTarget = addr to name },
            onExportSeed = { addr -> showWallets = false; exportSeedAddr = addr },
            onExportKey = { addr -> showWallets = false; exportKeyAddr = addr },
            onDelete = { addr -> showWallets = false; deleteTarget = addr },
            onDismiss = { showWallets = false },
        )
    }
    exportSeedAddr?.let { addr ->
        ConfirmRevealDialog(
            title = "Export seed phrase",
            body = "This wallet's 12-word seed phrase will be shown so you can back it up. Anyone who sees it can take its funds — make sure no one is watching your screen.",
            confirmLabel = "Show phrase",
            onDismiss = { exportSeedAddr = null },
            onConfirm = { exportSeedAddr = null; biometricGate("Show seed phrase", "Verify it's you to reveal the seed") { viewModel.exportSeed(addr) } },
        )
    }
    exportKeyAddr?.let { addr ->
        ConfirmRevealDialog(
            title = "Export private key",
            body = "This wallet's raw private key will be shown. Anyone who has it controls its funds — your seed phrase is the safer backup. Make sure no one is watching your screen.",
            confirmLabel = "Show key",
            onDismiss = { exportKeyAddr = null },
            onConfirm = { exportKeyAddr = null; biometricGate("Show private key", "Verify it's you to reveal the key") { viewModel.exportPrivateKey(addr) } },
        )
    }
    renameTarget?.let { (addr, currentName) ->
        WalletNameDialog(
            initial = currentName,
            onDismiss = { renameTarget = null },
            onConfirm = { newName -> renameTarget = null; viewModel.rename(addr, newName) },
        )
    }
    deleteTarget?.let { addr ->
        // Resolve the live wallet so the backed-up warning copy reads current state, not a frozen snapshot.
        state.wallets.firstOrNull { it.address.equals(addr, ignoreCase = true) }?.let { wallet ->
            ConfirmRevealDialog(
                title = "Delete wallet?",
                body = "“${wallet.displayName}” will be removed from this device.",
                warning = if (wallet.backedUp)
                    "You can only restore it later from its 12-word seed phrase — without that phrase its funds are gone for good."
                else
                    "You have NOT backed up this wallet. Deleting it loses its seed forever, so any funds in it become PERMANENTLY unrecoverable. Export the seed phrase first if you might need it.",
                confirmLabel = "Delete",
                destructive = true,
                onDismiss = { deleteTarget = null },
                onConfirm = { deleteTarget = null; viewModel.deleteWallet(addr) },
            )
        }
    }
    if (showNewWallet) {
        NewWalletDialog(
            groups = state.groups,
            onDismiss = { showNewWallet = false },
            onConfirm = { count, category -> showNewWallet = false; viewModel.create(count, category) },
        )
    }
    if (showNoCategories) {
        NoCategoriesDialog(
            onDismiss = { showNoCategories = false },
            onAddCategory = { showNoCategories = false; onNavigateToCategories() },
        )
    }
}

@Composable
private fun NoWallet(busy: Boolean, onCreate: () -> Unit, onRestore: () -> Unit, onImportKey: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Outlined.AccountBalanceWallet, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(56.dp))
        Text("No wallet yet", style = MaterialTheme.typography.titleMedium, color = scheme.onSurface, modifier = Modifier.padding(top = 16.dp))
        Text(
            "Create a new Ethereum wallet on this device, or restore one from its 12-word seed phrase. Keys stay encrypted on the phone — they are never sent anywhere.",
            style = FhText.CardBody,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onCreate,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = scheme.surfaceVariant, contentColor = scheme.onSurface),
        ) {
            if (busy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp), color = scheme.onSurface)
            else Text("Create wallet")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onRestore,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onSurfaceVariant),
        ) { Text("Restore from seed phrase") }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onImportKey,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onSurfaceVariant),
        ) { Text("Import private key") }
    }
}

@Composable
private fun StoreErrorState(onRestore: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Outlined.Warning, null, tint = WarnAmber, modifier = Modifier.size(56.dp))
        Text("Wallet data unreadable", style = MaterialTheme.typography.titleMedium, color = scheme.onSurface, modifier = Modifier.padding(top = 16.dp))
        Text(
            "Your saved wallet data couldn't be read on this device. Do NOT create a new wallet — restore from your seed phrase to rebuild your existing wallet and recover its funds.",
            style = FhText.CardBody,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onRestore,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = scheme.surfaceVariant, contentColor = scheme.onSurface),
        ) { Text("Restore from seed phrase") }
    }
}
