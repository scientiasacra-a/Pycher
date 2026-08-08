# Pycher

[![Download APK](https://img.shields.io/badge/Download-APK-000000?style=for-the-badge&logo=android&logoColor=white)](https://github.com/scientiasacra-a/Pycher/releases/latest)

[![Latest release](https://img.shields.io/github/v/release/scientiasacra-a/Pycher?sort=semver&label=release&color=000000)](https://github.com/scientiasacra-a/Pycher/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/scientiasacra-a/Pycher/total?label=downloads&color=000000)](https://github.com/scientiasacra-a/Pycher/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B-000000?logo=android&logoColor=white)](https://github.com/scientiasacra-a/Pycher/releases/latest)

**Pycher is a non-custodial Android wallet and NFT minting tool for Ethereum, Base, and Robinhood Chain.**
Resolve an OpenSea collection, review the on-chain mint details, and submit from one or more wallets.
For scheduled drops, Pycher can prepare a transaction in advance and broadcast it as soon as the drop opens.

Wallets are generated, encrypted, and used entirely on-device. Pycher has no backend, account system, or login.

## Capabilities

### Wallet
- Create wallets (12-word BIP-39 seed) or import one via seed phrase / private key; hold as many as you like.
  Each new wallet is filed under a **category** you pick, so the Mint / Multisend forms can one-tap select a whole group.
- ETH + ERC-20 balances with live USD prices, send with a **Max** button and a clear
  *amount + gas = total* breakdown, QR receive screen.
- Seed reveal, key export, and Send sit behind your device's biometric / screen-lock prompt.

### NFT minting
- Resolve an OpenSea collection link to its on-chain contract and mint through **SeaDrop** on Ethereum, Base, or Robinhood Chain.
- Review the contract address and estimated *mint price + gas = total* before signing.
- Choose **Simulate** for a live gas estimate or **Manual** for explicit EIP-1559 fee caps.
- Persist mint tasks before broadcast so work can finish after the screen closes and every result appears in **Activity**.

### Scheduled sniping
- Prepare a transaction before a drop opens and broadcast it at the chain's opening time, with an optional arrival delay.
- Use the live chain clock rather than device wall time; the scheduler never intentionally fires before the drop opens.

### Private Ethereum bundles
- Mint from multiple wallets as one atomic Flashbots bundle: all transactions land together or none do.
- Bundle reads stay on the selected private RPC, keeping the mint intent out of the public mempool before inclusion.

### Performance
- Pre-signing, credential caching, and warmed RPC connections reduce the critical path to the broadcast hop.
- Robinhood broadcasts the same signed transaction in parallel through the selected RPC, public fallback, and official sequencer endpoint; the first accepted submission wins.

### Additional features
- **Wallet:** multiple wallets, wallet categories, ETH and ERC-20 balances, USD pricing, Max send, and QR receive.
- **NFT tools:** gallery browsing, NFT forwarding, OpenSea listings, and collection metadata.
- **Settings:** API keys, encrypted preferences, appearance, statistics, update management, and biometric-gated private-key export.

## Security model

| What | How |
|---|---|
| Key generation & signing | web3j, entirely on-device (BIP-39/44, EIP-155 / EIP-1559) |
| Keys at rest | AES-GCM via Android Keystore; seed + API keys encrypted in DataStore; `allowBackup=false` |
| Sensitive actions | Seed reveal, key export, and Send require biometric / device credential |
| Screen capture | Secret-reveal screens set `FLAG_SECURE` (no screenshots / recording) |
| Updates | Fail-closed: the downloaded APK must be `com.pycher` signed with the pinned certificate, and Android re-checks the signature at install |
| Network | Outbound HTTPS only (cleartext blocked); no storage, location, contacts, or camera permissions — even the key-file export uses MediaStore, which needs none |

**Non-custodial means non-custodial:** the 12-word seed you write down at creation is the only
backup. Lose it and the funds are gone — Pycher cannot recover it.

## Architecture

Kotlin · Jetpack Compose · Material 3 · MVVM · manual DI (`di/AppContainer`) — no Hilt/KSP.

| Concern | Choice |
|---|---|
| UI | Compose + Material 3; bottom nav (Wallet / More) with Mint, Settings, About, Statistics as detail routes |
| State | `ViewModel` + `StateFlow` + `collectAsStateWithLifecycle` |
| Chain | web3j JSON-RPC over OkHttp; EIP-1559 on Ethereum and Robinhood Chain, legacy gas on Base; atomic Flashbots bundles for private Ethereum mints |
| Mint path | Arm-ahead pre-signing, per-address nonce locks, parallel-hedge broadcast on supported public RPCs / atomic multi-wallet bundle on Ethereum |
| Prices & lookup | CoinGecko (prices) + OpenSea API (collection → contract), each on its own OkHttp client |

## Build & run

Requires Android Studio (or the Android SDK + JDK 17+).

```bash
# From Android Studio: open the project and Run ▶ on a device/emulator (minSdk 26).

# From the command line:
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"   # macOS
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew :app:assembleDebug          # build the debug APK
./gradlew :app:installDebug           # install on a connected device/emulator
./gradlew :app:testDebugUnitTest      # run the mint-logic unit tests
```

Toolchain: AGP 8.7.3 · Kotlin 2.1.0 · Gradle 8.11.1 · compileSdk/targetSdk 35 · minSdk 26.

Release signing reads a gitignored `keystore.properties` (see `keystore.properties.example`);
without it the release build falls back to the public debug key — fine for local builds, never
for distribution.

## Important considerations

- Minting sends real transactions and spends real gas. Test on Robinhood Chain or Base before using an Ethereum mainnet drop.
- Snipe timing depends on network conditions; the Delay and Latency controls are provided for tuning.
- Validate a release/R8-minified build as well as debug builds. The web3j reflection keep rules in `proguard-rules.pro` are required for release JSON-RPC decoding.
- **Export all private keys** (Settings → Security) writes an **unencrypted** `.txt` file to Downloads. Store it offline and delete it after use.
