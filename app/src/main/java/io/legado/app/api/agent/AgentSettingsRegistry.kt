package io.legado.app.api.agent

import android.os.Looper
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
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.config.notifyTypographyChanged
import io.legado.app.utils.ChineseUtils
import io.legado.app.utils.LogUtils
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefString
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import splitties.init.appCtx

internal fun <T> onAgentMain(block: () -> T): T =
    if (Looper.myLooper() == Looper.getMainLooper()) block()
    else runBlocking(Dispatchers.Main) { block() }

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
        val getter: () -> Any?,
        val setter: (Any) -> Unit,
        val apply: () -> Unit
    ) {
        fun schema(): Map<String, Any?> = mapOf(
            "key" to key, "category" to category, "label" to label, "description" to description,
            "type" to type, "defaultValue" to defaultValue, "options" to options,
            "min" to min, "max" to max, "effect" to effect
        )

        fun matches(query: String): Boolean =
            query.isBlank() || key.contains(query, true) || category.contains(query, true) ||
                label.contains(query, true) || description.contains(query, true)

        fun validate(value: JsonElement): Any? {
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
        pref: String = key, get: () -> String = { appCtx.getPrefString(pref) ?: options.first() },
        set: (String) -> Unit = { appCtx.putPrefString(pref, it) }, apply: () -> Unit
    ) = Setting(
        key, category, label, description, "enum", options.first(), options = options,
        getter = get, setter = { set(it as String) }, apply = apply
    )

    private fun updateSpeechRate() {
        if (BaseReadAloudService.isRun) ReadAloud.upTtsSpeechRate(appCtx)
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
    ).associateBy { it.key }

    fun listSettings(category: String? = null, query: String? = null): Map<String, Any?> {
        val matches = settings.values.filter {
            (category.isNullOrBlank() || category.equals(it.category, true)) && it.matches(query.orEmpty().trim())
        }
        return onAgentMain {
            mapOf("settings" to matches.map { it.schema() + ("value" to it.getter()) })
        }
    }

    fun searchSettings(query: String, limit: Int = 10): List<Map<String, Any?>> =
        settings.values.asSequence().filter { it.matches(query.trim()) }
            .take(limit.coerceAtLeast(0)).map { it.schema() }.toList()

    fun updateSettings(postData: String?): ReturnData {
        val updates = parseAgentObject(postData)?.get("updates")?.takeIf { it.isJsonObject }
            ?.asJsonObject ?: return ReturnData().setErrorMsg("缺少 updates 对象")
        val applied = mutableListOf<Map<String, Any?>>()
        val errors = mutableListOf<Map<String, String>>()
        val valid = updates.entrySet().mapNotNull { (key, raw) ->
            val setting = settings[key]
            val value = setting?.validate(raw)
            if (setting == null || value == null) {
                val reason = when {
                    setting == null -> "不支持的设置"
                    setting.options != null -> "可选值：${setting.options.joinToString()}"
                    setting.type == "int" -> "需要 ${setting.min} 至 ${setting.max} 的整数"
                    else -> "需要布尔值"
                }
                errors += mapOf("key" to key, "reason" to reason)
                null
            } else {
                setting to value
            }
        }
        if (valid.isNotEmpty()) onAgentMain {
            valid.forEach { (setting, value) ->
                try {
                    val before = setting.getter()
                    if (before != value) {
                        setting.setter(value)
                        setting.apply()
                    }
                    applied += mapOf(
                        "key" to setting.key, "before" to before, "after" to setting.getter(),
                        "status" to setting.effect
                    )
                } catch (e: Exception) {
                    errors += mapOf(
                        "key" to setting.key, "reason" to AgentAuth.redactSecrets(e.message ?: "设置失败")
                    )
                }
            }
        }
        return ReturnData().setData(mapOf("applied" to applied, "errors" to errors))
    }
}
