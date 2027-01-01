package io.legado.app.help.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

@Suppress("DEPRECATION")
internal fun resolveExternalDocumentFile(value: String): File? =
    ExternalDocumentUri.parse(value)?.resolve(Environment.getExternalStorageDirectory())

internal fun resolveExternalTreeDir(value: String): File? =
    resolveExternalDocumentFile(value)?.takeIf { it.isDirectory && it.canRead() }

internal fun needsAllFilesAccess(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

internal fun Context.openAllFilesAccessSettings(launch: (Intent) -> Unit): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    return runCatching {
        launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
    }.recoverCatching {
        launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }.isSuccess
}
