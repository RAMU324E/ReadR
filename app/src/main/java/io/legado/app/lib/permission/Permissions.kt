package io.legado.app.lib.permission

import android.os.Build

@Suppress("unused")
object Permissions {

    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

    const val READ_PHONE_STATE = "android.permission.READ_PHONE_STATE"

    const val READ_EXTERNAL_STORAGE = "android.permission.READ_EXTERNAL_STORAGE"
    const val WRITE_EXTERNAL_STORAGE = "android.permission.WRITE_EXTERNAL_STORAGE"
    const val MANAGE_EXTERNAL_STORAGE = "android.permission.MANAGE_EXTERNAL_STORAGE"

    const val REQUEST_IGNORE_BATTERY_OPTIMIZATIONS =
        "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"

    object Group {
        val STORAGE = if (isManageExternalStorage()) {
            arrayOf(MANAGE_EXTERNAL_STORAGE)
        } else {
            arrayOf(READ_EXTERNAL_STORAGE, WRITE_EXTERNAL_STORAGE)
        }
    }

    fun isManageExternalStorage(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    }
}
