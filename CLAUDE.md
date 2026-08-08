# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Pycher is a **non-custodial Ethereum + Base + Robinhood Chain wallet and OpenSea SeaDrop mint/snipe tool** for Android
(`com.pycher`). Keys are generated and encrypted on-device and never leave it — there is **no backend, no
account, no auth server**. The whole app talks only to public JSON-RPC nodes, CoinGecko, the OpenSea API, and
GitHub (self-update) over outbound HTTPS. Kotlin · Jetpack Compose · Material 3 · MVVM · web3j.

## Build, run, test

The Android SDK path in `local.properties` may be stale; the reliable path is env vars (macOS):

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"

./gradlew :app:assembleDebug          # debug APK
./gradlew :app:installDebug           # install on a connected device/emulator (minSdk 26)
./gradlew :app:testDebugUnitTest      # JVM unit tests (the money-critical pure logic)
./gradlew :app:assembleRelease        # R8-minified release build — SEE the release-build warning below

# single test class / method:
./gradlew :app:testDebugUnitTest --tests "com.pycher.data.wallet.MintGasTest"
./gradlew :app:testDebugUnitTest --tests "com.pycher.data.wallet.MintGasTest.manual converts gwei fees to wei"
```

Toolchain: AGP 8.7.3 · Kotlin 2.1.0 · Gradle 8.11.1 · compileSdk/targetSdk 35 · minSdk 26 · JDK 17. Dependencies
are pinned in `gradle/libs.versions.toml`. web3j is pinned to `4.8.9-android` (later `-android` builds are
POM-only and break the compile). OkHttp is used **directly** — there is no Retrofit despite it being in the
version catalog.

**⚠️ Always smoke-test wallet/mint changes on a `release` (R8-minified) build, not just debug.** web3j and
Jackson decode JSON-RPC via reflection; R8 stripping their generic signatures breaks decoding **only in
release** (silent `LinkedHashMap cannot be cast to …` at runtime). The rules that prevent this live in
`app/proguard-rules.pro` — read its comments before touching web3j usage or that file.

**⚠️ Minting/sending spends real ETH and gas.** Test on Robinhood/Base before Ethereum L1. `SeaDropMinter`,
`TxEngine`, `Multisender`, `NftForwarder`, `MarketEngine` all move real money.

## Architecture

**Entry & DI (manual, no Hilt/Dagger/KSP):**
- `PycherApplication` builds one `di/AppContainer` (all singletons) and owns the long-lived app `CoroutineScope`.
  It starts `TaskRunnerService` (a foreground service) whenever `mintTaskRunner.activeWork` is true so a
  backgrounded app can't kill an in-flight mint / post-mint NFT forward.
- `MainActivity` is a `FragmentActivity` (required by `BiometricPrompt`) hosting all Compose UI.
- `di/AppViewModelProvider` is the `ViewModelProvider.Factory` that constructs every ViewModel from the
  container: `viewModel(factory = AppViewModelProvider.Factory)` in screens.

**UI (Compose + MVVM):** `ui/navigation/PycherApp.kt` defines 3 bottom tabs (Wallet / NFTs / More) plus
back-stack **detail routes** (mint, multisend, categories, statistics, app_settings, about) that hide the bottom
bar. Each screen pairs with a `ViewModel` exposing a single immutable `…UiState` via `StateFlow`, collected with
`collectAsStateWithLifecycle`. The ViewModel holds *all* logic + the `canMint`-style validation gates; the
Composable is thin. Shared UI primitives live in `ui/components/` (`GraphiteUi` surface card, `Format` address
truncation, `CompactField`, `WalletRows`, `BiometricGate`) — reuse these rather than re-styling.

**Data layer (`data/`):** `WalletRepository` is the façade the ViewModels call. It owns simple request/response
wallet ops (create/import/restore/export/portfolio/send) and thin-delegates the latency-critical mint to
`SeaDropMinter`. Secrets are persisted by `WalletSecretStore` (encrypted seed/key in a DataStore) via
`KeystoreCipher` (hardware-backed AES-256-GCM, StrongBox/TEE when available). `data/settings/` holds
non-secret preferences; `data/update/` is the GitHub self-updater; several small stores
(`MintTaskStore`, `WalletGroupStore`, `CustomTokenStore`, `NftCacheStore`, `MarketListingStore`) are plain
non-secret DataStores.

### The single shared `TxEngine` — the load-bearing invariant

`TxEngine` is the **one transaction kernel**: warm RPC client cache, per-`(chainId,address)` nonce
serialization (a `Mutex` lock + a high-water-mark), the decrypted-credentials cache, sequential-fallback reads,
the parallel-hedge broadcast, and all fee math. **Exactly one instance** is created in `WalletRepository` and
shared by `SeaDropMinter`, `Multisender`, `NftForwarder`, and plain `sendEth`. This sharing is *load-bearing*: a
mint, a multisend, an NFT forward, and a plain send from the same wallet can never sign a colliding nonce
because they all serialize through the same lock and advance the same HWM. **Any new fund-moving feature MUST
run on this same `TxEngine` instance** — never build a second one or bypass `nonceLock`/`effectiveNonce`.

Nonce state is keyed `"chainId:address"` (the same EOA has independent nonce sequences on Ethereum vs Base). The
HWM bridges a `PENDING` read that lags our own just-broadcast tx; it has a TTL (20s public, 360s for private
Flashbots sends that stay pending ~25 blocks) so a dropped tx auto-recovers instead of stranding later mints.

### The mint fast path

The FCFS mint is optimized to ~300–400ms (one network round trip). It works by moving everything off the
tap-to-broadcast path:
- **Prewarm** on wallet/RPC select (`prewarmCredentials` derives the ~0.5s BIP-39/44 key; `prewarmRpc` opens a
  keep-alive socket). Driven from `MintViewModel`.
- **Arm-ahead**: `armMint` does all reads + the EIP-7702 guard + signing *during the confirm dialog* and returns
  an `ArmedTx`. `mint()` then just re-validates the nonce under the lock and broadcasts.
- A **fingerprint** of every tx-determining input guards the armed tx — a stale/mismatched arm can never be
  broadcast as the wrong spend; it falls back to a fresh build.
- **Snipe** (`runSnipe` + `awaitFire` in `MintTaskRunner`): schedules the broadcast against `ChainClock`
  (interpolated sequencer time, *never* the device wall clock) so the tx arrives just after the drop opens and
  **provably never before** it (an early include reverts and burns the armed nonce).

Mints run fire-and-forget on the app scope via `MintTaskRunner`, so they finish after the Mint screen closes and
the outcome lands in the wallet's Activity tab.

## Critical invariants (money & security — fail closed)

These span multiple files and are easy to break silently. Preserve them:

- **Never spend without an Activity record.** `MintTaskRunner` calls `taskStore.add(task)` *before* any
  broadcast and aborts if the store is quarantined — so a spend always leaves a trackable row.
- **A corrupt wallet store must never read as "empty".** `WalletSecretStore.read` throws
  `WalletStoreCorruptException` on an unparseable list; a `save` would otherwise overwrite and orphan real funds.
- **`markBackedUp` atomicity.** Export-all derives *every* key before flagging any wallet backed up, so a
  partial failure never falsely marks a wallet backed up (a fund-loss trap).
- **EIP-7702 guard.** A mint refuses a wallet delegated to a contract (a clean EOA returns code `0x`); the read
  fails closed.
- **Private (Flashbots) sends never touch a public RPC** — for the broadcast *or the reads around it*
  (`eth_estimateGas` leaks mint intent). Reads restrict to the selected RPC; the broadcast goes to the Protect
  endpoint only. The nonce is reserved *before* the send because a private tx has no on-chain rescue.
- **One source for every money number.** Fee buffers (`SEND_FEE_BUFFER_TENTHS`, etc.) are shared constants so
  the confirm dialog's estimate equals what the send actually reserves/pays. Don't recompute fees ad hoc.
- **Standard BIP-44 path** `m/44'/60'/0'/0/0` for both create and restore (see `WalletKeyGen` — web3j's default
  helper uses a non-standard path and would derive a different, un-portable address).
