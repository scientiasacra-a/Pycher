package com.pycher.data.wallet

import org.web3j.crypto.Bip32ECKeyPair
import org.web3j.crypto.Credentials
import org.web3j.crypto.MnemonicUtils
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.math.BigInteger
import java.security.SecureRandom

/**
 * Wallet generation + key derivation.
 *
 * CRITICAL — derivation path. We derive on the STANDARD 5-level BIP-44 Ethereum path
 * `m/44'/60'/0'/0/0` so the seed phrase is portable: the same address shows up if the user restores
 * it in MetaMask / Ledger / any standard wallet. web3j's `WalletUtils.generateBip39Wallet` /
 * `generateBip44Wallet` derive from a NON-standard 4-level path (web3j#1640) and would produce a
 * DIFFERENT address — restoring elsewhere would show an empty account and the funds would look lost.
 * Always use the explicit path below, for BOTH create and restore, with an empty BIP-39 passphrase.
 */
private val ETH_PATH = intArrayOf(
    44 or Bip32ECKeyPair.HARDENED_BIT,
    60 or Bip32ECKeyPair.HARDENED_BIT,
    0 or Bip32ECKeyPair.HARDENED_BIT,
    0,
    0,
)

/** A fresh 12-word BIP-39 mnemonic from 128 bits of secure entropy. */
fun createMnemonic(): String =
    MnemonicUtils.generateMnemonic(ByteArray(16).also { SecureRandom().nextBytes(it) })

/**
 * Derive the [Credentials] (private key + address) for [mnemonic] on the standard path. The default
 * empty [passphrase] matches MetaMask. Used for both freshly-created and restored wallets so the
 * address is always consistent.
 */
fun credentialsFromMnemonic(mnemonic: String, passphrase: String = ""): Credentials {
    require(MnemonicUtils.validateMnemonic(mnemonic)) { "Invalid seed phrase" }
    val seed = MnemonicUtils.generateSeed(mnemonic, passphrase)
    val master = Bip32ECKeyPair.generateKeyPair(seed)
    return Credentials.create(Bip32ECKeyPair.deriveKeyPair(master, ETH_PATH))
}

/** The raw private key (derived from [mnemonic]) as 0x-prefixed 64-hex, for "export private key". */
fun privateKeyHex(mnemonic: String): String =
    Numeric.toHexStringWithPrefixZeroPadded(credentialsFromMnemonic(mnemonic).ecKeyPair.privateKey, 64)

/** Normalize a user-pasted private key to bare lowercase 64-hex (no 0x), validating its shape. Throws
 *  on anything that isn't exactly 32 bytes of hex. */
fun normalizePrivateKey(raw: String): String {
    val hex = raw.trim().removePrefix("0x").removePrefix("0X").lowercase()
    require(hex.length == 64 && hex.all { it in "0123456789abcdef" }) {
        "Invalid private key — expected 64 hex characters (with or without a 0x prefix)."
    }
    // web3j's Credentials.create does NO range check, so reject 0 / >= the secp256k1 order here —
    // otherwise an out-of-range scalar silently imports a wallet at a bogus, unspendable address.
    val n = BigInteger(hex, 16)
    require(n > BigInteger.ZERO && n < Sign.CURVE_PARAMS.n) {
        "Invalid private key — out of the valid range for this curve."
    }
    return hex
}

/** Derive [Credentials] from a raw private key (bare or 0x-prefixed 64-hex) — for an imported wallet
 *  that has no mnemonic. */
fun credentialsFromPrivateKey(privateKey: String): Credentials = Credentials.create(normalizePrivateKey(privateKey))
