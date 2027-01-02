package io.legado.app.lib.theme

import androidx.annotation.ColorInt

/**
 * @author Aidan Follestad (afollestad), Karim Abou Zeid (kabouzeid)
 */
internal interface ThemeStoreInterface {

    fun primaryColor(@ColorInt color: Int): ThemeStore

    fun accentColor(@ColorInt color: Int): ThemeStore

    fun backgroundColor(@ColorInt color: Int): ThemeStore

    fun bottomBackground(@ColorInt color: Int): ThemeStore

    fun apply()
}
