package io.legado.app.api.agent

import com.google.gson.JsonObject
import io.legado.app.BuildConfig
import io.legado.app.api.ReturnData
import io.legado.app.api.controller.TtsController
import io.legado.app.api.controller.WebAudioData
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.data.appDb
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.config.AppConfig
import io.legado.app.help.source.SourceHelp
import io.legado.app.model.Debug
import io.legado.app.model.localBook.TextFile
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.service.WebService
import io.legado.app.utils.GSON
import io.readr.app.translate.api.AgentTranslateController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.util.regex.Matcher
import java.util.regex.Pattern

// Some speech providers use a bare ?key= parameter or a Subscription-Key header.
private val providerKey = Regex("""(?i)(\b(?:subscription-)?key["']?\s*[:=]\s*["']?)[^&\s"';,\}]+""")

internal fun redactEngineField(value: String): String =
    providerKey.replace(AgentAuth.redactSecrets(value), "$1****")

internal fun listedTtsEngine(engine: HttpTTS): JsonObject = agentEntity(engine).apply {
    for ((key, value) in entrySet()) {
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) continue
        if (key == "emotionTagMode" || key == "emotionStyleOptions") continue
        addProperty(key, redactEngineField(value.asString))
    }
}

// In a search URL, key={{key}} is a search term placeholder, not an API key.
private val searchPlaceholder = Regex("""[?&]key=\{\{key\}\}(?=[&,#\s]|$)""", RegexOption.IGNORE_CASE)

internal fun redactSourceField(value: String): String {
    if (!searchPlaceholder.containsMatchIn(value)) return AgentAuth.redactSecrets(value)
    return buildString {
        var start = 0
        for (match in searchPlaceholder.findAll(value)) {
            append(AgentAuth.redactSecrets(value.substring(start, match.range.first)))
            append(match.value)
            start = match.range.last + 1
        }
        append(AgentAuth.redactSecrets(value.substring(start)))
    }
}

private val urlOptions = Regex("""\s*,\s*(?=\{)""")

internal fun JsonObject.stringInput(key: String): String? = get(key)?.let {
    require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "$key 必须是字符串" }
    it.asString
}

internal fun JsonObject.emotionMode(key: String, allowOff: Boolean): String? {
    val raw = stringInput(key)?.trim() ?: return null
    val mode = TtsEmotionTagger.normalizeMode(raw)
    require(mode != TtsEmotionTagger.MODE_OFF || (allowOff && raw.equals("off", true))) {
        "无效的 $key，可选值：" + (if (allowOff) "off、" else "") + "mimo、elevenlabs、style_var"
    }
    return mode
}

internal fun JsonObject.normalizeEmotionFields() {
    emotionMode("emotionTagMode", allowOff = true)?.let { addProperty("emotionTagMode", it) }
    if (get("emotionStyleOptions")?.isJsonNull == true) {
        addProperty("emotionStyleOptions", "")
    } else {
        stringInput("emotionStyleOptions")
    }
}

private fun ttsOrigin(url: String): Triple<String, String, Int>? {
    val endpoint = urlOptions.find(url)?.let { url.substring(0, it.range.first) } ?: url
    val parsed = endpoint.toHttpUrlOrNull() ?: return null
    return Triple(parsed.scheme, parsed.host, parsed.port)
}

private fun ttsOriginChanged(oldUrl: String, newUrl: String): Boolean {
    if (oldUrl == newUrl) return false
    val origin = ttsOrigin(oldUrl) ?: return true
    return origin != ttsOrigin(newUrl)
}

// Login caches are keyed by engine ID and can outlive the database row.
internal fun BaseSource.clearTtsLoginIfNeeded(oldUrl: String?, newUrl: String?) {
    if (oldUrl != null && newUrl != null && !ttsOriginChanged(oldUrl, newUrl)) return
    removeLoginInfo()
    removeLoginHeader()
}

