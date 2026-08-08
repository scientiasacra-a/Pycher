package com.pycher.data.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.pycher.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A newer build published on the project's GitHub Releases. */
data class AppUpdate(
    val versionName: String,
    val notes: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

@Serializable
private data class GhRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GhAsset> = emptyList(),
)

@Serializable
private data class GhAsset(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0,
)

/**
 * Fetches + verifies self-update APKs from **GitHub Releases** — no Play Store, no backend. This is a pure
 * data-layer Service (like OpenSeaService / PriceService): it never launches an Activity. Handing the
 * verified file to the system installer is [com.pycher.ui.update.ApkInstaller]'s job.
 *
 * [check] asks GitHub for the latest release and emits the result on [results]; [download] fetches the APK
 * and verifies it (fail-closed) before returning the file.
 *
 * Security posture (this app holds wallet keys, so a tampered APK must never reach the installer):
 *  - All traffic is HTTPS to api.github.com / *.githubusercontent.com; the download host is validated
 *    and an https→http downgrade redirect is refused (`followSslRedirects(false)`).
 *  - Before returning, the APK is verified fail-closed: its manifest packageName must equal this app's,
 *    and (API 28+) its signing certificate must equal Pycher's PINNED release cert ([RELEASE_CERT_SHA256]).
 *    The OS enforces the same-signature check AGAIN at install (the ultimate backstop).
 *  - The download size is capped, so a runaway/hostile stream can't fill storage.
 */
