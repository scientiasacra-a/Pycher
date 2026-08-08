# Repository Guidelines

## Project Overview

Pycher is a single-module Android app: a non-custodial Ethereum, Base, and Robinhood Chain wallet and OpenSea SeaDrop minting tool. Wallet secrets are generated, encrypted, and used on-device; there is no backend, account system, or auth server. The app also supports scheduled snipes, atomic private Ethereum bundles, multisend, NFT browsing/listing, and GitHub-based APK updates.

## Architecture & Data Flow

- **Entry and lifecycle:** `app/src/main/AndroidManifest.xml` starts `PycherApplication`, which installs `CrashLogger`, creates the singleton `di/AppContainer`, and starts `TaskRunnerService` while long-running mint/forward work is active. `MainActivity` hosts Compose and applies `PycherTheme`.
- **UI:** `ui/navigation/PycherApp.kt` owns bottom-tab and detail-route navigation. Screens in `ui/` are thin Compose functions. Each screen's ViewModel owns validation and actions, exposes immutable `UiState` through `StateFlow`, and is constructed by `di/AppViewModelProvider`.
- **Dependency injection:** Manual singleton wiring only; do not introduce Hilt, Dagger, or KSP without a deliberate architectural change. `AppContainer` owns the app coroutine scope and long-lived repositories/stores.
- **Repository/data flow:** ViewModels call `data/wallet/WalletRepository`, which delegates specialized work to `SeaDropMinter`, `Multisender`, `NftForwarder`, `BundleEngine`, `NftGallery`, and `MarketEngine`. RPC calls use web3j over OkHttp; OpenSea, CoinGecko, and GitHub use dedicated HTTP clients/services.
- **Transaction kernel:** `WalletRepository` creates exactly one shared `TxEngine`, passed to every fund-moving engine. It owns RPC warm-up/cache, per-`(chainId,address)` nonce `Mutex` locks and high-water marks, credential caching, fallback reads, broadcast hedging, and fee math. New money-moving code must reuse this instance and its nonce/fee paths.
- **Mint lifecycle:** `MintViewModel` resolves a collection and drop, validates a canonical `canMint` gate, and prewarms/arms transactions. `MintTaskRunner` runs on the app scope: persist `PENDING` first, broadcast, then record `Success`/`Failed`; this survives screen closure and prevents duplicate task IDs. Snipes use `ChainClock`, not device wall time. Bundle submissions remain atomic and private on Ethereum.
- **Persistence and secrets:** `WalletSecretStore` stores encrypted wallet secrets in Android Keystore-backed AES-GCM/DataStore. Other DataStore-backed stores hold settings, tasks, wallet groups, NFT cache, custom tokens, and listings. A corrupt wallet/task store must fail closed rather than appear empty or be overwritten.

## Key Directories

- `app/src/main/java/com/pycher/` — application entry points, crash logging, and foreground task service.
- `app/src/main/java/com/pycher/di/` — manual dependency container and ViewModel factory.
- `app/src/main/java/com/pycher/ui/` — Compose screens, ViewModels, navigation, shared components, theme, and update UI.
- `app/src/main/java/com/pycher/data/wallet/` — wallet persistence, EVM/RPC transaction engines, SeaDrop/minting, multisend, NFT handling, timing, and local task stores.
- `app/src/main/java/com/pycher/data/crypto/`, `data/settings/`, `data/update/` — encrypted storage, preferences, and self-update logic.
- `app/src/main/res/` — Android resources, themes, fonts, icons, and network security policy.
- `app/src/test/` — JVM-only unit tests mirroring production packages. There are no instrumented tests, scripts/, tools/, docs/, or examples/ directories.

## Development Commands

Set the Android Studio JDK and SDK on macOS when needed:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
```

Use the checked-in Gradle wrapper from the repository root:

```bash
./gradlew :app:assembleDebug
./gradlew :app:installDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

Run one test class or method with `--tests`, for example:

```bash
./gradlew :app:testDebugUnitTest --tests "com.pycher.data.wallet.MintGasTest"
./gradlew :app:testDebugUnitTest --tests "com.pycher.data.wallet.MintGasTest.manual converts gwei fees to wei"
```

There is no configured ktlint, detekt, Jacoco, or dedicated lint/format script. The release workflow is manual (`workflow_dispatch`) in `.github/workflows/release.yml`; it builds, verifies the APK certificate, and publishes a GitHub Release.

## Code Conventions & Common Patterns