internal fun mergeRedactedTtsUpdate(existing: JsonObject, update: JsonObject): JsonObject {
    val merged = existing.deepCopy()
    var suppliedHeader = false
    for ((key, value) in update.entrySet()) {
        if (key == "url" || key == "header") {
            if (value.isJsonNull) continue
            val field = if (value.isJsonPrimitive) value.asString else value.toString()
            if ("****" in field) {
                require(field == existing.field(key)?.let(::redactEngineField)) {
                    "检测到包含脱敏占位符 **** 的改动，请提供完整的 URL/Header 或留空以保留原值"
                }
                continue
            }
            if (key == "header") suppliedHeader = true
        } else if (key != "emotionStyleOptions" && value.isJsonPrimitive &&
            value.asJsonPrimitive.isString && "****" in value.asString
        ) {
            continue
        }
        merged.add(key, value)
    }
    val oldUrl = existing.field("url")
    val newUrl = merged.required("url")
    if (oldUrl != null && !suppliedHeader && !existing.field("header").isNullOrBlank()) {
        require(!ttsOriginChanged(oldUrl, newUrl)) {
            "修改 TTS 接口域名时请重新提供完整请求头，不可自动复用旧域名的认证凭据"
        }
    }
    return merged
}

internal suspend fun previewReplacement(
    text: String, pattern: String, replacement: String, isRegex: Boolean
): Map<String, Any> {
    val (after, count) = applyAgentReplacement(text, pattern, replacement, isRegex)
    return mapOf(
        "beforeSample" to text.safePrefix(2_000), "afterSample" to after.safePrefix(2_000),
        "changed" to (text != after), "matchCount" to count
    )
}

internal suspend fun applyAgentReplacement(
    text: String, pattern: String, replacement: String, isRegex: Boolean
): Pair<String, Int> {
    require(pattern.isNotEmpty()) { "替换规则不能为空" }
    require(!replacement.startsWith("@js:")) { "预览不支持 JavaScript" }
    val regex = if (isRegex) pattern.toRegex() else Regex.fromLiteral(pattern)
    val matcher = regex.toPattern().matcher(text)
    val value = if (isRegex) replacement else Matcher.quoteReplacement(replacement)
    val output = StringBuffer()
    var count = 0
    while (matcher.find()) {
        currentCoroutineContext().ensureActive()
        count++
        matcher.appendReplacement(output, value)
        require(output.length <= 1_000_000) { "替换结果过长" }
    }
    return (if (count == 0) text else matcher.appendTail(output).toString()) to count
}

internal class AgentDebugLog(private val emotionKey: String = "") : Debug.Callback {
    val done = CompletableDeferred<Int>()
    private val lines = mutableListOf<String>()
    private var bytesLeft = 32 * 1024
    private var truncated = false

    @Synchronized
    override fun printLog(state: Int, msg: String) {
        // As in BookSourceDebugWebSocket, omit raw page dumps.
        if (state == 10 || state == 20 || state == 30 || state == 40 || done.isCompleted) return
        if (!truncated) {
            for (line in msg.lineSequence()) {
                if (lines.size == 200 || bytesLeft <= 0) {
                    truncated = true
                    break
                }
                val safe = AgentAuth.redactSecrets(line, emotionKey)
                val bytes = safe.toByteArray()
                if (bytes.size > bytesLeft) {
                    var end = bytesLeft
                    while (end > 0 && bytes[end].toInt() and 0xc0 == 0x80) end--
                    if (end > 0) lines.add(String(bytes, 0, end, Charsets.UTF_8))
                    truncated = true
                    break
                }
                lines.add(safe)
                bytesLeft -= bytes.size + 1
            }
        }
        if (state == 1000 || state == -1) done.complete(state)
    }

    @Synchronized
    fun result(state: Int?) = mapOf(
        "ok" to (state == 1000), "state" to state, "timedOut" to (state == null),
        "logs" to lines.toList(), "truncated" to truncated
    )
}

internal fun cookieDomain(key: String): String? {
    val domain = key.substringBefore('|').trim().trimStart('.')
    val uri = if ("://" in domain) domain else "https://$domain"
    return runCatching { URI(uri).host?.lowercase() }.getOrNull()
}

object AgentRulesController {
    private val debugMutex = Mutex()

    internal fun sources(
        query: String, limit: Int, group: String? = null, enabledOnly: Boolean = false
    ): List<BookSourcePart> {
        val dao = appDb.bookSourceDao
        val entries = if (enabledOnly) dao.allEnabledPart else dao.allPart
        return entries.asSequence().filter { source ->
            matchesQuery(query, source.bookSourceName, source.bookSourceUrl, source.bookSourceGroup) &&
                (group == null || source.bookSourceGroup?.split(AppPattern.splitGroupRegex)
                    ?.any { it.trim().equals(group, ignoreCase = true) } == true)
        }.take(limit).toList()
    }

