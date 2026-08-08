package com.pycher.data.wallet

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.web3j.crypto.Credentials
import org.web3j.protocol.Web3j
import org.web3j.protocol.http.HttpService
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Non-custodial multi-chain EVM wallet (Ethereum, Base, and Robinhood Chain, mainnet). Everything is LOCAL: keys
 * are generated, stored (encrypted by [WalletSecretStore]) and used for signing on-device only. The only things
 * that ever leave the device are the public address and an already-signed raw transaction — never the seed or
 * private key. It deliberately does NOT touch the Retrofit/OkHttp backend stack.
 *
 * The latency-critical SeaDrop FCFS mint lives in [SeaDropMinter]; this class owns the simple request-response
 * wallet ops (create / import / restore / export / send / portfolio / drop reads) and exposes the mint API as a
 * thin delegation to that engine.
 *
 * Fund-loss guardrails live in the helpers it wraps: standard BIP-44 derivation ([credentialsFromMnemonic]); plain
 * transfers go through [SeaDropMinter.sendEth] (legacy gas + balance pre-check + shared nonce serialization). Seeds
 * are never persisted in plaintext; a wallet's seed/key is only revealed on demand via [exportMnemonic] /
 * [exportPrivateKey] (which marks it backed up).
 */
class WalletRepository(private val store: WalletSecretStore) {