class UpdateRepository(private val appContext: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private val apiClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(30, TimeUnit.SECONDS)
            .dns(com.pycher.data.network.AppDns)
            .build()
    }

    /** A client with generous timeouts for the (few-MB) APK, that refuses an https→http downgrade redirect. */
    private val downloadClient by lazy {
        apiClient.newBuilder()
            .callTimeout(10, TimeUnit.MINUTES)
            .readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    /**
     * The result of every completed [check] — the newer build, or null when up to date. `replay = 1` hands
     * the latest value to a late subscriber (the Settings indicator); being a SharedFlow (not a StateFlow)
     * it also re-delivers an *equal* value on every check, so a re-offer of the same version after a cancel
     * isn't conflated away.
     */
    private val _results = MutableSharedFlow<AppUpdate?>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val results: SharedFlow<AppUpdate?> = _results.asSharedFlow()

    /** True while a [check] is in flight — the single owner of update-check status (drives "Checking…"). */
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** True when the last completed check couldn't reach GitHub (no connection / rate-limited) — so the UI can say
     *  "couldn't check" instead of a misleading "up to date". */
    private val _checkFailed = MutableStateFlow(false)
    val checkFailed: StateFlow<Boolean> = _checkFailed.asStateFlow()

    @Volatile private var lastCheckAtElapsed = 0L // SystemClock.elapsedRealtime of the last real API check
    @Volatile private var lastResult: AppUpdate? = null

    /**
     * Re-check GitHub; emits the result on [results] and returns it. AUTO checks (app foreground, Settings open)
     * are THROTTLED to [CHECK_THROTTLE_MS] and re-deliver the last verdict instead of re-hitting the API — GitHub
     * allows only 60 unauthenticated calls/hour per IP, so an un-throttled per-foreground check can lock itself out
     * (a rate-limited response then looks like "up to date"). The explicit Settings button passes [force] = true.
     */
    suspend fun check(force: Boolean = false): AppUpdate? {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && lastCheckAtElapsed != 0L && now - lastCheckAtElapsed < CHECK_THROTTLE_MS) {
            _results.tryEmit(lastResult) // re-offer the last known verdict without spending a rate-limit token
            return lastResult
        }
        _checking.value = true
        val update = try { fetchUpdate() } finally { _checking.value = false }
        lastCheckAtElapsed = now
        lastResult = update
        _results.tryEmit(update)
        return update
    }

    private suspend fun fetchUpdate(): AppUpdate? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        val release = runCatching {
            apiClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string()
                if (resp.isSuccessful && body != null) json.decodeFromString<GhRelease>(body) else null
            }
        }.getOrNull()
        // Distinguish a FAILED check (no connection / GitHub 403 rate-limit) from a successful "up to date", so the
        // UI doesn't tell the user they're current when the check never actually completed.
        if (release == null) { _checkFailed.value = true; return@withContext null }
        _checkFailed.value = false

        if (release.draft || release.prerelease) return@withContext null
        val remoteVersion = release.tagName.trimStart('v', 'V').trim()
        if (remoteVersion.isBlank() || !isNewer(remoteVersion, BuildConfig.VERSION_NAME)) return@withContext null

        val apk = release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) } ?: return@withContext null
        if (!isTrustedGithubUrl(apk.browserDownloadUrl)) return@withContext null

        AppUpdate(
            versionName = remoteVersion,
            notes = release.body.trim(),
            downloadUrl = apk.browserDownloadUrl,
            sizeBytes = apk.size,
        )
    }

    /** Download the APK to the cache; verifies package + signer (fail-closed) before returning. [onProgress]
     *  is 0f..1f, or null while the total size is unknown (indeterminate bar). Throws on any failure. */
    suspend fun download(update: AppUpdate, onProgress: (Float?) -> Unit): File = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(update.downloadUrl).build()
        downloadClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Download failed (HTTP ${response.code}).")
            // Even after redirects, the bytes must come from a GitHub host.
            if (!isTrustedGithubHost(response.request.url.host)) error("Refusing download from ${response.request.url.host}.")
            val body = response.body ?: error("Empty download.")
            val total = if (update.sizeBytes > 0) update.sizeBytes else body.contentLength()
            val dir = File(appContext.cacheDir, UPDATE_DIR).apply { mkdirs() }
            val file = File(dir, APK_FILE)
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read = 0L
                    while (true) {
                        // The blocking read isn't interruptible; check cancellation BEFORE each write/progress
                        // so a cancelled iteration never emits a stale progress update.
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        ensureActive()
                        output.write(buffer, 0, n)
                        read += n
                        if (read > MAX_APK_BYTES) {
                            file.delete()
                            error("Update is unexpectedly large (over 64 MB) — aborted.")
                        }
                        onProgress(if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else null)
                    }
                }
            }
            if (!apkOkToInstall(file)) {
                file.delete()
                error("The update isn't a Pycher build signed with the release key — aborted.")
            }
            file
        }
    }

    // --- APK verification (fail-closed) -------------------------------------

    /**
     * Reject unless the downloaded APK is a build of THIS package signed with Pycher's release key.
     *  - packageName must equal ours (works on all API levels — no signature parsing) → blocks a
     *    different-package payload being offered as a trusted "update".
     *  - On API 28+, the APK's signing cert(s) must all equal the pinned [RELEASE_CERT_SHA256]. On API
     *    26–27 the archive exposes only a v1 (JAR) signature, which our v2-signed APK doesn't carry, so
     *    the cert can't be read there — we defer to the OS same-signature check (which still applies
     *    because the package name matched).
     * Fail-closed: any parse failure or mismatch returns false.
     */
    @Suppress("DEPRECATION", "PackageManagerGetSignatures")
    private fun apkOkToInstall(file: File): Boolean = runCatching {
        val pm = appContext.packageManager
        val path = file.absolutePath
        // packageName: manifest read, no signature parsing — reliable on every API level.
        val pkgInfo = pm.getPackageArchiveInfo(path, 0) ?: return false
        if (pkgInfo.packageName != appContext.packageName) return false

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return true // cert unreadable pre-28; OS enforces same-signature
        val info = pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return false
        val signers = info.signingInfo?.apkContentsSigners ?: return false
        val certs = signers.map { sha256(it.toByteArray()) }
        certs.isNotEmpty() && certs.all { it.equals(RELEASE_CERT_SHA256, ignoreCase = true) }
    }.getOrDefault(false)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // --- version comparison -------------------------------------------------

    /** True when semver [remote] is strictly greater than [current] (e.g. "0.1.1" > "0.1.0"). Any
     *  pre-release / build-metadata suffix is dropped, so an accidental "1.2.0-rc" full release compares
     *  as its core "1.2.0" (never offered as a downgrade). */
    private fun isNewer(remote: String, current: String): Boolean {
        val r = parseVersion(remote)
        val c = parseVersion(current)
        for (i in 0 until maxOf(r.size, c.size)) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun parseVersion(v: String): List<Int> =
        v.substringBefore('-').substringBefore('+').split('.').map { part ->
            part.takeWhile { it.isDigit() }.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0
        }

    // --- host allow-listing -------------------------------------------------

    private fun isTrustedGithubUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.scheme == "https" && isTrustedGithubHost(parsed.host)
    }

    private fun isTrustedGithubHost(host: String): Boolean =
        host == "github.com" || host == "objects.githubusercontent.com" || host.endsWith(".githubusercontent.com")

    private companion object {
        const val REPO = "scientiasacra-a/Pycher" // owner/repo whose Releases feed the updater
        const val CHECK_THROTTLE_MS = 10L * 60 * 1000 // auto-check at most every 10 min (60 unauth calls/hr/IP cap)
        const val UPDATE_DIR = "updates"
        const val APK_FILE = "pycher-update.apk"
        const val MAX_APK_BYTES = 64L * 1024 * 1024 // real APK is ~5 MB; cap well above to refuse a runaway stream

        // Pinned SHA-256 of Pycher's release signing certificate (pycher-release.jks, alias "pycher").
        // An update whose signer differs is rejected before install. Rotating the signing key requires
        // updating this constant in the SAME release that introduces the new key.
        const val RELEASE_CERT_SHA256 = "2e5f238dfdd67c728ce66c9ac976bc32ede5f597b4b827c72cd46d7586863dba"
    }
}