    fun getSources(parameters: Map<String, List<String>>): ReturnData = agentResult {
        sources(
            parameters.param("query").orEmpty(), parameters.pageSize(50), parameters.param("group"),
            parameters.param("enabledOnly").toBoolean()
        )
    }

    fun getSource(parameters: Map<String, List<String>>): ReturnData = agentResult {
        val url = requireNotNull(parameters.param("url")) { "缺少 url" }
        val source = requireNotNull(appDb.bookSourceDao.getBookSource(url)) { "未找到书源" }
        val loginKeys = source.getLoginHeaderMap()?.keys.orEmpty()
        GSON.toJsonTree(source).asJsonObject.apply {
            for (key in sourceRequestFields) {
                field(key)?.let { addProperty(key, redactSourceField(it)) }
            }
            addProperty("hasLoginHeader", loginKeys.isNotEmpty())
            add("loginHeaderKeys", GSON.toJsonTree(loginKeys))
        }
    }

    private val sourceRequestFields = listOf("header", "searchUrl", "exploreUrl", "loginUrl")

    fun saveSource(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val json = body.getAsJsonObject("source") ?: body
        val url = json.required("bookSourceUrl")
        json.required("bookSourceName")
        val previous by lazy { appDb.bookSourceDao.getBookSource(url)?.let { GSON.toJsonTree(it).asJsonObject } }
        for (key in sourceRequestFields) {
            val value = json.get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            if ("****" !in value) continue
            val original = previous?.field(key)
            require(original != null && value == redactSourceField(original)) {
                "检测到包含脱敏占位符 **** 的改动，请提供完整的 $key 或保持原样"
            }
            json.addProperty(key, original)
        }
        val source = GSON.fromJson(json, BookSource::class.java)
        appDb.bookSourceDao.insert(source)
        mapOf("bookSourceUrl" to url, "bookSourceName" to source.bookSourceName)
    }

    fun deleteSources(postData: String?): ReturnData = agentResult {
        val urls = requireNotNull(agentBody(postData).getAsJsonArray("urls")) { "缺少 urls" }
        val sources = urls.map { it.asString }.distinct().mapNotNull {
            appDb.bookSourceDao.getBookSource(it)
        }
        if (sources.isNotEmpty()) SourceHelp.deleteBookSources(sources)
        mapOf("deleted" to sources.size)
    }

    suspend fun debugSource(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val url = body.required("bookSourceUrl")
        val key = body.required("key")
        val timeoutSec = body.intParam("timeoutSec", 20).coerceIn(5, 45)
        debugMutex.withLock {
            val source = requireNotNull(appDb.bookSourceDao.getBookSource(url)) { "未找到书源" }
            val log = AgentDebugLog(AppConfig.ttsEmotionLlmApiKey)
            synchronized(Debug) {
                check(Debug.callback == null) { "已有调试任务正在运行，请稍后重试" }
                Debug.callback = log
            }
            try {
                val state = withTimeoutOrNull(timeoutSec * 1000L) {
                    Debug.startDebug(this, source, key)
                    log.done.await()
                }
                log.result(state)
            } finally {
                synchronized(Debug) {
                    if (Debug.callback === log) {
                        Debug.callback = null
                        Debug.cancelDebug(true)
                    }
                }
            }
        }
    }

    internal fun replaceRules(
        query: String, limit: Int, enabledOnly: Boolean = false
    ): List<JsonObject> {
        val dao = appDb.replaceRuleDao
        val rules = if (enabledOnly) dao.allEnabled else dao.all
        return rules.asSequence().filter {
            matchesQuery(query, it.name, it.group, it.pattern, it.scope)
        }.take(limit).map { agentEntity(it) }.toList()
    }

    fun getReplaceRules(parameters: Map<String, List<String>>): ReturnData = agentResult {
        replaceRules(
            parameters.param("query").orEmpty(), parameters.pageSize(100),
            parameters.param("enabledOnly").toBoolean()
        )
    }

    private fun parseReplaceRule(body: JsonObject): ReplaceRule {
        val json = when {
            !body.has("rule") -> body
            body["rule"].isJsonObject -> body.getAsJsonObject("rule")
            else -> agentBody(body.required("rule"))
        }
        require(!json.field("pattern").isNullOrEmpty()) { "替换规则不能为空" }
        require(json.get("replacement")?.isJsonNull != true) { "无效的 replacement" }
        return GSON.fromJson(json, ReplaceRule::class.java)
    }

