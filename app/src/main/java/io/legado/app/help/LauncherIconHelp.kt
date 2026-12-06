package io.legado.app.help

import android.content.ComponentName
import android.content.pm.PackageManager
import io.legado.app.ui.welcome.WelcomeActivity
import splitties.init.appCtx

/**
 * Ensures the primary ReadR launcher entry remains enabled after backup restores.
 */
object LauncherIconHelp {
    private val packageManager: PackageManager = appCtx.packageManager

    @Suppress("UNUSED_PARAMETER")
    fun changeIcon(icon: String?) {
        runCatching {
            packageManager.setComponentEnabledSetting(
                ComponentName(appCtx, WelcomeActivity::class.java.name),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }
}
