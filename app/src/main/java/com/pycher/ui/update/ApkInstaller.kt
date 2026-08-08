package com.pycher.ui.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * Hands a verified update APK to the system package installer and routes the "install unknown apps"
 * permission. Kept out of [com.pycher.data.update.UpdateRepository] (a pure fetch/verify Service) because
 * launching Activities is a UI/platform concern. Holds only the application context.
 */
class ApkInstaller(private val appContext: Context) {

    /** Whether the user has granted Pycher permission to install APKs ("install unknown apps"). */
    fun canInstall(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    /** Send the user to the per-app "install unknown apps" toggle. */
    fun openInstallPermissionSettings() {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
    }

    /** Hand the (already verified) APK to the system installer; the user confirms the install. */
    fun install(file: File) {
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }
}
