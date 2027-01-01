package io.legado.app.help.config

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.DisplayMetrics
import androidx.annotation.Keep
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.toColorInt
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.constant.Theme
import io.legado.app.help.DefaultData
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.model.BookCover
import io.legado.app.utils.BitmapUtils
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.externalFiles
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.getFile
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.getPrefString
import io.legado.app.utils.hexString
import io.legado.app.utils.postEvent
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.stackBlur
import splitties.init.appCtx
import java.io.File

@Keep
object ThemeConfig {
    const val configFileName = "themeConfig.json"
    private val DEFAULT_DAY_PRIMARY = Color.parseColor("#F4F1EA")
    private val DEFAULT_DAY_BACKGROUND = Color.parseColor("#F4F1EA")
    private val DEFAULT_DAY_BOTTOM_BACKGROUND = Color.parseColor("#FCFBF8")
    private val DEFAULT_DAY_ACCENT = Color.parseColor("#A84432")
    private val DEFAULT_NIGHT_PRIMARY = Color.parseColor("#0F0F11")
    private val DEFAULT_NIGHT_BACKGROUND = Color.parseColor("#0F0F11")
    private val DEFAULT_NIGHT_BOTTOM_BACKGROUND = Color.parseColor("#242428")
    private val DEFAULT_NIGHT_ACCENT = Color.parseColor("#C9826B")
    val configFilePath = FileUtils.getPath(appCtx.filesDir, configFileName)

    val configList: ArrayList<Config> by lazy {
        val cList = getConfigs() ?: DefaultData.themeConfigs
        ArrayList(cList)
    }

    fun getTheme() = when {
        AppConfig.isEInkMode -> Theme.EInk
        AppConfig.isNightTheme -> Theme.Dark
        else -> Theme.Light
    }

    fun isDarkTheme(): Boolean {
        return getTheme() == Theme.Dark
    }

    fun applyDayNight(context: Context) {
        applyTheme(context)
        initNightMode()
        BookCover.upDefaultCover()
        postEvent(EventBus.RECREATE, "")
    }

    fun applyDayNightInit(context: Context) {
        migrateModernThemeIfNeeded(context)
        applyTheme(context)
        initNightMode()
    }

    private fun migrateModernThemeIfNeeded(context: Context) {
        if (!LocalConfig.needUpModernTheme) return
        runCatching {
            val existingNames = configList.map { it.themeName }.toHashSet()
            var changed = false
            DefaultData.themeConfigs.forEachIndexed { idx, preset ->
                if (preset.themeName !in existingNames) {
                    configList.add(idx.coerceAtMost(configList.size), preset)
                    existingNames.add(preset.themeName)
                    changed = true
                }
            }
            if (changed) save()

            val legacyDayPrimaries = setOf(
                Color.parseColor("#795548"),
                Color.parseColor("#FAF9F5"),
                context.getCompatColor(R.color.md_brown_500),
                0
            )
            val curDayPrimary = context.getPrefInt(PreferKey.cPrimary, 0)
            if (curDayPrimary in legacyDayPrimaries) {
                context.putPrefInt(PreferKey.cPrimary, DEFAULT_DAY_PRIMARY)
                context.putPrefInt(PreferKey.cAccent, DEFAULT_DAY_ACCENT)
                context.putPrefInt(PreferKey.cBackground, DEFAULT_DAY_BACKGROUND)
                context.putPrefInt(PreferKey.cBBackground, DEFAULT_DAY_BOTTOM_BACKGROUND)
            }

            val legacyNightPrimaries = setOf(
                Color.BLACK,
                Color.parseColor("#303030"),
                Color.parseColor("#121214"),
                context.getCompatColor(R.color.md_blue_grey_600),
                0
            )
            val curNightPrimary = context.getPrefInt(PreferKey.cNPrimary, 0)
            if (curNightPrimary in legacyNightPrimaries) {
                context.putPrefInt(PreferKey.cNPrimary, DEFAULT_NIGHT_PRIMARY)
                context.putPrefInt(PreferKey.cNAccent, DEFAULT_NIGHT_ACCENT)
                context.putPrefInt(PreferKey.cNBackground, DEFAULT_NIGHT_BACKGROUND)
                context.putPrefInt(PreferKey.cNBBackground, DEFAULT_NIGHT_BOTTOM_BACKGROUND)
            }
            LocalConfig.modernThemeVersion.markUpdated()
        }.onFailure {
            it.printOnDebug()
        }
    }

