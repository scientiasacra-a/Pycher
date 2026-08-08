package com.pycher.ui.settings

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.pycher.data.wallet.WalletKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes the raw private keys of [keys] to a PLAINTEXT `.txt` in the public Downloads folder via MediaStore — needing
 * NO storage permission (Android 10+ / API 29), so the app keeps its INTERNET-only permission set.
 *
 * DANGEROUS BY DESIGN: these are unencrypted secrets landing on shared, cloud-backed-up storage — anyone who reads the
 * file controls every wallet's funds. The caller MUST gate this behind a confirm + biometric and warn the user (see
 * [AppSettingsScreen]). Returns the saved file's display path on success; a failure leaves NO partial file behind.
 */
suspend fun writeKeysToDownloads(context: Context, keys: List<WalletKey>): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "Saving to Downloads needs Android 10 or newer — use \"Export all private keys\" to view them on screen instead."
        }
        require(keys.isNotEmpty()) { "No wallets to export." }
        val fileName = "pycher-keys-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
        val resolver = context.applicationContext.contentResolver
        val pending = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1) // hide the half-written file until it's fully flushed
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pending)
            ?: error("Couldn't create the file in Downloads.")
        try {
            resolver.openOutputStream(uri)?.use { it.write(buildKeysText(keys).toByteArray(Charsets.UTF_8)) }
                ?: error("Couldn't open the file for writing.")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) } // never leave a half-written key file on disk
            throw e
        }
        "Downloads/$fileName"
    }
}

/** The plaintext body: a loud SECRET header + one block per wallet (name / address / private key). */
private fun buildKeysText(keys: List<WalletKey>): String = buildString {
    appendLine("Pycher — wallet private keys")
    appendLine("Exported ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}")
    appendLine("KEEP THIS FILE SECRET. Anyone who has these keys controls ALL the funds in these wallets.")
    appendLine("Store it offline and DELETE it from Downloads once you have.")
    appendLine("========================================")
    keys.forEach { k ->
        appendLine()
        appendLine(k.name.ifBlank { "Wallet" })
        appendLine("Address:     ${k.address}")
        appendLine("Private key: ${k.privateKey}")
    }
    appendLine()
}