    // One shared OkHttpClient for every RPC call. AppDns is process-wide and reads its volatile delegate per lookup,
    // so changing DNS in Settings affects this client without rebuilding it.
    private val rpcHttp = OkHttpClient.Builder()
        .callTimeout(8, TimeUnit.SECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .dns(com.pycher.data.network.AppDns)
        .build()

    // RPC read clients keyed by URL. Wallet-side reads (portfolio) + plain sends stay on the public RPCs; the
    // mint's drop-config reads use Alchemy — the whole mint path is Alchemy-only when a key is set.
    private val clients = ConcurrentHashMap<String, Web3j>()
    private fun clientForUrl(url: String): Web3j = clients.computeIfAbsent(url) { Web3j.build(HttpService(it, rpcHttp)) }

    /** Public read client — wallet-side reads (portfolio) stay on the public RPCs. */
    private fun web3(chain: Chain): Web3j = clientForUrl(chain.rpcUrl)

    /** Read client for the mint's drop config (price / phase / fee recipient) — Alchemy when a key is set (the
     *  mint is Alchemy-only), else the public default. */
    private suspend fun dropReadWeb3(chain: Chain): Web3j =
        clientForUrl(chain.rpcOptions(store.alchemyApiKey().orEmpty()).first().url)

    // ONE shared transaction kernel (warm clients, nonce locks + HWM, credential cache, broadcast) — every
    // fund-moving engine below runs on THIS instance, so a mint / multisend / forward / plain send from the same
    // wallet can never sign a colliding nonce. That single-instance sharing is load-bearing.
    private val tx = TxEngine(store, rpcHttp)
    private val minter = SeaDropMinter(tx)
    private val forwarder = NftForwarder(tx)
    // Atomic Flashbots-style bundle submitter (every selected wallet in ONE L1 block, or none) — the Bundle send mode.
    private val bundleEngine = BundleEngine(tx, rpcHttp)

    /** The Multisender engine (one-to-many disperse + many-to-one legs) — the Multisend screen drives it directly. */
    val multisend = Multisender(tx)

    /** Read-only resolver of minted NFTs (receipt → token IDs → tokenURI/owner) — the NFT gallery drives it. */
    val nftGallery = NftGallery(tx, rpcHttp)

    private val prices = PriceService()
    private val openSea = OpenSeaService()

    /** Lists / cancels NFTs on OpenSea (Seaport) — the NFT gallery drives it. */
    val market = MarketEngine(tx, openSea)

    /** List [tokenId] of [contract] on [chain] at [priceWei] for [durationSecs] on OpenSea. Needs the stored key. */
    suspend fun listNft(from: String, chain: Chain, contract: String, tokenId: BigInteger, priceWei: BigInteger, durationSecs: Long): Result<Seaport.Order> {
        val key = store.openSeaApiKey()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Add your OpenSea API key in Settings first."))
        return market.list(from, chain, contract, tokenId, priceWei, durationSecs, key)
    }

    /** Cancel a previously-created listing on-chain (Seaport.cancel). Returns the tx hash. */
    suspend fun unlistNft(order: Seaport.Order, chain: Chain): Result<String> = market.unlist(order, chain)

    /** Change a listing's price: cancel [old] on-chain (awaits) then relist at [newPriceWei]. Returns the new order. */
    suspend fun editListingPrice(old: Seaport.Order, from: String, chain: Chain, contract: String, tokenId: BigInteger, newPriceWei: BigInteger, durationSecs: Long): Result<Seaport.Order> {
        val key = store.openSeaApiKey()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Add your OpenSea API key in Settings first."))
        return market.editPrice(old, from, chain, contract, tokenId, newPriceWei, durationSecs, key)
    }

    /** Estimated gas fee (wei) to list [contract] on [chain] — the one-time approval, or ZERO if already approved. */
    suspend fun estimateListFee(from: String, chain: Chain, contract: String): Result<BigInteger> = market.estimateListFeeWei(from, chain, contract)

    /** Estimated gas fee (wei) to cancel [order] on [chain]. */
    suspend fun estimateUnlistFee(order: Seaport.Order, chain: Chain): Result<BigInteger> = market.estimateUnlistFeeWei(order, chain)

    suspend fun openSeaApiKey(): String? = store.openSeaApiKey()
    suspend fun setOpenSeaApiKey(key: String) = store.setOpenSeaApiKey(key.trim())

    suspend fun alchemyApiKey(): String? = store.alchemyApiKey()
    suspend fun setAlchemyApiKey(key: String) = store.setAlchemyApiKey(key.trim())

    /** Read the SeaDrop public-drop config for [nftContract] on [chain] (price, phase, per-wallet cap).
     *  Null when the token isn't a SeaDrop drop. Read-only. */
    suspend fun readDrop(chain: Chain, nftContract: String): Result<PublicDrop?> = withContext(Dispatchers.IO) {
        runCatching { seaDropPublicDrop(dropReadWeb3(chain), nftContract) }
    }

    /** Read the drop's allowed fee recipient at RESOLVE time (static drop config) so the mint can skip this
     *  heavy eth_call on its critical path. */
    suspend fun readAllowedFeeRecipient(chain: Chain, nftContract: String): Result<String?> = withContext(Dispatchers.IO) {
        runCatching { allowedFeeRecipient(dropReadWeb3(chain), nftContract) }
    }

    // ---- SeaDrop mint API: thin delegation to [SeaDropMinter] (the engine; see it for the warm-cache /
    //      arm-ahead / nonce-serialization / sequential-fallback details). ----

    /** Warm the selected RPC and Robinhood sequencer connection ahead of a mint. */
    suspend fun prewarmRpc(rpcUrl: String, chain: Chain? = null) = tx.prewarmRpc(rpcUrl, chain)

    /** Latest block (number, headerTimestampSeconds) on [rpcUrl] — feeds the snipe [ChainClock]. */
    suspend fun latestBlock(rpcUrl: String): Pair<Long, Long>? = tx.latestBlock(rpcUrl)

    /** Pre-derive + cache a wallet's signing key off the mint path (see [TxEngine.prewarmCredentials]). */
    suspend fun prewarmCredentials(address: String) = tx.prewarmCredentials(address)

    /** Pre-build + sign a mint during the confirm dialog (see [SeaDropMinter.armMint]). */
    suspend fun armMint(req: MintRequest): Result<ArmedTx> = minter.armMint(req)

    /** Execute a SeaDrop public mint (see [SeaDropMinter.mint]). REAL MONEY — caller must have confirmed. */
    suspend fun mint(req: MintRequest, armed: ArmedTx? = null): Result<MintOutcome> = minter.mint(req, armed)

    /** Mint EVERY [reqs] wallet as ONE atomic Flashbots bundle — all land in a single L1 block, or none. Signs each
     *  wallet's tx locally (reads stay private, no mempool leak), then submits + re-fires the bundle each block until
     *  it lands (see [BundleEngine]). REAL MONEY — caller must have confirmed; a bundle that never lands costs 0 gas. */
    suspend fun mintBundle(reqs: List<MintRequest>): Result<BundleOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            require(reqs.isNotEmpty()) { "No wallets selected for the bundle." }
            val chain = reqs.first().chain
            require(chain.supportsBundle) { "Bundles are only available on Ethereum." }
            // Build + sign each wallet's mint tx (all-or-nothing: a wallet that can't safely mint throws here, aborting
            // the whole bundle before anything is submitted).
            val signed = reqs.map { req -> minter.signForBundle(req).getOrThrow() }
            val readClients = tx.broadcastClientsFor(reqs.first().rpcUrl, chain) // block/receipt polling only
            bundleEngine.submitBundle(signed, chain, readClients).getOrThrow()
        }
    }

    /** Best-effort per-wallet mint gas-fee estimate (wei) for the confirm dialog. */
    suspend fun estimateMintFee(req: MintRequest): Result<java.math.BigInteger> = minter.estimateMintFeeWei(req)

    /** Resolve an OpenSea collection [link] (or bare slug) to its on-chain mint target, using the stored
     *  OpenSea API key. The wallet address/secret is never sent — only the public slug + the key. */
    suspend fun resolveMintTarget(link: String): Result<MintTarget> {
        val slug = openSeaSlug(link)
            ?: return Result.failure(IllegalArgumentException("Couldn't read a collection from that link."))
        val key = store.openSeaApiKey()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Add your OpenSea API key in Settings first."))
        return openSea.resolve(slug, key)
    }

    /** The persisted active chain (defaults to Ethereum). */
    suspend fun activeChain(): Chain = Chain.fromName(store.activeChainName())

    suspend fun setActiveChain(chain: Chain) = store.setActiveChain(chain.name)

    suspend fun hasWallet(): Boolean = store.hasWallet()

    /** The active wallet's address, or null if there are none. */
    suspend fun address(): String? = store.activeAddress()

    /** Every wallet (active + the rest), for the switcher. */
    suspend fun wallets(): List<WalletInfo> = store.wallets()

    /** Make [address] the active wallet. */
    suspend fun selectWallet(address: String) = store.setActive(address)

    /** Rename [address]'s wallet. */
    suspend fun rename(address: String, name: String) = store.rename(address, name)

    /** Delete [address]'s wallet from the store; returns the new active address (null if none remain). */
    suspend fun deleteWallet(address: String): Result<String?> = withContext(Dispatchers.Default) {
        // Evict the cached key + nonce state BEFORE the store delete: an in-flight mint then either already holds
        // its key or re-reads the (emptying) store and fails closed — never signs with a stale key for a deleted
        // wallet — and a later re-import of this address starts from the chain nonce, not a stale higher HWM.
        tx.evictAddress(address)
        runCatching { store.delete(address) }
    }

    /** Generate a fresh wallet — ADDED to the list (existing wallets are kept) and made active. Auto-named
     *  "Wallet N". Returns the [NewWallet.mnemonic] but the caller no longer reveals it on create —
     *  the user backs up later via [exportMnemonic]. */
    suspend fun createWallet(): Result<NewWallet> = withContext(Dispatchers.Default) {
        runCatching {
            val mnemonic = createMnemonic()
            val credentials = credentialsFromMnemonic(mnemonic)
            store.save(mnemonic.toByteArray(Charsets.UTF_8), credentials.address, nextWalletName())
            NewWallet(credentials.address, mnemonic)
        }
    }

    /** Restore from an existing seed phrase (whitespace/case normalized). */
    suspend fun restoreWallet(mnemonic: String): Result<String> = withContext(Dispatchers.Default) {
        runCatching { restoreInto(mnemonic) }
    }

    /** Import a wallet from a raw private key (bare or 0x-prefixed 64-hex) — ADDED to the list and made
     *  active. It has no seed phrase (so it can't export one) and is marked backed up since the user
     *  already holds the key. Returns the derived address. */
    suspend fun importPrivateKey(privateKey: String): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val hex = normalizePrivateKey(privateKey) // validates shape; throws on anything malformed
            val address = credentialsFromPrivateKey(hex).address
            store.save(hex.toByteArray(Charsets.UTF_8), address, nextWalletName(), SecretType.PRIVATE_KEY, backedUp = true)
            address
        }
    }

    /** Recovery for an unreadable store: drop the corrupt data, then restore [mnemonic] cleanly. */
    suspend fun wipeAndRestore(mnemonic: String): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            tx.clearAllState() // a wipe drops every in-RAM key + nonce state too
            store.wipe()
            restoreInto(mnemonic)
        }
    }

    private suspend fun restoreInto(mnemonic: String): String {
        val clean = mnemonic.trim().lowercase().split(Regex("\\s+")).joinToString(" ")
        val credentials = credentialsFromMnemonic(clean)
        store.save(clean.toByteArray(Charsets.UTF_8), credentials.address, nextWalletName())
        return credentials.address
    }

    private suspend fun nextWalletName(): String = "Wallet ${store.wallets().size + 1}"

    /** The active wallet's portfolio on [chain]: native ETH (always shown) + curated ERC-20s held with a
     *  non-zero balance, each priced live (USD + 24h change) plus the aggregate total and 24h move. The
     *  caller passes [address] so a stale in-flight result (after a wallet/chain switch) can be discarded. */
    suspend fun portfolio(address: String, chain: Chain): Result<Portfolio> = withContext(Dispatchers.IO) {
        runCatching {
            val web3 = web3(chain)
            // Native + every curated ERC-20 balance concurrently — one slow token can't serialize the rest. Each
            // read is wrapped in runCatching so a throttled/failed RPC call (e.g. an HTTP 429 from the public RPC
            // under rapid pull-to-refresh) can NEVER throw out of its async into the shared scope. That mattered:
            // several balance reads fire at once, so a second concurrent 429 arriving while the scope was already
            // cancelling escaped as an UNCAUGHT exception -> force-close. Now a failed token is simply skipped, and
            // a failed ETH read fails the whole refresh cleanly via the outer runCatching (a snackbar, not a crash).
            val ethDeferred = async { runCatching { balanceEth(web3, address) } }
            val tokenDeferred = erc20TokensFor(chain).map { t ->
                async { runCatching { erc20Balance(web3, address, t) }.getOrNull()?.let { t to it } }
            }
            val ethAmount = ethDeferred.await().getOrThrow()
            val held = tokenDeferred.awaitAll().filterNotNull().filter { it.second > BigDecimal.ZERO }

            val priceMap = prices.prices(listOf("ethereum") + held.map { it.first.coingeckoId })
            fun holding(name: String, symbol: String, amount: BigDecimal, id: String, color: Long): TokenHolding {
                val p = priceMap[id]
                return TokenHolding(symbol, name, amount, p?.usd?.let { amount * BigDecimal.valueOf(it) }, p?.change24h, color)
            }
            val holdings = listOf(holding("Ethereum", chain.symbol, ethAmount, "ethereum", NATIVE_ETH_COLOR)) +
                held.map { (t, amt) -> holding(t.name, t.symbol, amt, t.coingeckoId, t.colorArgb) }
                    .sortedByDescending { it.usdValue ?: BigDecimal.ZERO }

            val totalUsd = holdings.mapNotNull { it.usdValue }.fold(BigDecimal.ZERO, BigDecimal::add)
            // 24h $ change = Σ (value − value/(1+pct/100)); the % is against the prior-day total.
            val changeUsd = holdings.sumOf { h ->
                val v = h.usdValue?.toDouble() ?: 0.0
                val prior = 1 + (h.change24h ?: 0.0) / 100.0   // prior-day value factor
                if (prior <= 0.0) 0.0 else v - v / prior       // a token at <= -100% contributes 0, not Infinity
            }
            val prevTotal = totalUsd.toDouble() - changeUsd
            val changePct = if (prevTotal > 0) changeUsd / prevTotal * 100.0 else 0.0
            Portfolio(holdings, totalUsd, BigDecimal.valueOf(changeUsd), changePct)
        }
    }

    /** Send from [from] — the address the user reviewed — NOT a late re-read of the active wallet (which a
     *  concurrent switch/generate could change under an in-flight send). Runs on the shared [TxEngine] so a transfer
     *  shares the SAME per-address nonce serialization as a mint — a concurrent send + mint can't collide on a nonce. */
    suspend fun send(from: String, chain: Chain, to: String, amountEth: BigDecimal): Result<String> =
        tx.sendEth(from, chain, to, amountEth)

    /** Forward every NFT minted by [mintTxHash] from [from] to [destination] (the "Send to" auto-send after a mint).
     *  Runs on the shared [TxEngine], so it shares the same nonce serialization + credential cache as the mint. */
    suspend fun forwardMintedNfts(from: String, chain: Chain, nftContract: String, destination: String, mintTxHash: String, selectedRpc: String): Result<NftForwardOutcome> =
        forwarder.forwardMintedNfts(from, chain, nftContract, destination, mintTxHash, selectedRpc)

    // The Multisender ops live on [multisend] — callers use it directly (no pass-through layer here).

    /** [address]'s balance of the selected asset on [chain] (native ETH when [token] is null) — for the Multisender's
     *  per-wallet balance labels. Best-effort read; a failed RPC just returns a failure the caller can drop. */
    suspend fun assetBalance(address: String, chain: Chain, token: Erc20Token?): Result<BigDecimal> = withContext(Dispatchers.IO) {
        runCatching { web3(chain).let { w -> if (token == null) balanceEth(w, address) else erc20Balance(w, address, token) } }
    }

    /** The OpenSea PROFILE IMAGE of the collection behind a mint [link] — the NFT gallery's cover for an
     *  unrevealed drop. Null without a stored API key / a parseable slug / an image. Only the public slug + the
     *  key leave the device. */
    suspend fun collectionIcon(link: String): String? {
        val slug = openSeaSlug(link) ?: return null
        val key = store.openSeaApiKey()?.takeIf { it.isNotBlank() } ?: return null
        return openSea.collectionImage(slug, key).getOrNull()
    }

    /** Read a token's symbol + decimals from [contract] so the user can add a custom ERC-20 to the picker. Fails
     *  when the address isn't a readable ERC-20. */
    suspend fun readErc20Meta(chain: Chain, contract: String): Result<Erc20Token> = withContext(Dispatchers.IO) {
        runCatching { erc20Meta(web3(chain), contract) ?: error("Not a readable ERC-20 token") }
    }

    /** The most [from] can send right now on [chain] (balance − the transfer's gas fee, never negative). */
    suspend fun maxSendable(from: String, chain: Chain): Result<BigDecimal> = tx.maxSendableEth(from, chain)

    /** The estimated gas fee of a plain ETH transfer on [chain] right now. */
    suspend fun transferFee(chain: Chain): Result<BigDecimal> = tx.transferFeeEth(chain)

    /** Decrypt + return [address]'s seed phrase for re-display (export / backup). Shown then dropped. */
    suspend fun exportMnemonic(address: String): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val (secret, type) = store.loadSecret(address) ?: error("No wallet")
            if (type != SecretType.MNEMONIC) {
                secret.fill(0)
                error("This wallet was imported from a private key — it has no seed phrase.")
            }
            val phrase = try { String(secret, Charsets.UTF_8) } finally { secret.fill(0) }
            store.markBackedUp(address) // the user has now seen a recovery secret for this wallet
            phrase
        }
    }

    /** Decrypt [address]'s seed and derive its 0x-hex private key, always zeroing the seed bytes. Does
     *  NOT flag the wallet backed up — callers decide when (and atomically) to do that. */
    private suspend fun privateKeyFor(address: String): String {
        val (secret, type) = store.loadSecret(address) ?: error("No wallet")
        return try {
            when (type) {
                SecretType.MNEMONIC -> privateKeyHex(String(secret, Charsets.UTF_8))
                SecretType.PRIVATE_KEY -> "0x" + String(secret, Charsets.UTF_8) // stored bare; 0x for display parity
            }
        } finally {
            secret.fill(0)
        }
    }

    /** Decrypt [address]'s seed and return its raw private key (0x-hex). Shown then dropped by the UI. */
    suspend fun exportPrivateKey(address: String): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val key = privateKeyFor(address)
            store.markBackedUp(address)
            key
        }
    }

    /** Every wallet's raw private key (0x-hex), derived but NOT flagged backed up — the CALLER decides when a real
     *  backup actually happened (the on-screen reveal marks immediately since the keys are shown; the file export
     *  marks only after the write succeeds). Derives ALL first: if any wallet can't be read it fails before anything. */
    suspend fun allPrivateKeys(): Result<List<WalletKey>> = withContext(Dispatchers.Default) {
        runCatching { store.wallets().map { w -> WalletKey(w.address, w.name, privateKeyFor(w.address)) } }
    }

    /** Flag EVERY wallet backed up (a recovery secret for each has now been shown/exported at least once) — called
     *  after a successful key export so the "not backed up" warning clears only on a real backup. */
    suspend fun markAllBackedUp(): Unit = withContext(Dispatchers.Default) {
        store.wallets().forEach { store.markBackedUp(it.address) }
    }

    suspend fun wipe() {
        tx.clearAllState() // a wipe drops every in-RAM key + nonce state too
        store.wipe()
    }
}

/** Credentials for a stored secret — a mnemonic derives via BIP-44, a raw private key is used directly. Shared by
 *  [WalletRepository.send] and [SeaDropMinter]'s signing path. */
fun credentialsFor(secret: String, type: SecretType): Credentials = when (type) {
    SecretType.MNEMONIC -> credentialsFromMnemonic(secret)
    SecretType.PRIVATE_KEY -> credentialsFromPrivateKey(secret)
}

/** A just-created wallet — the public [address] plus the [mnemonic] to back up (shown once). */
data class NewWallet(val address: String, val mnemonic: String) {
    override fun toString() = "NewWallet(address=$address, mnemonic=***)" // never let the seed leak via a log/crash
}

/** One wallet's exported private key — its [address], [name] and the raw 0x-hex [privateKey]. */
data class WalletKey(val address: String, val name: String, val privateKey: String) {
    override fun toString() = "WalletKey(address=$address, name=$name, privateKey=***)" // never log the key
}