    fun saveReplaceRule(postData: String?): ReturnData = agentResult {
        val rule = parseReplaceRule(agentBody(postData))
        require(rule.name.isNotBlank() && rule.isValid()) { "无效的替换规则" }
        val dao = appDb.replaceRuleDao
        if (rule.order == Int.MIN_VALUE) {
            rule.order = dao.findById(rule.id)?.order ?: (dao.maxOrder + 1)
        }
        rule.id = dao.insert(rule).first()
        ContentProcessor.upReplaceRules()
        agentEntity(rule)
    }

    fun deleteReplaceRule(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val ids = body.getAsJsonArray("ids")?.map { it.asString.toLong() }
            ?: listOf(body.required("id").toLong())
        require(ids.isNotEmpty()) { "缺少 ids" }
        val rules = appDb.replaceRuleDao.findByIds(*ids.toLongArray())
        if (rules.isNotEmpty()) {
            appDb.replaceRuleDao.delete(*rules.toTypedArray())
            ContentProcessor.upReplaceRules()
        }
        mapOf("deleted" to rules.size)
    }

    suspend fun testReplaceRule(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val rule = parseReplaceRule(body)
        val raw = body.field("text") ?: run {
            val book = agentBook(body.required("bookUrl"))
            val index = body.intParam("chapterIndex", book.durChapterIndex)
            val chapter = requireNotNull(appDb.bookChapterDao.getChapter(book.bookUrl, index)) {
                "未找到章节"
            }
            val result = AgentChapterReader(book).read(chapter)
            result.skippedReason?.let { error(it) }
            result.text
        }
        withAgentDeadline(rule.getValidTimeoutMillisecond()) {
            try {
                previewReplacement(raw.safePrefix(60_000), rule.pattern, rule.replacement, rule.isRegex)
            } catch (_: StackOverflowError) {
                error("正则表达式过于复杂")
            }
        } ?: error("替换超时")
    }

    internal fun txtTocRules(
        query: String, limit: Int, enabledOnly: Boolean = false
    ): List<JsonObject> {
        val dao = appDb.txtTocRuleDao
        val rules = if (enabledOnly) dao.enabled else dao.all
        return rules.asSequence().filter {
            matchesQuery(query, it.name, it.rule, it.example)
        }.take(limit).map { agentEntity(it) }.toList()
    }

    fun getTxtTocRules(parameters: Map<String, List<String>>): ReturnData = agentResult {
        txtTocRules(
            parameters.param("query").orEmpty(), Int.MAX_VALUE,
            parameters.param("enabledOnly").toBoolean()
        )
    }

    fun saveTxtTocRule(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val json = if (body.get("rule")?.isJsonObject == true) body.getAsJsonObject("rule") else body
        json.required("name")
        Pattern.compile(json.required("rule"), Pattern.MULTILINE)
        val rule = GSON.fromJson(json, TxtTocRule::class.java)
        val dao = appDb.txtTocRuleDao
        if (rule.id == 0L) rule.id = System.currentTimeMillis()
        if (rule.serialNumber < 0) {
            rule.serialNumber = dao.get(rule.id)?.serialNumber ?: (dao.maxOrder + 1)
        }
        dao.insert(rule)
        agentEntity(rule)
    }

    fun deleteTxtTocRule(postData: String?): ReturnData = agentResult {
        val id = agentBody(postData).required("id").toLong()
        val rule = requireNotNull(appDb.txtTocRuleDao.get(id)) { "未找到目录规则" }
        appDb.txtTocRuleDao.delete(rule)
        true
    }

    suspend fun previewTxtTocRule(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val book = agentBook(body.required("bookUrl"))
        val safeBook = book.localWithoutRecovery() ?: error("本地文件不存在或不可读")
        val preview = TextFile.previewChapters(safeBook, body.required("rule"))
        mapOf(
            "sampleChapterCount" to preview.sampleChapterCount,
            "sampleTitles" to preview.sampleTitles, "isFullFile" to preview.isFullFile,
            "errorMsg" to preview.errorMsg
        )
    }

