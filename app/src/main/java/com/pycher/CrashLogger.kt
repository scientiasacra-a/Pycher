package com.pycher

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists the LAST uncaught-exception stack trace to a file so a force-close can be inspected ON-DEVICE
 * (Settings → About → "Last crash — tap to copy") without a USB/adb connection. [install] is called first thing
 * in [PycherApplication.onCreate], so even a crash during DI wiring is captured for the next launch.
 *
 * It arms the handler to record THIS session's crash for the next launch; the PREVIOUS session's trace is read
 * LAZILY on first access to [lastCrash] (only the Settings screen needs it) so onCreate never touches disk. It
 * chains to the platform handler, so Android still shows its dialog and writes its own logcat — we only add a
 * copy the user can retrieve.
 */
object CrashLogger {
    private const val FILE = "last_crash.txt"

    private var appContext: Context? = null
    @Volatile private var loaded = false
    @Volatile private var cached: String? = null

    /** The previous session's crash trace, or null if the last run exited cleanly. Read lazily off disk on first
     *  access (not at [install]) so the startup/onCreate main thread does no file I/O. Safe because this run's
     *  handler only overwrites the file on a crash — which kills the process — so a lazy read always sees the
     *  prior run's trace. */
    val lastCrash: String?
        get() {
            if (!loaded) {
                val ctx = appContext ?: return null // not installed yet — don't cache, retry after install
                cached = runCatching { File(ctx.filesDir, FILE).takeIf { it.exists() }?.readText() }.getOrNull()
                loaded = true
            }
            return cached
        }

    fun install(context: Context) {
        val app = context.applicationContext
        appContext = app
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { File(app.filesDir, FILE).writeText(format(thread, error)) }
            previous?.uncaughtException(thread, error) // let the OS crash/report exactly as before
        }
    }

    /** Drop the saved trace (after the user has copied it). */
    fun clear() {
        appContext?.let { ctx -> runCatching { File(ctx.filesDir, FILE).delete() } }
        cached = null
        loaded = true // already cleared this session — don't re-read from disk
    }

    private const val DIAG_FILE = "diag.txt"
    private const val DIAG_MAX = 24_000L // reset when it grows past this so the file never bloats

    /** Append a timestamped diagnostic breadcrumb (best-effort, size-capped). Used to trace the post-mint NFT
     *  forward on a device with no adb — copyable from About → "Copy diagnostics". Not for secrets. */
    fun breadcrumb(msg: String) {
        val ctx = appContext ?: return
        runCatching {
            val f = File(ctx.filesDir, DIAG_FILE)
            if (f.exists() && f.length() > DIAG_MAX) f.writeText("")
            f.appendText("[${SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())}] $msg\n")
        }
    }

    /** The accumulated diagnostic breadcrumbs (or null if none), shown in About for copy. */
    val diagnostics: String?
        get() = appContext?.let { ctx -> runCatching { File(ctx.filesDir, DIAG_FILE).takeIf { it.exists() }?.readText()?.ifBlank { null } }.getOrNull() }

    fun clearDiagnostics() {
        appContext?.let { ctx -> runCatching { File(ctx.filesDir, DIAG_FILE).delete() } }
    }

    private fun format(thread: Thread, error: Throwable): String {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        return buildString {
            append("Pycher ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
            append("time: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
            append("thread: ").append(thread.name).append("\n\n")
            append(trace)
        }
    }
}
