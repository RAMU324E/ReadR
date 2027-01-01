package io.legado.app.help.config

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.legado.app.utils.getBoolean
import io.legado.app.utils.putBoolean
import io.legado.app.utils.putLong
import io.legado.app.utils.putString
import io.legado.app.utils.remove
import splitties.init.appCtx

@Suppress("ConstPropertyName")
object LocalConfig : SharedPreferences
by appCtx.getSharedPreferences("local", Context.MODE_PRIVATE) {

    private const val versionCodeKey = "appVersionCode"

    /**
     * 本地密码,用来对需要备份的敏感信息加密,如 webdav 配置等
     */
    var password: String?
        get() = getString("password", null)
        set(value) {
            if (value != null) {
                putString("password", value)
            } else {
                remove("password")
            }
        }

    var lastBackup: Long
        get() = getLong("lastBackup", 0)
        set(value) {
            putLong("lastBackup", value)
        }

    var privacyPolicyOk: Boolean
        get() = getBoolean("privacyPolicyOk")
        set(value) {
            putBoolean("privacyPolicyOk", value)
        }

    // Keep help available from menus without triggering legacy onboarding.
    val readHelpVersionIsLast get() = true
    val backupHelpVersionIsLast get() = true
    val readMenuHelpVersionIsLast get() = true
    val bookSourcesHelpVersionIsLast get() = true
    val webDavBookHelpVersionIsLast get() = true
    val ruleHelpVersionIsLast get() = true

    class DataVersion(private val key: String, private val version: Int) {
        val needsUpdate: Boolean
            get() = LocalConfig.getInt(key, 0) < version

        fun markUpdated() {
            LocalConfig.edit { putInt(key, version) }
        }
    }

    val httpTtsVersion = DataVersion("httpTtsVersion", 6)
    val txtTocRuleVersion = DataVersion("txtTocRuleVersion", 9)
    val localBookTocVersion = DataVersion("localBookTocVersion", 1)
    val modernThemeVersion = DataVersion("modernThemeVersion", 2)
    val rssSourceVersion = DataVersion("rssSourceVersion", 6)
    val dictRuleVersion = DataVersion("needUpDictRule", 2)

    val needUpModernTheme get() = modernThemeVersion.needsUpdate

    var versionCode
        get() = getLong(versionCodeKey, 0)
        set(value) {
            edit { putLong(versionCodeKey, value) }
        }

    var bookInfoDeleteAlert: Boolean
        get() = getBoolean("bookInfoDeleteAlert", true)
        set(value) {
            putBoolean("bookInfoDeleteAlert", value)
        }

    var deleteBookOriginal: Boolean
        get() = getBoolean("deleteBookOriginal")
        set(value) {
            putBoolean("deleteBookOriginal", value)
        }

    var appCrash: Boolean
        get() = getBoolean("appCrash")
        set(value) {
            putBoolean("appCrash", value)
        }

}