    fun getTtsEngines(): ReturnData = agentResult {
        val engines = appDb.httpTTSDao.all
        val configured = AppConfig.ttsEngine?.toLongOrNull()
        val selected = engines.find { it.id == configured }
        mapOf(
            "defaultId" to selected?.id?.toString(),
            "usingSystemTts" to (selected == null),
            "speechRate" to AppConfig.speechRatePlay + 5,
            "emotionEnabled" to AppConfig.ttsEmotionEnabled,
            "emotionLlmConfigured" to TtsEmotionTagger.isConfigured(),
            "engines" to engines.map(::listedTtsEngine)
        )
    }

    fun saveTtsEngine(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val update = body.getAsJsonObject("engine") ?: body
        update.normalizeEmotionFields()
        val old = update.field("id")?.toLong()?.let { appDb.httpTTSDao.get(it) }
        val existing = old?.let { GSON.toJsonTree(it).asJsonObject } ?: JsonObject()
        val json = mergeRedactedTtsUpdate(existing, update)
        json.required("name")
        json.required("url")
        val engine = GSON.fromJson(json, HttpTTS::class.java)
        engine.lastUpdateTime = System.currentTimeMillis()
        engine.clearTtsLoginIfNeeded(old?.url, engine.url)
        appDb.httpTTSDao.insert(engine)
        onAgentMain { refreshAgentTts(engine.id) }
        mapOf("id" to engine.id.toString(), "name" to engine.name)
    }

    fun deleteTtsEngine(postData: String?): ReturnData = agentResult {
        val id = agentBody(postData).required("id").toLong()
        val engine = requireNotNull(appDb.httpTTSDao.get(id)) { "未找到朗读引擎" }
        engine.clearTtsLoginIfNeeded(engine.url, null)
        appDb.httpTTSDao.delete(engine)
        true
    }

    suspend fun testTtsEngine(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val id = body.required("id").toLong()
        val name = appDb.httpTTSDao.getName(id)
        if (body.field("text").isNullOrBlank()) body.addProperty("text", "你好，这是朗读测试。")
        val start = System.nanoTime()
        val response = withAgentDeadline(85_000L) {
            TtsController.synthesize(body.toString())
        }
        val latencyMs = (System.nanoTime() - start) / 1_000_000L
        if (response == null) {
            return@agentResult mapOf(
                "ok" to false,
                "id" to id.toString(),
                "name" to name,
                "latencyMs" to latencyMs,
                "contentType" to null,
                "bytes" to 0,
                "error" to "朗读合成测试超时（85s）"
            )
        }
        val audio = response.data as? WebAudioData
        buildMap<String, Any?> {
            put("ok", audio != null)
            put("id", id.toString())
            put("name", name)
            put("latencyMs", latencyMs)
            put("contentType", audio?.contentType)
            put("bytes", audio?.bytes?.size ?: 0)
            if (audio == null) put("error", redactEngineField(response.errorMsg).safePrefix(512))
        }
    }

    suspend fun testTtsEmotion(postData: String?): ReturnData = agentResult {
        val input = EmotionTestInput.parse(postData)
        val engine = input.defaultEngine {
            AppConfig.ttsEngine?.toLongOrNull()?.let { appDb.httpTTSDao.get(it) }
        }
        val config = TtsEmotionTagger.currentLlmParams()
        input.runTest(engine, config.url, config.apiKey, config.model, config.params, AppConfig.agentApiToken)
    }

    fun getDiagnostics(): ReturnData = agentResult {
        val secrets = (listOf(AppConfig.ttsEmotionLlmApiKey) + AgentTranslateController.collectTranslateSecrets())
            .filter { it.isNotBlank() }
            .distinct()
            .toTypedArray()
        val recentLogs = synchronized(AppLog) { AppLog.logs }.asSequence()
            .flatMap { it.second.lineSequence() }.take(100)
            .map { AgentAuth.redactSecrets(it, *secrets).safePrefix(2_000) }.toList()
        // CookieDao.getOkHttpCookies only covers legacy pipe-delimited keys.
        // Project just the primary key, never the cookie column.
        val domains = appDb.openHelper.readableDatabase.query("SELECT url FROM cookies").use { cursor ->
            buildSet {
                while (cursor.moveToNext()) cookieDomain(cursor.getString(0))?.let { add(it) }
            }
        }
        mapOf(
            "appVersion" to BuildConfig.VERSION_NAME,
            "webServiceRunning" to WebService.isRun,
            "hostAddress" to WebService.hostAddress,
            "recordLog" to AppConfig.recordLog,
            "recentLogs" to recentLogs,
            "cookieDomains" to domains,
            "backupPath" to AppConfig.backupPath
        )
    }
}