    private fun initNightMode() {
        val targetMode =
            if (AppConfig.isNightTheme) {
                AppCompatDelegate.MODE_NIGHT_YES
            } else {
                AppCompatDelegate.MODE_NIGHT_NO
            }
        AppCompatDelegate.setDefaultNightMode(targetMode)
    }

    fun getBgImage(context: Context, metrics: DisplayMetrics): Bitmap? {
        val bgCfg = when (getTheme()) {
            Theme.Light -> Pair(
                context.getPrefString(PreferKey.bgImage),
                context.getPrefInt(PreferKey.bgImageBlurring, 0)
            )

            Theme.Dark -> Pair(
                context.getPrefString(PreferKey.bgImageN),
                context.getPrefInt(PreferKey.bgImageNBlurring, 0)
            )

            else -> null
        } ?: return null
        if (bgCfg.first.isNullOrBlank()) return null
        val bgImage = BitmapUtils
            .decodeBitmap(bgCfg.first!!, metrics.widthPixels, metrics.heightPixels)
        if (bgCfg.second == 0) {
            return bgImage
        }
        return bgImage?.stackBlur(bgCfg.second)
    }

    fun upConfig() {
        getConfigs()?.forEach { config ->
            addConfig(config)
        }
    }

    fun save() {
        val json = GSON.toJson(configList)
        FileUtils.delete(configFilePath)
        FileUtils.createFileIfNotExist(configFilePath).writeText(json)
    }

    fun delConfig(index: Int) {
        configList.removeAt(index)
        save()
    }

    fun addConfig(json: String): Boolean {
        GSON.fromJsonObject<Config>(json.trim { it < ' ' }).getOrNull()
            ?.let {
                if (validateConfig(it)) {
                    addConfig(it)
                    return true
                }
            }
        return false
    }

    fun addConfig(newConfig: Config) {
        if (!validateConfig(newConfig)) {
            return
        }
        configList.forEachIndexed { index, config ->
            if (newConfig.themeName == config.themeName) {
                configList[index] = newConfig
                return
            }
        }
        configList.add(newConfig)
        save()
    }

    private fun validateConfig(config: Config): Boolean {
        try {
            config.primaryColor.toColorInt()
            config.accentColor.toColorInt()
            config.backgroundColor.toColorInt()
            config.bottomBackground.toColorInt()
            return true
        } catch (_: Exception) {
            return false
        }
    }

    private fun getConfigs(): List<Config>? {
        val configFile = File(configFilePath)
        if (configFile.exists()) {
            kotlin.runCatching {
                val json = configFile.readText()
                return GSON.fromJsonArray<Config>(json).getOrThrow()
            }.onFailure {
                it.printOnDebug()
            }
        }
        return null
    }

    fun applyConfig(context: Context, config: Config) {
        try {
            val primary = Color.parseColor(config.primaryColor)
            val accent = Color.parseColor(config.accentColor)
            val background = Color.parseColor(config.backgroundColor)
            val bBackground = Color.parseColor(config.bottomBackground)
            if (config.isNightTheme) {
                context.putPrefInt(PreferKey.cNPrimary, primary)
                context.putPrefInt(PreferKey.cNAccent, accent)
                context.putPrefInt(PreferKey.cNBackground, background)
                context.putPrefInt(PreferKey.cNBBackground, bBackground)
            } else {
                context.putPrefInt(PreferKey.cPrimary, primary)
                context.putPrefInt(PreferKey.cAccent, accent)
                context.putPrefInt(PreferKey.cBackground, background)
                context.putPrefInt(PreferKey.cBBackground, bBackground)
            }
            AppConfig.isNightTheme = config.isNightTheme
            applyDayNight(context)
        } catch (e: Exception) {
            AppLog.put("设置主题出错\n$e", e, true)
        }
    }

    fun saveDayTheme(context: Context, name: String) {
        val primary =
            context.getPrefInt(PreferKey.cPrimary, DEFAULT_DAY_PRIMARY)
        val accent =
            context.getPrefInt(PreferKey.cAccent, DEFAULT_DAY_ACCENT)
        val background =
            context.getPrefInt(PreferKey.cBackground, DEFAULT_DAY_BACKGROUND)
        val bBackground =
            context.getPrefInt(PreferKey.cBBackground, DEFAULT_DAY_BOTTOM_BACKGROUND)
        val config = Config(
            themeName = name,
            isNightTheme = false,
            primaryColor = "#${primary.hexString}",
            accentColor = "#${accent.hexString}",
            backgroundColor = "#${background.hexString}",
            bottomBackground = "#${bBackground.hexString}"
        )
        addConfig(config)
    }