- Follow Kotlin official style and the existing formatting/comment density. Explain **why** for nonce, concurrency, timing, security, latency, and fail-closed decisions.
- Prefer immutable `data class` UI state, `private MutableStateFlow` plus public `asStateFlow()`, and `_state.update { it.copy(...) }`. Collect flows in Compose with `collectAsStateWithLifecycle`.
- Keep Composables presentational. Put validation gates, orchestration, and coroutine actions in ViewModels or data-layer engines; reuse shared components in `ui/components/`.
- Use constructor injection through `AppContainer`/ViewModel factories. Avoid service locators, duplicate repositories, or a second `TxEngine`.
- Use structured coroutines (`viewModelScope` for screen work, the app scope for work that must survive navigation). Wrap blocking web3j/crypto/OkHttp operations in `Dispatchers.IO` or `Dispatchers.Default`; use `async` only for genuinely independent reads.
- Use `Result`/`runCatching` and user-readable failures. Money and security paths fail closed: validate before signing, record activity before spending, revalidate armed transactions, and never treat corrupt persistence as empty.
- Keep secrets out of logs and crash text. Zero decrypted byte arrays after use; preserve redacted `toString()` behavior for secret-bearing types. Never send seeds/private keys over the network.
- Preserve protocol conventions: standard BIP-44 `m/44'/60'/0'/0/0`; hand-encode critical ABI calldata as existing `SeaDrop`, `Seaport`, `Multisend`, and `TxEngine` code does, because release R8/reflection constraints make generic web3j encoders unsafe.

## Important Files

- `app/src/main/java/com/pycher/PycherApplication.kt` — process initialization and foreground-work observation.
- `app/src/main/java/com/pycher/MainActivity.kt` — Compose/biometric-compatible activity entry point.
- `app/src/main/java/com/pycher/di/AppContainer.kt` — singleton dependency graph and app scope.
- `app/src/main/java/com/pycher/data/wallet/WalletRepository.kt` — wallet façade and shared engine wiring.
- `app/src/main/java/com/pycher/data/wallet/TxEngine.kt` — load-bearing nonce, RPC, broadcast, credential, and fee kernel.
- `app/src/main/java/com/pycher/data/wallet/SeaDropMinter.kt` and `MintTaskRunner.kt` — mint assembly/execution and recorded background lifecycle.
- `app/src/main/java/com/pycher/ui/wallet/MintViewModel.kt` — canonical mint UI state, validation, prewarming, and snipe orchestration.
- `app/src/main/java/com/pycher/data/wallet/WalletSecretStore.kt` and `app/src/main/java/com/pycher/data/crypto/KeystoreCipher.kt` — encrypted secret persistence.
- `app/build.gradle.kts` — Android SDK levels, dependencies, build types, signing, and release shrinking.
- `gradle/libs.versions.toml` — pinned plugin/dependency versions; web3j is intentionally `4.8.9-android`.
- `app/proguard-rules.pro` — required web3j/Jackson/Kotlin serialization keep rules for R8 builds.
- `CLAUDE.md` — most detailed engineering guidance and critical invariants; consult it before changing wallet, mint, security, or release code.
- `README.md` — user-facing behavior, security model, and standard local commands.

## Runtime/Tooling Preferences

- Runtime: Android API 26+ (`minSdk 26`), `compileSdk`/`targetSdk 35`, JDK 17, Kotlin 2.1.0, AGP 8.7.3, and Gradle wrapper 8.11.1.
- Package/build tool: Gradle via `./gradlew`; dependencies are pinned in `gradle/libs.versions.toml`. `settings.gradle.kts` includes only `:app` and uses Google/Maven Central with `FAIL_ON_PROJECT_REPOS`.
- UI/runtime stack: Kotlin, Jetpack Compose, Material 3, AndroidX Lifecycle, Kotlin coroutines/serialization, web3j, and direct OkHttp. Retrofit entries in the version catalog are unused; do not assume a Retrofit backend.
- Network resolution: all app-owned OkHttp clients use `data/network/AppDns`; Settings can select System DNS, Cloudflare, Google, or AdGuard DoH. DoH uses numeric bootstrap IPs and fails open to the system resolver. Do not bypass `AppDns` when adding a client.
- Release signing uses gitignored `keystore.properties`; a missing file falls back to the public debug key for local builds only. Never distribute that fallback. Treat `keystore.properties.example` as a shape/template and verify its stale sample names against the actual `pycher` release workflow before using it.

## Testing & QA

- Framework: JUnit 4.13.2, JVM tests under `app/src/test/java/com/pycher/`. Tests use `@Test`, `org.junit.Assert`, descriptive backtick names, and small private factories; no mocks or fixtures are configured.
- Existing coverage focuses on pure spend-gating logic: `MintGas`, `SeaDrop` ABI/value rules, `Chain` RPC mapping, multisend address/decimal validation, and `MintUiState` quantities/gates/timing. Add deterministic JVM tests when adding pure validation, encoding, or money rules that gate a spend.
- There are no device, Compose UI, integration, network, or coverage-threshold tests. Exercise those paths manually when changing them.
- Wallet/mint changes require a release/R8 smoke test as well as debug/unit testing: web3j/Jackson reflection can fail only in minified builds. Use Robinhood/Base before Ethereum because minting and transfers spend real funds.
- For release work, bump both `versionCode` and `versionName` in `app/build.gradle.kts`; the manual workflow requires tag `vX.Y.Z` to match `versionName` and verifies the pinned signer certificate. Keep the app updater pin and workflow pin synchronized if the signing key changes.
