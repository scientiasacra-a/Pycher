package com.pycher.di

import android.content.Context
import com.pycher.data.crypto.KeystoreCipher
import com.pycher.data.settings.SettingsRepository
import com.pycher.data.update.UpdateRepository
import com.pycher.data.wallet.ChainClock
import com.pycher.data.wallet.MintTaskRunner
import com.pycher.data.wallet.MintTaskStore
import com.pycher.data.wallet.SntpClient
import com.pycher.data.wallet.CustomTokenStore
import com.pycher.data.wallet.MarketListingStore
import com.pycher.data.wallet.NftCacheStore
import com.pycher.data.wallet.WalletGroupStore
import com.pycher.data.wallet.WalletRepository
import com.pycher.data.wallet.WalletSecretStore
import com.pycher.ui.update.ApkInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Lightweight manual dependency container — created once in [com.pycher.PycherApplication].
 *
 * Deliberately no Hilt/Dagger: keeps the build free of annotation processors (KSP), so the project
 * syncs and compiles with zero extra plugins.
 *
 * Pycher is a self-contained, non-custodial wallet: keys are generated + encrypted on-device and
 * never leave it, so there is no backend, no auth, and no network stack here — just the wallet, the
 * saved-mint store, and the theme preference.
 */
class AppContainer(context: Context) {

    val settings: SettingsRepository = SettingsRepository(context.applicationContext)

    // Long-lived app scope: outlives any single screen. Used for fire-and-forget work — a mint that
    // must finish after the Mint screen closes. Private — the only off-container consumer (the mint)
    // goes through [mintTaskRunner], so the scope stays encapsulated.
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Keystore-backed AES-GCM cipher. Encrypts the wallet seed + the OpenSea/Alchemy API keys at rest.
    private val walletCrypto: KeystoreCipher = KeystoreCipher(context.applicationContext)

    // Non-custodial Ethereum wallet — fully local (keys encrypted on-device, never sent anywhere).
    val walletRepository: WalletRepository =
        WalletRepository(WalletSecretStore(context.applicationContext, walletCrypto))

    // Saved mint tasks — a plain local DataStore (nothing secret), shared by the Mint screen.
    val mintTaskStore: MintTaskStore = MintTaskStore(context.applicationContext)

    // Wallet groups (Categories) — labels only, shared by the Categories screen and the Mint wallet picker.
    val walletGroupStore: WalletGroupStore = WalletGroupStore(context.applicationContext)

    // User-added ERC-20 tokens (by contract) — used by the Multisender asset picker.
    val customTokenStore: CustomTokenStore = CustomTokenStore(context.applicationContext)

    // Resolved NFT-gallery entries (display data only) — instant grid on revisit, only new mints re-resolve.
    val nftCacheStore: NftCacheStore = NftCacheStore(context.applicationContext)

    // Listings the app created on OpenSea (so an NFT shows "Listed" and can be cancelled with the exact order).
    val marketListingStore: MarketListingStore = MarketListingStore(context.applicationContext)

    // Chain-clock for the snipe: tracks the Base sequencer's time off the warm RPC (never the device wall clock),
    // so an auto-fire lands the instant the drop opens. App-scoped so it survives the Mint screen closing.
    val chainClock: ChainClock = ChainClock(appScope, SntpClient()) { url -> walletRepository.latestBlock(url) }

    // Runs a saved mint to completion on [appScope] (survives the Mint screen closing). Owns the
    // PENDING -> Success/Failed lifecycle and the no-duplicate-broadcast guard.
    val mintTaskRunner: MintTaskRunner = MintTaskRunner(walletRepository, mintTaskStore, appScope, chainClock)

    // In-app self-updater: checks the project's GitHub Releases and installs a newer APK (no Play Store).
    // Fully local — talks only to GitHub over HTTPS, never sees any wallet data. The repository fetches +
    // verifies; [apkInstaller] does the Activity-launching install (kept out of the data layer).
    val updateRepository: UpdateRepository = UpdateRepository(context.applicationContext)

    val apkInstaller: ApkInstaller = ApkInstaller(context.applicationContext)
}