    fun saveNightTheme(context: Context, name: String) {
        val primary =
            context.getPrefInt(PreferKey.cNPrimary, DEFAULT_NIGHT_PRIMARY)
        val accent =
            context.getPrefInt(PreferKey.cNAccent, DEFAULT_NIGHT_ACCENT)
        val background =
            context.getPrefInt(PreferKey.cNBackground, DEFAULT_NIGHT_BACKGROUND)
        val bBackground =
            context.getPrefInt(PreferKey.cNBBackground, DEFAULT_NIGHT_BOTTOM_BACKGROUND)
        val config = Config(
            themeName = name,
            isNightTheme = true,
            primaryColor = "#${primary.hexString}",
            accentColor = "#${accent.hexString}",
            backgroundColor = "#${background.hexString}",
            bottomBackground = "#${bBackground.hexString}"
        )
        addConfig(config)
    }

    /**
     * 更新主题
     */
    fun applyTheme(context: Context) = with(context) {
        when {
            AppConfig.isEInkMode -> {
                ThemeStore.editTheme(this)
                    .primaryColor(Color.WHITE)
                    .accentColor(Color.BLACK)
                    .backgroundColor(Color.WHITE)
                    .bottomBackground(Color.WHITE)
                    .apply()
            }

            AppConfig.isNightTheme -> {
                val primary =
                    getPrefInt(PreferKey.cNPrimary, DEFAULT_NIGHT_PRIMARY)
                val accent =
                    getPrefInt(PreferKey.cNAccent, DEFAULT_NIGHT_ACCENT)
                var background =
                    getPrefInt(PreferKey.cNBackground, DEFAULT_NIGHT_BACKGROUND)
                if (ColorUtils.isColorLight(background)) {
                    background = DEFAULT_NIGHT_BACKGROUND
                    putPrefInt(PreferKey.cNBackground, background)
                }
                val bBackground =
                    getPrefInt(PreferKey.cNBBackground, DEFAULT_NIGHT_BOTTOM_BACKGROUND)
                ThemeStore.editTheme(this)
                    .primaryColor(ColorUtils.withAlpha(primary, 1f))
                    .accentColor(ColorUtils.withAlpha(accent, 1f))
                    .backgroundColor(ColorUtils.withAlpha(background, 1f))
                    .bottomBackground(ColorUtils.withAlpha(bBackground, 1f))
                    .apply()
            }

            else -> {
                val primary =
                    getPrefInt(PreferKey.cPrimary, DEFAULT_DAY_PRIMARY)
                val accent =
                    getPrefInt(PreferKey.cAccent, DEFAULT_DAY_ACCENT)
                var background =
                    getPrefInt(PreferKey.cBackground, DEFAULT_DAY_BACKGROUND)
                if (!ColorUtils.isColorLight(background)) {
                    background = DEFAULT_DAY_BACKGROUND
                    putPrefInt(PreferKey.cBackground, background)
                }
                val bBackground =
                    getPrefInt(PreferKey.cBBackground, DEFAULT_DAY_BOTTOM_BACKGROUND)
                ThemeStore.editTheme(this)
                    .primaryColor(ColorUtils.withAlpha(primary, 1f))
                    .accentColor(ColorUtils.withAlpha(accent, 1f))
                    .backgroundColor(ColorUtils.withAlpha(background, 1f))
                    .bottomBackground(ColorUtils.withAlpha(bBackground, 1f))
                    .apply()
            }
        }
    }

    fun clearBg() {
        val bgImagePath = appCtx.getPrefString(PreferKey.bgImage)
        appCtx.externalFiles.getFile(PreferKey.bgImage).listFiles()?.forEach {
            if (it.absolutePath != bgImagePath) {
                it.delete()
            }
        }
        val bgImageNPath = appCtx.getPrefString(PreferKey.bgImageN)
        appCtx.externalFiles.getFile(PreferKey.bgImageN).listFiles()?.forEach {
            if (it.absolutePath != bgImageNPath) {
                it.delete()
            }
        }
    }

    @Keep
    data class Config(
        var themeName: String,
        var isNightTheme: Boolean,
        var primaryColor: String,
        var accentColor: String,
        var backgroundColor: String,
        var bottomBackground: String
    ) {

        override fun hashCode(): Int {
            return GSON.toJson(this).hashCode()
        }

        override fun equals(other: Any?): Boolean {
            other ?: return false
            if (other is Config) {
                return other.themeName == themeName
                        && other.isNightTheme == isNightTheme
                        && other.primaryColor == primaryColor
                        && other.accentColor == accentColor
                        && other.backgroundColor == backgroundColor
                        && other.bottomBackground == bottomBackground
            }
            return false
        }

    }

}