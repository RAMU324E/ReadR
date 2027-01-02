package io.readr.app.llm

import android.content.Context
import androidx.preference.PreferenceManager
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import splitties.init.appCtx

internal val Context.defaultSharedPreferences
    get() = PreferenceManager.getDefaultSharedPreferences(this)

data class StylePreset(
    @SerializedName("name") val name: String,
    @SerializedName("prompt") val prompt: String
)

data class ResolvedEndpoint(
    val chatCompletionsUrl: String,
    val apiKey: String,
    val model: String,
    val reasoningEffort: String,
    val temperature: Double?,
    val maxTokens: Int,
    val timeoutSec: Int,
    val enableNativeWebSearch: Boolean
)

data class TranslateLlmConfig(
    val enabled: Boolean = false,
    val useSharedEndpoint: Boolean = true,
    val apiUrl: String = "",
    val apiKey: String = "",
    val mainModel: String = "",
    val subModel: String = "",
    val reasoningEffort: String = "low",
    val temperature: Double? = 0.3,
    val maxTokens: Int = 8192,
    val timeoutSec: Int = 120,
    val enableNativeWebSearch: Boolean = true,
    val autoContinueBuffer: Boolean = false,
    val autoContinueThreshold: Int = 1,
    val autoContinueCount: Int = 3,
    val targetLang: String = "简体中文",
    val splitLongBilingual: Boolean = true,
    val customPrompt: String = "",
    val activePresetName: String = "",
    val customStylePresets: List<StylePreset> = emptyList()
) {
    fun resolveMain() = resolve(mainModel)

    fun resolveSub() = resolve(subModel.ifBlank { mainModel })

    private fun resolve(model: String): ResolvedEndpoint? {
        val shared = if (useSharedEndpoint) appCtx.defaultSharedPreferences.all else null
        val url = if (shared == null) apiUrl else shared["ttsEmotionLlmUrl"] as? String ?: ""
        val key = if (shared == null) apiKey else shared["ttsEmotionLlmApiKey"] as? String ?: ""
        val selected = model.ifBlank { shared?.get("ttsEmotionLlmModel") as? String ?: "" }
        if (selected.isBlank()) return null
        return ResolvedEndpoint(
            normalizeChatUrl(url) ?: return null, key.trim(), selected.trim(),
            reasoningEffort, temperature, maxTokens, timeoutSec, enableNativeWebSearch
        )
    }

    fun save() {
        val resolvedPreset = resolveActivePresetName(customPrompt, activePresetName, customStylePresets)
        appCtx.defaultSharedPreferences.edit()
            .putBoolean(PREFIX + "enabled", enabled)
            .putBoolean(PREFIX + "use_shared_endpoint", useSharedEndpoint)
            .putString(PREFIX + "api_url", apiUrl)
            .putString(PREFIX + "api_key", apiKey)
            .putString(PREFIX + "main_model", mainModel)
            .putString(PREFIX + "sub_model", subModel)
            .putString(PREFIX + "reasoning_effort", reasoningEffort)
            .putString(PREFIX + "temperature", temperature?.toString().orEmpty())
            .putInt(PREFIX + "max_tokens", maxTokens)
            .putInt(PREFIX + "timeout_sec", timeoutSec)
            .putBoolean(PREFIX + "enable_native_web_search", enableNativeWebSearch)
            .putBoolean(PREFIX + "auto_continue_buffer", autoContinueBuffer)
            .putInt(PREFIX + "auto_continue_threshold", autoContinueThreshold)
            .putInt(PREFIX + "auto_continue_count", autoContinueCount)
            .putString(PREFIX + "target_lang", targetLang)
            .putBoolean(PREFIX + "split_long_bilingual", splitLongBilingual)
            .putString(PREFIX + "custom_prompt", customPrompt)
            .putString(PREFIX + "active_preset_name", resolvedPreset)
            .putString(PREFIX + "style_presets", serializeStylePresets(customStylePresets))
            .apply()
    }

    companion object {
        private const val PREFIX = "readr_translate_"
        private val gson = Gson()
        private val presetListType = object : TypeToken<List<StylePreset>>() {}.type

        val BUILT_IN_STYLE_PRESETS: List<StylePreset> = listOf(
            StylePreset("默认直译", ""),
            StylePreset("日式轻小说", "日式轻小说文风：保留敬称语感、角色口癖与吐槽节奏，对白鲜活自然。"),
            StylePreset("无删减原味", "忠实直译原味：完整保留全部成人/感官描写、粗口与情绪张力，不删减、不柔化、不自我审查。"),
            StylePreset("正剧奇幻", "正剧奇幻文风：行文克制考究，贵族礼仪、称号与设定术语严谨统一。")
        )

        fun parseStylePresets(raw: String): List<StylePreset> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                gson.fromJson<List<StylePreset?>>(raw, presetListType).orEmpty()
                    .mapNotNull { preset ->
                        val name = preset?.name.orEmpty().trim()
                        if (name.isEmpty()) null else StylePreset(name, preset?.prompt.orEmpty().trim())
                    }
            }.getOrDefault(emptyList())
        }

        fun serializeStylePresets(presets: List<StylePreset>): String = gson.toJson(presets)

        fun resolveActivePresetName(
            prompt: String,
            activePresetName: String = "",
            custom: List<StylePreset> = load().customStylePresets,
        ): String {
            val trimmed = prompt.trim()
            val explicit = activePresetName.trim()
            if (explicit.isNotEmpty()) {
                val matched = (BUILT_IN_STYLE_PRESETS + custom).firstOrNull { it.name == explicit }
                if (matched != null && matched.prompt.trim() == trimmed) return matched.name
            }
            if (trimmed.isEmpty()) return BUILT_IN_STYLE_PRESETS.first().name
            if (explicit.isEmpty()) {
                (BUILT_IN_STYLE_PRESETS + custom).firstOrNull { it.prompt.trim() == trimmed }?.let { return it.name }
            }
            return ""
        }

        fun saveCustomPrompt(prompt: String, presetName: String? = null) {
            val trimmed = prompt.trim()
            val current = load()
            val resolvedName = if (presetName != null) {
                resolveActivePresetName(trimmed, presetName, current.customStylePresets)
            } else {
                resolveActivePresetName(trimmed, current.activePresetName, current.customStylePresets)
                    .ifEmpty { resolveActivePresetName(trimmed, "", current.customStylePresets) }
            }
            appCtx.defaultSharedPreferences.edit()
                .putString(PREFIX + "custom_prompt", trimmed)
                .putString(PREFIX + "active_preset_name", resolvedName)
                .apply()
        }

        fun saveCustomStylePresets(presets: List<StylePreset>) {
            appCtx.defaultSharedPreferences.edit()
                .putString(PREFIX + "style_presets", serializeStylePresets(presets))
                .apply()
        }

        fun isEnabled(): Boolean = runCatching {
            appCtx.defaultSharedPreferences.getBoolean(PREFIX + "enabled", false)
        }.getOrDefault(false)

        fun setEnabled(enabled: Boolean) {
            appCtx.defaultSharedPreferences.edit()
                .putBoolean(PREFIX + "enabled", enabled)
                .apply()
        }

        fun isSplitLongBilingual(): Boolean = runCatching {
            appCtx.defaultSharedPreferences.getBoolean(PREFIX + "split_long_bilingual", true)
        }.getOrDefault(true)

        fun setSplitLongBilingual(enabled: Boolean) {
            appCtx.defaultSharedPreferences.edit()
                .putBoolean(PREFIX + "split_long_bilingual", enabled)
                .apply()
        }

        fun load(): TranslateLlmConfig = with(appCtx.defaultSharedPreferences) {
            val defaults = TranslateLlmConfig()
            fun string(key: String, default: String = "") = getString(PREFIX + key, default).orEmpty()
            TranslateLlmConfig(
                enabled = getBoolean(PREFIX + "enabled", defaults.enabled),
                useSharedEndpoint = getBoolean(PREFIX + "use_shared_endpoint", defaults.useSharedEndpoint),
                apiUrl = string("api_url"),
                apiKey = string("api_key"),
                mainModel = string("main_model"),
                subModel = string("sub_model"),
                reasoningEffort = string("reasoning_effort", defaults.reasoningEffort),
                temperature = string("temperature", defaults.temperature.toString()).toDoubleOrNull(),
                maxTokens = getInt(PREFIX + "max_tokens", defaults.maxTokens),
                timeoutSec = getInt(PREFIX + "timeout_sec", defaults.timeoutSec),
                enableNativeWebSearch = getBoolean(PREFIX + "enable_native_web_search", defaults.enableNativeWebSearch),
                autoContinueBuffer = getBoolean(PREFIX + "auto_continue_buffer", defaults.autoContinueBuffer),
                autoContinueThreshold = getInt(PREFIX + "auto_continue_threshold", defaults.autoContinueThreshold),
                autoContinueCount = getInt(PREFIX + "auto_continue_count", defaults.autoContinueCount),
                targetLang = string("target_lang", defaults.targetLang),
                splitLongBilingual = getBoolean(PREFIX + "split_long_bilingual", defaults.splitLongBilingual),
                customPrompt = string("custom_prompt", defaults.customPrompt),
                activePresetName = string("active_preset_name", defaults.activePresetName),
                customStylePresets = parseStylePresets(string("style_presets"))
            )
        }

        fun parseHttpUrl(raw: String): HttpUrl? {
            val url = raw.trim()
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
            if (url.substringAfter("://").firstOrNull() in listOf('/', '\\') || url.any(Char::isWhitespace)) return null
            return url.toHttpUrlOrNull()
        }

        fun normalizeChatUrl(raw: String): String? {
            val base = parseHttpUrl(raw) ?: return null
            val segments = base.pathSegments.dropLastWhile { it.isEmpty() }
            val builder = base.newBuilder().encodedPath(base.encodedPath.trimEnd('/').ifEmpty { "/" })
            val last = segments.lastOrNull()
            if (!last.equals("completions", true) || !segments.getOrNull(segments.size - 2).equals("chat", true)) {
                if (!last.equals("v1", true)) builder.addPathSegment("v1")
                builder.addPathSegments("chat/completions")
            }
            return builder.build().toString()
        }
    }
}