- **Hand-encoded ABI, deliberately.** `Seaport`, `Multisend`, `SeaDrop`, and `TxEngine.l1DataFee` encode
  calldata by hand rather than using web3j's `FunctionEncoder`/`TypeReference`/`StructuredDataEncoder`, because
  R8 strips those in release. Follow that style for new on-chain calls.
- **Zero decrypted secrets.** `loadSecret`/`loadCredentials` callers zero the plaintext bytes after use; seed/key
  data classes override `toString()` so nothing leaks via a log or crash trace.

## Release, signing & versioning

- Release signing reads a **gitignored** `keystore.properties` (see `keystore.properties.example`). Without it
  the release build falls back to the public debug key — fine for local builds, **never** for distribution.
- The app self-updates from GitHub Releases (`UpdateRepository`), verifying **fail-closed** that a downloaded APK
  is `com.pycher` signed with the pinned cert `RELEASE_CERT_SHA256`. If you ever rotate the signing key, update
  that constant **and** the matching pin in `.github/workflows/release.yml` in the *same* release.
- Bump both `versionCode` and `versionName` in `app/build.gradle.kts` per release; the release tag `vX.Y.Z` must
  match `versionName` (CI guards this). Releases are normally built locally; `release.yml` is a manual
  (`workflow_dispatch`) fallback.
- Commit messages follow `Short summary — v0.1.NNN` (see `git log`).

## Conventions

- **Match the existing comment density.** This codebase documents the *why* — especially the non-obvious
  concurrency, nonce, latency, and fail-closed decisions above. New code in the data layer should explain its
  invariants the same way rather than leaving them implicit.
- Every app-owned OkHttp client must use `data/network/AppDns`. The resolver is process-wide and selected in Settings;
  DoH uses hardcoded numeric bootstrap IPs and falls back to system DNS on failure. Do not resolve a DoH provider
  hostname through the system resolver or create a client that bypasses `AppDns`.
- Tests are **JVM unit tests only** (`app/src/test/`), covering pure money logic (`MintGas`, `SeaDrop`,
  `Chain`, `MultisendValidation`, `MintUiState`). There are no instrumented/device tests. Add tests here when
  you add a pure validation/encoding rule that gates a spend.
