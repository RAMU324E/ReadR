package io.legado.app.api.agent

import android.os.Looper
import androidx.core.content.edit
import com.github.liuyueyi.quick.transfer.constants.TransType
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jeremyliao.liveeventbus.LiveEventBus
import io.legado.app.api.ReturnData
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.http.Cronet
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import io.legado.app.ui.config.notifyTypographyChanged
import io.legado.app.utils.ChineseUtils
import io.legado.app.utils.LogUtils
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefString
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefString
import io.readr.app.llm.StylePreset
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.translate.applyTranslateEnabledState
import io.readr.app.translate.reloadTranslatedReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import splitties.init.appCtx
import java.util.Locale

internal fun <T> onAgentMain(block: () -> T): T =
    if (Looper.myLooper() == Looper.getMainLooper()) block()
    else runBlocking(Dispatchers.Main) { block() }

internal fun refreshAgentTts(engineId: Long? = null) {
    val bilingualOrigActive = engineId != null && ReadBook.book?.let {
        it.getEffectiveTranslateMode() == io.readr.app.translate.model.TranslationModes.MODE_BILINGUAL &&
            it.getTranslateTtsMode() != io.readr.app.translate.model.TranslationModes.TTS_TRANSLATED_ONLY &&
            it.getTtsEngine() == engineId.toString()
    } == true
    if (engineId != null && ReadAloud.httpTTS?.id != engineId &&
        ReadAloud.resolvedEngineSpec != engineId.toString() && ReadAloud.ttsEngine != engineId.toString() &&
        !bilingualOrigActive
    ) return
    TtsEmotionTagger.clearCache()
    if (BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
}

internal fun parseAgentObject(text: String?): JsonObject? {
    if (text.isNullOrBlank()) return null
    return runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
}

internal fun JsonElement.agentInt(): Int? =
    if (isJsonPrimitive && asJsonPrimitive.isNumber) asString.toIntOrNull() else null

object AgentSettingsRegistry {
    internal class Setting(
        val key: String,
        val category: String,
        val label: String,
        val description: String,
        val type: String,
        val defaultValue: Any,
        val options: List<String>? = null,
        val min: Int? = null,
        val max: Int? = null,
        val effect: String = "applied",
        private val getter: () -> Any?,
        private val setter: (Any) -> Unit,
        val apply: () -> Unit,
        val validator: ((JsonElement) -> Any?)? = null,
        val secret: Boolean = false
    ) {
        fun schema(): Map<String, Any?> = mapOf(
            "key" to key, "category" to category, "label" to label, "description" to description,
            "type" to type, "defaultValue" to defaultValue, "options" to options,
            "min" to min, "max" to max, "effect" to effect
        )

        fun matches(query: String): Boolean =
            query.isBlank() || key.contains(query, true) || category.contains(query, true) ||
                label.contains(query, true) || description.contains(query, true)

        private fun outward(value: Any?, oldKey: String, newKey: String): Any? = when {
            value !is String -> value
            secret -> if (value.isBlank()) "" else "***"
            else -> AgentAuth.redactSecrets(value, oldKey, newKey)
        }

        fun listed(apiKey: String = "") = schema() + ("value" to outward(getter(), apiKey, apiKey))

        fun result(before: Any?, after: Any?, oldKey: String, newKey: String) = mapOf(
            "key" to key, "before" to outward(before, oldKey, newKey),
            "after" to outward(after, oldKey, newKey), "status" to effect
        )

        fun update(
            value: Any, oldKey: String = "", newKey: String = "", onChange: () -> Unit = {}
        ): Map<String, Any?> {
            val before = getter()
            if (before != value) {
                setter(value)
                apply()
                onChange()
            }
            return result(before, getter(), oldKey, newKey)
        }

        fun validate(value: JsonElement): Any? {
            validator?.let { return it(value) }
            if (!value.isJsonPrimitive) return null
            val primitive = value.asJsonPrimitive
            return when (type) {
                "boolean" -> if (primitive.isBoolean) primitive.asBoolean else null
                "int" -> primitive.agentInt()?.takeIf { min != null && max != null && it in min..max }
                "enum" -> if (primitive.isString) primitive.asString.takeIf { it in options.orEmpty() } else null
                else -> null
            }
        }
    }

    // Some preferences are read directly on use or observed by the running service.
    private fun flag(
        key: String, category: String, label: String, description: String, default: Boolean,
        pref: String = key, effect: String = "applied",
        get: () -> Boolean = { appCtx.getPrefBoolean(pref, default) },
        set: (Boolean) -> Unit = { appCtx.putPrefBoolean(pref, it) },
        apply: () -> Unit = {}
    ) = Setting(
        key, category, label, description, "boolean", default, effect = effect,
        getter = get, setter = { set(it as Boolean) }, apply = apply
    )

    private fun number(
        key: String, category: String, label: String, description: String, default: Int,
        range: IntRange, get: () -> Int, set: (Int) -> Unit, apply: () -> Unit = {}
    ) = Setting(
        key, category, label, description, "int", default, min = range.first, max = range.last,
        getter = get, setter = { set(it as Int) }, apply = apply
    )

    private fun choice(
        key: String, category: String, label: String, description: String, options: List<String>,
        pref: String = key, default: String = options.first(),
        get: () -> String = { appCtx.getPrefString(pref) ?: default },
        set: (String) -> Unit = { appCtx.putPrefString(pref, it) }, apply: () -> Unit
    ) = Setting(
        key, category, label, description, "enum", default, options = options,
        getter = get, setter = { set(it as String) }, apply = apply
    )

    private fun updateSpeechRate() {
        if (BaseReadAloudService.isRun) ReadAloud.upTtsSpeechRate(appCtx)
    }

    private fun text(
        key: String, label: String, description: String, get: () -> String, set: (String) -> Unit,
        secret: Boolean = false, valid: (String) -> Boolean = { true }
    ) = Setting(
        key, "tts", label, description, "string", "",
        getter = get,
        setter = { set(it as String) }, apply = {}, secret = secret,
        validator = { value ->
            value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString?.takeIf(valid)?.trim()
        }
    )

    internal fun emotionApiKey(get: () -> String, set: (String) -> Unit) = text(
        PreferKey.ttsEmotionLlmApiKey, "AI 情感 API Key",
        "可选密钥；已配置时显示 ***，同源时传入 *** 保留原值，空字符串清除。更换接口来源时自动清除旧密钥。",
        get, set, secret = true
    )

    private const val translationUrl = "readr_translate_api_url"
    private const val translationKey = "readr_translate_api_key"
    private const val translationStylePresets = "readr_translate_style_presets"
    private const val translationCustomPrompt = "readr_translate_custom_prompt"
    private const val translationActivePreset = "readr_translate_active_preset_name"

    private val hexColorRegex = Regex("^#[0-9a-fA-F]{6}$")

    private fun formatHexColor(color: Int): String =
        String.format(Locale.ROOT, "#%06X", 0xFFFFFF and color)

    private fun parseHexColor(hex: String): Int =
        0xFF000000.toInt() or hex.substring(1).toInt(16)

    internal fun parseStrictStylePresets(raw: JsonElement): List<StylePreset>? {
        if (!raw.isJsonPrimitive || !raw.asJsonPrimitive.isString) return null
        val parsed = runCatching { JsonParser.parseString(raw.asString) }.getOrNull() ?: return null
        if (!parsed.isJsonArray) return null
        val arr = parsed.asJsonArray
        if (arr.size() > 50) return null
        val seen = TranslateLlmConfig.BUILT_IN_STYLE_PRESETS
            .map { it.name.lowercase(Locale.ROOT) }
            .toMutableSet()
        val result = ArrayList<StylePreset>(arr.size())
        for (item in arr) {
            if (!item.isJsonObject) return null
            val obj = item.asJsonObject
            if (obj.size() != 2 || !obj.has("name") || !obj.has("prompt")) return null
            val nameEl = obj["name"]
            val promptEl = obj["prompt"]
            if (!nameEl.isJsonPrimitive || !nameEl.asJsonPrimitive.isString) return null
            if (!promptEl.isJsonPrimitive || !promptEl.asJsonPrimitive.isString) return null
            val name = nameEl.asString.trim()
            val prompt = promptEl.asString.trim()
            if (name.isEmpty() || name.length > 64 || prompt.length > 2000) return null
            if (!seen.add(name.lowercase(Locale.ROOT))) return null
            result += StylePreset(name, prompt)
        }
        return result
    }

    internal fun validateActivePresetName(
        raw: JsonElement,
        customPresets: List<StylePreset>
    ): String? {
        if (!raw.isJsonPrimitive || !raw.asJsonPrimitive.isString) return null
        val name = raw.asString.trim()
        if (name.isEmpty()) return ""
        return (TranslateLlmConfig.BUILT_IN_STYLE_PRESETS + customPresets)
            .firstOrNull { it.name == name }?.name
    }

    private fun translationSettings(): List<Setting> {
        val defaults = TranslateLlmConfig()
        fun string(
            key: String, label: String, default: String = "",
            secret: Boolean = false, valid: (String) -> Boolean = { true }
        ) = Setting(
            key, "translation", label, label, "string", default, secret = secret,
            getter = { appCtx.getPrefString(key, default) },
            setter = { appCtx.putPrefString(key, it as String) }, apply = {},
            validator = { raw ->
                raw.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.trim()?.takeIf(valid)
            }
        )
        fun int(key: String, label: String, default: Int, range: IntRange) =
            number(key, "translation", label, label, default, range,
                { appCtx.defaultSharedPreferences.getInt(key, default) },
                { appCtx.defaultSharedPreferences.edit { putInt(key, it) } })
        return listOf(
            flag("readr_translate_enabled", "translation", "启用 AI 翻译", "AI 翻译总开关（默认关闭）", defaults.enabled) {
                applyTranslateEnabledState()
            },
            flag("readr_translate_use_shared_endpoint", "translation", "共用情感接口", "使用情感接口地址和密钥", defaults.useSharedEndpoint),
            string(translationUrl, "翻译接口地址 HTTP(S)") { it.isEmpty() || TranslateLlmConfig.normalizeChatUrl(it) != null },
            string(translationKey, "翻译 API Key（*** 保留，留空清除）", secret = true),
            string("readr_translate_main_model", "主控模型"),
            string("readr_translate_sub_model", "翻译模型（留空使用主控模型）"),
            choice("readr_translate_reasoning_effort", "translation", "推理强度", "留空省略",
                listOf("none", "low", "medium", "high", ""), default = defaults.reasoningEffort) {},
            Setting(
                "readr_translate_temperature", "translation", "温度 0 至 2，留空省略", "温度 0 至 2，留空省略",
                "string", defaults.temperature.toString(),
                getter = { appCtx.getPrefString("readr_translate_temperature", defaults.temperature.toString()) },
                setter = { appCtx.putPrefString("readr_translate_temperature", it as String) }, apply = {},
                validator = { raw ->
                    raw.takeIf { it.isJsonPrimitive && (it.asJsonPrimitive.isString || it.asJsonPrimitive.isNumber) }
                        ?.asString?.trim()?.takeIf { TtsEmotionTagger.parseTemperatureInput(it).first }
                }
            ),
            int("readr_translate_max_tokens", "最大 Token（0 省略）", defaults.maxTokens, 0..65536),
            int("readr_translate_timeout_sec", "请求超时（秒）", defaults.timeoutSec, 1..600),
            flag("readr_translate_enable_native_web_search", "translation", "联网搜索", "启用原生搜索工具", defaults.enableNativeWebSearch),
            flag("readr_translate_auto_continue_buffer", "translation", "自动续译", "阅读时提前翻译", defaults.autoContinueBuffer),
            int("readr_translate_auto_continue_threshold", "续译阈值", defaults.autoContinueThreshold, 0..100),
            int("readr_translate_auto_continue_count", "每次续译章节数", defaults.autoContinueCount, 1..100),
            flag("readr_translate_split_long_bilingual", "translation", "双语超长段自动分段", "双语对照时按句组拆分为紧凑交错段", defaults.splitLongBilingual) {
                reloadTranslatedReader()
            },
            string("readr_translate_target_lang", "目标语言", defaults.targetLang) { it.isNotBlank() },
            Setting(
                translationCustomPrompt, "translation",
                "全局翻译风格要求（最多2000字）", "全局翻译风格要求（最多2000字）",
                "string", defaults.customPrompt,
                getter = { appCtx.getPrefString(translationCustomPrompt, defaults.customPrompt) },
                setter = { TranslateLlmConfig.saveCustomPrompt(it as String) },
                apply = {},
                validator = { raw ->
                    raw.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                        ?.asString?.trim()?.takeIf { it.length <= 2000 }
                }
            ),
            Setting(
                translationStylePresets, "translation",
                "自定义翻译风格预设列表", "JSON 数组（最多50项），每项含 name（1-64字，不与内置预设重名）与 prompt（最多2000字）",
                "string", "[]",
                getter = { TranslateLlmConfig.serializeStylePresets(TranslateLlmConfig.load().customStylePresets) },
                setter = {
                    val parsed = TranslateLlmConfig.parseStylePresets(it as String)
                    TranslateLlmConfig.saveCustomStylePresets(parsed)
                    val current = TranslateLlmConfig.load()
                    val resolved = TranslateLlmConfig.resolveActivePresetName(
                        current.customPrompt, current.activePresetName, parsed
                    )
                    appCtx.putPrefString(translationActivePreset, resolved)
                },
                apply = {},
                validator = { raw -> parseStrictStylePresets(raw)?.let(TranslateLlmConfig::serializeStylePresets) }
            ),
            Setting(
                translationActivePreset, "translation",
                "当前启用的翻译风格预设名", "内置或自定义预设名称，留空表示取消指定预设；选中预设后会同步更新全局风格要求",
                "string", TranslateLlmConfig.BUILT_IN_STYLE_PRESETS.first().name,
                getter = {
                    TranslateLlmConfig.load().let {
                        TranslateLlmConfig.resolveActivePresetName(
                            it.customPrompt, it.activePresetName, it.customStylePresets
                        )
                    }
                },
                setter = {
                    val name = (it as String).trim()
                    if (name.isEmpty()) {
                        appCtx.putPrefString(translationActivePreset, "")
                    } else {
                        val all = TranslateLlmConfig.BUILT_IN_STYLE_PRESETS +
                            TranslateLlmConfig.load().customStylePresets
                        val matched = requireNotNull(all.firstOrNull { preset -> preset.name == name }) {
                            "未找到风格预设：$name"
                        }
                        TranslateLlmConfig.saveCustomPrompt(matched.prompt, matched.name)
                    }
                },
                apply = {},
                validator = { raw ->
                    val custom = runCatching { TranslateLlmConfig.load().customStylePresets }
                        .getOrDefault(emptyList())
                    validateActivePresetName(raw, custom)
                }
            )
        )
    }

    // Keep all Android reads inside callbacks: schema search and validation also run on the JVM.
    internal val settings = listOf(
        flag(PreferKey.quoteHighlightEnable, "typography", "对话高亮", "突出引号内的文字", true,
            get = { AppConfig.quoteHighlightEnable }, set = { AppConfig.quoteHighlightEnable = it },
            apply = ::notifyTypographyChanged),
        choice(PreferKey.quoteColorPreset, "typography", "对话配色", "自动、陶土、松绿、石板或自定义",
            listOf("auto", "terracotta", "pine", "slate", "custom"),
            get = { AppConfig.quoteColorPreset }, set = { AppConfig.quoteColorPreset = it },
            apply = ::notifyTypographyChanged),
        Setting(
            PreferKey.quoteCustomColorLight, "typography", "浅色模式自定义对话色", "#RRGGBB 十六进制颜色",
            "string", formatHexColor(TypographyStyleHelper.DEFAULT_CUSTOM_LIGHT),
            getter = { formatHexColor(AppConfig.quoteCustomColorLight) },
            setter = { AppConfig.quoteCustomColorLight = parseHexColor(it as String) },
            apply = ::notifyTypographyChanged,
            validator = { raw ->
                raw.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.trim()?.takeIf { hexColorRegex.matches(it) }?.uppercase(Locale.ROOT)
            }
        ),
        Setting(
            PreferKey.quoteCustomColorDark, "typography", "深色模式自定义对话色", "#RRGGBB 十六进制颜色",
            "string", formatHexColor(TypographyStyleHelper.DEFAULT_CUSTOM_DARK),
            getter = { formatHexColor(AppConfig.quoteCustomColorDark) },
            setter = { AppConfig.quoteCustomColorDark = parseHexColor(it as String) },
            apply = ::notifyTypographyChanged,
            validator = { raw ->
                raw.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.trim()?.takeIf { hexColorRegex.matches(it) }?.uppercase(Locale.ROOT)
            }
        ),
        flag(PreferKey.quoteBoldEnable, "typography", "对话加粗", "加粗引号内的文字", false,
            get = { AppConfig.quoteBoldEnable }, set = { AppConfig.quoteBoldEnable = it },
            apply = ::notifyTypographyChanged),
        flag(PreferKey.quoteInnerDistinct, "typography", "区分内层引号", "为嵌套对话使用不同颜色", false,
            get = { AppConfig.quoteInnerDistinct }, set = { AppConfig.quoteInnerDistinct = it },
            apply = ::notifyTypographyChanged),
        flag(PreferKey.panguSpacingEnable, "typography", "盘古间距", "在中文与英文或数字之间增加间距", true,
            get = { AppConfig.panguSpacingEnable }, set = { AppConfig.panguSpacingEnable = it },
            apply = ::notifyTypographyChanged),
        choice(PreferKey.titleDecorStyle, "typography", "标题装饰", "章节标题使用横线、竖条或无装饰",
            listOf("line", "bar", "none"), get = { AppConfig.titleDecorStyle },
            set = { AppConfig.titleDecorStyle = it }, apply = ::notifyTypographyChanged),
        choice(PreferKey.sceneDividerStyle, "typography", "场景分隔符", "场景切换使用横线、星号或无分隔符",
            listOf("line", "stars", "none"), get = { AppConfig.sceneDividerStyle },
            set = { AppConfig.sceneDividerStyle = it }, apply = ::notifyTypographyChanged),
        number(PreferKey.rubyFontScale, "typography", "注音字号", "注音相对正文字号的百分比", 45,
            30..70, { AppConfig.rubyFontScale }, { AppConfig.rubyFontScale = it }, ::notifyTypographyChanged),
        flag(PreferKey.rubySoftColor, "typography", "淡化注音", "使用柔和的注音颜色", true,
            apply = ::notifyTypographyChanged),
        flag(PreferKey.textFullJustify, "typography", "两端对齐", "调整正文间距使行首行尾对齐", true,
            apply = ::notifyTypographyChanged),
        flag(PreferKey.textBottomJustify, "typography", "底部对齐", "调整行距使页面底部对齐", true,
            apply = ::notifyTypographyChanged),

        choice(PreferKey.themeMode, "appearance", "主题模式", "0 跟随系统，1 浅色，2 深色，3 墨水屏",
            listOf("0", "1", "2", "3")) { ThemeConfig.applyDayNight(appCtx) },
        number(PreferKey.bookshelfLayout, "appearance", "书架布局", "0 列表，1 至 4 分别为三至六列网格",
            0, 0..4, { AppConfig.bookshelfLayout }, { AppConfig.bookshelfLayout = it }) {
            postEvent(EventBus.RECREATE, "")
        },
        number(PreferKey.bookshelfSort, "appearance", "书架排序", "按阅读时间、更新、书名、手动、综合或作者排序",
            0, 0..5, { AppConfig.bookshelfSort }, { AppConfig.bookshelfSort = it }) {
            postEvent(EventBus.RECREATE, "")
        },
        flag(PreferKey.showUnread, "appearance", "未读数量", "在书架上显示未读章节数", true,
            get = { AppConfig.showUnread }, set = { AppConfig.showUnread = it }) {
            postEvent(EventBus.BOOKSHELF_REFRESH, "")
        },
        flag(PreferKey.showDiscovery, "appearance", "发现", "在首页显示发现入口", true) {
            postEvent(EventBus.NOTIFY_MAIN, true)
        },
        flag(PreferKey.showRss, "appearance", "订阅", "在首页显示订阅入口", true) {
            postEvent(EventBus.NOTIFY_MAIN, true)
        },

        flag(PreferKey.hideStatusBar, "reading", "隐藏状态栏", "阅读时隐藏顶部系统栏", false) {
            ReadBookConfig.hideStatusBar = appCtx.getPrefBoolean(PreferKey.hideStatusBar)
            postEvent(EventBus.UP_CONFIG, arrayListOf(0, 2))
        },
        flag(PreferKey.hideNavigationBar, "reading", "隐藏导航栏", "阅读时隐藏系统导航栏", false) {
            ReadBookConfig.hideNavigationBar = appCtx.getPrefBoolean(PreferKey.hideNavigationBar)
            postEvent(EventBus.UP_CONFIG, arrayListOf(0, 2))
        },
        choice("keepLight", "reading", "屏幕超时", "保持亮屏秒数，0 跟随系统，-1 常亮",
            listOf("0", "60", "300", "600", "-1"), PreferKey.keepLight) {
            postEvent(PreferKey.keepLight, true)
        },
        choice(PreferKey.screenOrientation, "reading", "屏幕方向", "跟随系统、竖屏、横屏、自动或反向竖屏",
            listOf("0", "1", "2", "3", "4")) {
            (ReadBook.callBack as? ReadBookActivity)?.setOrientation()
        },
        flag("textSelectAble", "reading", "选择文本", "允许长按选择正文", true, PreferKey.textSelectAble) {
            postEvent(PreferKey.textSelectAble, AppConfig.textSelectAble)
        },
        flag(PreferKey.volumeKeyPage, "reading", "音量键翻页", "使用音量键切换页面", true),
        flag(PreferKey.volumeKeyPageOnPlay, "reading", "朗读时音量键翻页", "朗读播放时使用音量键切换页面", false),
        choice("doublePageHorizontal", "reading", "横屏双页", "单页、双页、横屏双页或平板及横屏双页",
            listOf("0", "1", "2", "3"), PreferKey.doublePageHorizontal) {
            if (ReadBook.callBack != null) {
                ChapterProvider.upLayout()
                ReadBook.loadContent(false)
            }
        },
        number(PreferKey.chineseConverterType, "reading", "简繁转换", "0 关闭，1 繁转简，2 简转繁",
            0, 0..2, { AppConfig.chineseConverterType }, { AppConfig.chineseConverterType = it }) {
            ChineseUtils.unLoad(*TransType.entries.toTypedArray())
            postEvent(EventBus.UP_CONFIG, arrayListOf(5))
        },
        flag(PreferKey.useZhLayout, "reading", "中文排版", "使用中文排版规则", false,
            apply = ::notifyTypographyChanged),
        number(PreferKey.autoReadSpeed, "reading", "自动阅读速度", "自动翻页时每页停留的秒数",
            10, 1..120, { ReadBookConfig.autoReadSpeed }, { ReadBookConfig.autoReadSpeed = it }),
        flag(PreferKey.shareLayout, "reading", "共享排版", "所有阅读预设使用同一套排版参数", false,
            get = { ReadBookConfig.shareLayout }, set = { ReadBookConfig.shareLayout = it }) {
            ReadBook.callBack?.upPageAnim()
            postEvent(EventBus.UP_CONFIG, arrayListOf(1, 2, 5))
        },

        flag(PreferKey.ttsFollowSys, "tts", "跟随系统语速", "使用系统默认朗读速度", true,
            get = { AppConfig.ttsFlowSys }, set = { AppConfig.ttsFlowSys = it }, apply = ::updateSpeechRate),
        number(PreferKey.ttsSpeechRate, "tts", "朗读语速", "关闭跟随系统后生效，5 为正常语速",
            5, 0..45, { AppConfig.ttsSpeechRate }, { AppConfig.ttsSpeechRate = it }, ::updateSpeechRate),
        flag(PreferKey.readAloudUseRuby, "tts", "朗读注音", "优先按注音朗读，单本设置优先", true) {
            val active = ReadBook.callBack != null || BaseReadAloudService.isRun
            val book = ReadBook.book
            if (active && book != null && book.getReadAloudUseRubyOverride() == null) {
                ReadBook.loadContent(false)
            }
        },
        flag(PreferKey.streamReadAloudAudio, "tts", "流式朗读", "网络朗读时边下载边播放", false),
        flag(PreferKey.ignoreAudioFocus, "tts", "忽略音频焦点", "允许朗读与其他音频同时播放", false),
        flag(PreferKey.readAloudWakeLock, "tts", "朗读唤醒锁", "重启朗读服务后保持后台运行", false,
            effect = "requires_restart"),
        flag(PreferKey.pauseReadAloudWhilePhoneCalls, "tts", "来电暂停", "忽略音频焦点时仍在通话期间暂停", false,
            set = { AppConfig.pauseReadAloudWhilePhoneCalls = it }),
        flag(PreferKey.readAloudByMediaButton, "tts", "媒体键朗读", "允许使用媒体按键启动朗读", false),
        flag(PreferKey.ttsEmotionEnabled, "tts", "AI 情感朗读", "启用 AI 情感打标并在朗读时应用情绪标签", true,
            get = { AppConfig.ttsEmotionEnabled }, set = { AppConfig.ttsEmotionEnabled = it }),
        text(PreferKey.ttsEmotionLlmUrl, "AI 情感接口地址", "需要有效的 HTTP(S) 接口地址，留空表示清除",
            { AppConfig.ttsEmotionLlmUrl }, { AppConfig.ttsEmotionLlmUrl = it }) {
            it.isEmpty() || TtsEmotionTagger.parseLlmUrl(it) != null
        },
        text(PreferKey.ttsEmotionLlmModel, "AI 情感模型", "Chat Completions 请求使用的模型名称，留空表示清除",
            { AppConfig.ttsEmotionLlmModel }, { AppConfig.ttsEmotionLlmModel = it }) {
            it.isEmpty() || it.isNotBlank()
        },
        emotionApiKey({ AppConfig.ttsEmotionLlmApiKey }, { AppConfig.ttsEmotionLlmApiKey = it }),
        Setting(
            PreferKey.ttsEmotionLlmReasoningEffort, "tts", "AI 情感推理强度",
            "可选 none、minimal、low、medium、high；留空表示省略该字段",
            "enum", TtsEmotionTagger.DEFAULT_REASONING_EFFORT,
            options = listOf("", "none", "minimal", "low", "medium", "high"),
            getter = { AppConfig.ttsEmotionLlmReasoningEffort },
            setter = { AppConfig.ttsEmotionLlmReasoningEffort = it as String }, apply = {}
        ),
        Setting(
            PreferKey.ttsEmotionLlmMaxTokens, "tts", "AI 情感最大 Token", "0 表示省略；或填写 256 至 65536 的整数",
            "int", TtsEmotionTagger.DEFAULT_MAX_TOKENS, min = 0, max = 65_536,
            getter = { AppConfig.ttsEmotionLlmMaxTokens },
            setter = { AppConfig.ttsEmotionLlmMaxTokens = it as Int }, apply = {},
            validator = { value -> value.agentInt()?.takeIf { it == 0 || it in 256..65_536 } }
        ),
        Setting(
            PreferKey.ttsEmotionLlmTemperature, "tts", "AI 情感温度",
            "需要 0.0 至 2.0 的数字或数字字符串，留空省略", "string", "",
            getter = { AppConfig.ttsEmotionLlmTemperature },
            setter = { AppConfig.ttsEmotionLlmTemperature = it as String }, apply = {},
            validator = { value ->
                value.takeIf { it.isJsonPrimitive && (it.asJsonPrimitive.isString || it.asJsonPrimitive.isNumber) }
                    ?.asString?.trim()?.takeIf { TtsEmotionTagger.parseTemperatureInput(it).first }
            }
        ),
        number(PreferKey.ttsEmotionLlmTimeoutSec, "tts", "AI 情感请求超时", "LLM 请求超时时间（秒）",
            TtsEmotionTagger.DEFAULT_TIMEOUT_SEC,
            10..120, { AppConfig.ttsEmotionLlmTimeoutSec }, { AppConfig.ttsEmotionLlmTimeoutSec = it }),
        number(PreferKey.ttsEmotionContextBefore, "tts", "AI 情感前文上下文", "打标时参考的前文段落数量（10 至 200）",
            TtsEmotionTagger.DEFAULT_CONTEXT_BEFORE,
            10..200, { AppConfig.ttsEmotionContextBefore }, { AppConfig.ttsEmotionContextBefore = it }),
        number(PreferKey.ttsEmotionContextAfter, "tts", "AI 情感后看上下文", "打标时参考的后文段落数量（5 至 100）",
            TtsEmotionTagger.DEFAULT_CONTEXT_AFTER,
            5..100, { AppConfig.ttsEmotionContextAfter }, { AppConfig.ttsEmotionContextAfter = it }),
        number(PreferKey.ttsEmotionBatchSize, "tts", "AI 情感单批段数", "单次 LLM 请求打标的段落数量（10 至 60）",
            TtsEmotionTagger.DEFAULT_BATCH_SIZE,
            10..60, { AppConfig.ttsEmotionBatchSize }, { AppConfig.ttsEmotionBatchSize = it }),
        number(PreferKey.ttsSynthesisConcurrency, "tts", "在线语音并发预合成", "在线 TTS 并发预合成请求路数（1 至 8）",
            3, 1..8, { AppConfig.ttsSynthesisConcurrency }, { AppConfig.ttsSynthesisConcurrency = it }) {
            if (BaseReadAloudService.isRun) ReadAloud.upReadAloudClass(true)
        },

        number(PreferKey.preDownloadNum, "behavior", "预下载章节数", "阅读时提前缓存的章节数量",
            10, 0..9999, { AppConfig.preDownloadNum }, { AppConfig.preDownloadNum = it }),
        number(PreferKey.threadCount, "behavior", "线程数", "书架更新的并发线程数量",
            16, 1..999, { AppConfig.threadCount }, { AppConfig.threadCount = it }) {
            postEvent(PreferKey.threadCount, "")
        },
        flag("autoRefresh", "behavior", "自动刷新", "启动时刷新书架", false, PreferKey.autoRefresh),
        flag(PreferKey.autoChangeSource, "behavior", "自动换源", "加载失败时自动尝试其他书源", true),
        flag(PreferKey.replaceEnableDefault, "behavior", "默认启用替换", "默认使用正文替换规则", true),
        flag(PreferKey.precisionSearch, "behavior", "精确搜索", "搜索时精确匹配书名或作者", false),
        flag(PreferKey.syncBookProgress, "behavior", "同步进度", "同步书籍的阅读位置", true),
        flag(PreferKey.enableReadRecord, "behavior", "阅读记录", "记录阅读时间和统计数据", true,
            set = { AppConfig.enableReadRecord = it }),
        flag(PreferKey.recordLog, "behavior", "记录日志", "启用应用调试日志", false) {
            LogUtils.upLevel()
            LiveEventBus.config().enableLogger(AppConfig.recordLog)
        },
        flag(PreferKey.webServiceWakeLock, "behavior", "Web 服务唤醒锁", "重启 Web 服务后保持后台运行", false,
            effect = "requires_restart"),
        flag(PreferKey.cronet, "behavior", "Cronet 网络引擎", "启用 Chromium Cronet 网络栈（按需下载组件）", false) {
            if (AppConfig.isCronet) Cronet.preDownload()
        },
        flag(PreferKey.optimizeRender, "behavior", "优化渲染", "使用设备支持的加速绘制方式", false,
            get = { AppConfig.optimizeRender }, set = {
                require(!it || CanvasRecorderFactory.isSupport) { "设备不支持优化渲染" }
                appCtx.putPrefBoolean(PreferKey.optimizeRender, it)
            }) {
            if (ReadBook.callBack != null) {
                ChapterProvider.upStyle()
                ReadBook.callBack?.upPageAnim(true)
                ReadBook.loadContent(false)
            }
        }
    ).plus(translationSettings()).associateBy { it.key }

    fun listSettings(category: String? = null, query: String? = null): Map<String, Any?> {
        val matches = settings.values.filter {
            (category.isNullOrBlank() || category.equals(it.category, true)) && it.matches(query.orEmpty().trim())
        }
        return onAgentMain {
            val apiKey = AppConfig.ttsEmotionLlmApiKey
            val translateKey = appCtx.getPrefString(translationKey).orEmpty()
            mapOf("settings" to matches.map { it.listed(if (it.category == "translation") translateKey else apiKey) })
        }
    }

    fun searchSettings(query: String, limit: Int = 10): List<Map<String, Any?>> =
        settings.values.asSequence().filter { it.matches(query.trim()) }
            .take(limit.coerceAtLeast(0)).map { it.schema() }.toList()

    internal fun validateUpdates(
        updates: JsonObject,
        savedCustomPresets: () -> List<StylePreset> = {
            runCatching { TranslateLlmConfig.load().customStylePresets }.getOrDefault(emptyList())
        }
    ): Pair<Map<String, Any>, MutableList<Map<String, String>>> {
        fun requestedKey(key: String) = updates.get(key)
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim().orEmpty()
        val errors = mutableListOf<Map<String, String>>()
        val pendingCustomPresets = updates.get(translationStylePresets)?.let(::parseStrictStylePresets)
        val effectiveCustomPresets by lazy { pendingCustomPresets ?: savedCustomPresets() }
        val valid = updates.entrySet().mapNotNull { (key, raw) ->
            val setting = settings[key]
            val value = when {
                setting == null -> null
                key == translationActivePreset -> validateActivePresetName(raw, effectiveCustomPresets)
                else -> setting.validate(raw)
            }
            if (setting == null || value == null) {
                val reason = when {
                    setting == null -> "不支持的设置"
                    setting.options != null -> "可选值：${setting.options.joinToString { "\"$it\"" }}"
                    setting.key == PreferKey.ttsEmotionLlmMaxTokens ||
                        setting.key == PreferKey.ttsEmotionLlmTemperature -> setting.description
                    setting.type == "string" -> "需要字符串：${setting.description}"
                    setting.type == "int" -> "需要 ${setting.min} 至 ${setting.max} 的整数"
                    else -> "需要布尔值"
                }
                val safeKey = if (setting == null) AgentAuth.redactSecrets(key,
                    requestedKey(PreferKey.ttsEmotionLlmApiKey), requestedKey(translationKey)) else key
                errors += mapOf("key" to safeKey, "reason" to reason)
                null
            } else {
                if (setting.secret && (value == "***" || value == "****")) null else key to value
            }
        }.toMap().toMutableMap()
        val activePreset = valid[translationActivePreset] as? String
        val customPrompt = valid[translationCustomPrompt] as? String
        if (!activePreset.isNullOrEmpty() && customPrompt != null) {
            val matched = (TranslateLlmConfig.BUILT_IN_STYLE_PRESETS + effectiveCustomPresets)
                .firstOrNull { it.name == activePreset }
            if (matched == null || matched.prompt.trim() != customPrompt) {
                valid.remove(translationActivePreset)
                errors += mapOf(
                    "key" to translationActivePreset,
                    "reason" to "预设「$activePreset」内容与同时提交的 $translationCustomPrompt 不一致"
                )
            }
        }
        return valid to errors
    }

    fun updateSettings(postData: String?): ReturnData {
        val updates = parseAgentObject(postData)?.get("updates")?.takeIf { it.isJsonObject }
            ?.asJsonObject ?: return ReturnData().setErrorMsg("缺少 updates 对象")
        val (valid, errors) = validateUpdates(updates)
        val applied = if (valid.isEmpty()) emptyList() else onAgentMain {
            valid.entries.groupBy { settings.getValue(it.key).category == "translation" }.flatMap { (translation, entries) ->
                val urlPref = if (translation) translationUrl else PreferKey.ttsEmotionLlmUrl
                val keyPref = if (translation) translationKey else PreferKey.ttsEmotionLlmApiKey
                applyValidated(
                    entries.associate { it.toPair() }, errors,
                    if (translation) appCtx.getPrefString(urlPref).orEmpty() else AppConfig.ttsEmotionLlmUrl,
                    if (translation) appCtx.getPrefString(keyPref).orEmpty() else AppConfig.ttsEmotionLlmApiKey,
                    writeEndpoint = { url, apiKey ->
                        appCtx.defaultSharedPreferences.edit {
                            putString(urlPref, url)
                            putString(keyPref, apiKey)
                        }
                    },
                    refresh = { if (!translation) refreshAgentTts() }, urlPref = urlPref, keyPref = keyPref
                )
            }
        }
        return ReturnData().setData(mapOf("applied" to applied, "errors" to errors))
    }

    internal fun applyValidated(
        valid: Map<String, Any>, errors: MutableList<Map<String, String>>,
        oldUrl: String, oldKey: String, writeEndpoint: (String, String) -> Unit, refresh: () -> Unit,
        urlPref: String = PreferKey.ttsEmotionLlmUrl, keyPref: String = PreferKey.ttsEmotionLlmApiKey
    ): List<Map<String, Any?>> {
        val applied = mutableListOf<Map<String, Any?>>()
        val url = valid[urlPref] as? String ?: oldUrl
        val supplied = valid[keyPref] as? String
        val clear = supplied == null && oldKey.isNotEmpty() && url != oldUrl &&
            !TtsEmotionTagger.sameLlmOrigin(oldUrl, url)
        val newKey = supplied ?: if (clear) "" else oldKey
        var changed = false
        // Never publish a new endpoint with the previous credential, even transiently.
        if (supplied != null && errors.any { it["key"] == urlPref }) {
            errors += mapOf("key" to keyPref, "reason" to "接口地址无效，密钥未更新")
        } else if (urlPref in valid || supplied != null) {
            try {
                if (url != oldUrl || newKey != oldKey) {
                    writeEndpoint(url, newKey)
                    changed = true
                }
                if (urlPref in valid) {
                    applied += settings.getValue(urlPref).result(oldUrl, url, oldKey, newKey)
                }
                if (supplied != null || clear) {
                    val result = settings.getValue(keyPref).result(oldKey, newKey, oldKey, newKey)
                    applied += if (clear) result + ("note" to "接口来源已变更，已清除旧密钥") else result
                }
            } catch (e: Exception) {
                for (key in listOf(urlPref, keyPref).filter { it in valid }) {
                    errors += mapOf("key" to key, "reason" to "接口地址或密钥设置失败")
                }
            }
        }
        fun applyOrder(key: String) = when (key) {
            translationStylePresets -> 0
            translationCustomPrompt -> 1
            translationActivePreset -> 2
            else -> 3
        }
        for ((key, value) in valid.entries.sortedBy { applyOrder(it.key) }) {
            if (key == urlPref || key == keyPref) continue
            val setting = settings.getValue(key)
            try {
                applied += setting.update(value, oldKey, newKey) {
                    if (key.startsWith("ttsEmotion")) changed = true
                }
            } catch (e: Exception) {
                val reason = AgentAuth.redactSecrets(e.message ?: "设置失败", oldKey, newKey)
                errors += mapOf("key" to key, "reason" to reason)
            }
        }
        if (changed) refresh()
        return applied
    }
}
