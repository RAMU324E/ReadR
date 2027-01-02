package io.legado.app.api.agent

import android.net.Uri
import androidx.annotation.Keep
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.BuildConfig
import io.legado.app.api.ReturnData
import io.legado.app.api.controller.BookController
import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.FootnoteText
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isEpub
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isMobi
import io.legado.app.help.book.isNotShelf
import io.legado.app.help.book.isPdf
import io.legado.app.help.book.isType
import io.legado.app.help.book.isUmd
import io.legado.app.help.book.isUpError
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.resolveExternalDocumentFile
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.model.localBook.EpubFile
import io.legado.app.model.localBook.MobiFile
import io.legado.app.model.localBook.PdfFile
import io.legado.app.model.localBook.TextFile
import io.legado.app.model.localBook.UmdFile
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.GSON
import io.legado.app.utils.postEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import splitties.init.appCtx
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

internal inline fun agentResult(block: () -> Any): ReturnData = try {
    ReturnData().setData(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    ReturnData().setErrorMsg(AgentAuth.redactSecrets(e.message ?: "请求失败").safePrefix(512))
}

internal fun agentBody(data: String?): JsonObject =
    JsonParser.parseString(requireNotNull(data) { "缺少请求体" }).asJsonObject

internal fun JsonObject.field(key: String): String? = get(key)?.takeUnless { it.isJsonNull }?.asString

internal fun JsonObject.required(key: String): String =
    requireNotNull(field(key)?.takeIf { it.isNotBlank() }) { "缺少参数 $key" }

internal fun JsonObject.intParam(key: String, default: Int): Int = field(key)?.toInt() ?: default

internal fun JsonObject.flag(key: String, default: Boolean): Boolean =
    field(key)?.lowercase()?.toBooleanStrict() ?: default

internal fun Map<String, List<String>>.param(key: String): String? =
    get(key)?.firstOrNull()?.takeIf { it.isNotBlank() }

internal fun Map<String, List<String>>.pageSize(default: Int, max: Int = 200): Int =
    (param("limit")?.toInt() ?: default).coerceIn(1, max)

internal fun matchesQuery(query: String, vararg fields: String?): Boolean =
    query.isEmpty() || fields.any { it?.contains(query, ignoreCase = true) == true }

internal fun agentBook(url: String): Book =
    requireNotNull(appDb.bookDao.getBook(url)) { "未找到书籍" }

internal fun agentEntity(entity: Any, idKey: String = "id"): JsonObject =
    GSON.toJsonTree(entity).asJsonObject.apply { addProperty(idKey, required(idKey)) }

internal fun bookmarkVisible(
    progress: Map<Pair<String, String>, Int>?, name: String, author: String, index: Int
): Boolean {
    if (progress == null) return true
    val current = progress[name to author] ?: return false
    return index <= current
}

internal fun String.safePrefix(limit: Int): String {
    if (length <= limit) return this
    if (limit <= 0) return ""
    return take(if (this[limit - 1].isHighSurrogate()) limit - 1 else limit)
}

internal fun extractSnippet(text: String, query: String): String? {
    if (query.isBlank()) return null
    val match = text.indexOf(query, ignoreCase = true)
    if (match < 0) return null
    val width = minOf(80, text.length)
    var start = (match - (width - query.length).coerceAtLeast(0) / 2)
        .coerceIn(0, text.length - width)
    if (start > 0 && text[start].isLowSurrogate()) start++
    return text.substring(start, minOf(start + width + 1, text.length)).safePrefix(width)
}

internal data class ChapterSelection(val indices: List<Int>, val spoilerGuardApplied: Boolean)

internal fun clampChapterIndices(
    requested: List<Int>,
    current: Int,
    upToCurrentProgress: Boolean
): ChapterSelection {
    val guarded = upToCurrentProgress && requested.any { it > current }
    val indices = requested.asSequence()
        .filter { it >= 0 && (!upToCurrentProgress || it <= current) }
        .distinct().take(10).toList()
    return ChapterSelection(indices, guarded)
}

@Keep
internal data class ChapterText(
    val index: Int, val title: String, val text: String,
    val cached: Boolean = true, val skippedReason: String? = null
)

// Probe the stored path directly. LocalBook.getBookInputStream can restore a
// missing file from WebDAV, and LocalBook.getContent turns failures into text.
private fun Book.hasReadableFile(): Boolean = try {
    val uri = Uri.parse(bookUrl)
    when (uri.scheme) {
        "content" -> {
            val readable = try {
                appCtx.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true
            } catch (_: Exception) {
                false
            }
            // Migrated SAF grants may be unavailable even when the file is readable.
            readable || resolveExternalDocumentFile(bookUrl)?.let {
                it.isFile && it.canRead() && it.length() > 0
            } == true
        }
        "file", null -> File(if (uri.scheme == null) bookUrl else uri.path.orEmpty()).let {
            it.isFile && it.canRead()
        }
        else -> false
    }
} catch (_: Exception) {
    false
}

internal fun Book.localWithoutRecovery(): Book? =
    if (!hasReadableFile()) null
    else copy(origin = BookType.localTag, type = type and BookType.archive.inv())

internal class AgentChapterReader(private val book: Book, private val cachedOnly: Boolean = true) {
    private val local by lazy {
        if (!cachedOnly) book else book.localWithoutRecovery()
    }

    fun isCached(chapter: BookChapter): Boolean =
        if (book.isLocal) local != null else BookHelp.hasContent(book, chapter)

    suspend fun read(chapter: BookChapter): ChapterText {
        val cached = try {
            if (book.isLocal) {
                local?.let {
                    when {
                        it.isEpub -> EpubFile.getContent(it, chapter)
                        it.isUmd -> UmdFile.getContent(it, chapter)
                        it.isPdf -> PdfFile.getContent(it, chapter)
                        it.isMobi -> MobiFile.getContent(it, chapter)
                        else -> TextFile.getContent(it, chapter)
                    }
                }
            } else if (BookHelp.hasContent(book, chapter)) {
                BookHelp.getContent(book, chapter)
            } else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (!cached.isNullOrEmpty()) return ChapterText(chapter.index, chapter.title, cached)
        if (!cachedOnly && !book.isLocal) {
            currentCoroutineContext().ensureActive()
            appDb.bookSourceDao.getBookSource(book.origin)?.let {
                val text = WebBook.getContentAwait(it, book, chapter)
                return ChapterText(chapter.index, chapter.title, text, cached = false)
            }
        }
        val reason = if (book.isLocal) "local_file_missing" else "not_cached"
        return ChapterText(chapter.index, chapter.title, "", cached = false, skippedReason = reason)
    }
}

internal suspend fun cleanAgentText(raw: String, rules: List<ReplaceRule>): String {
    var text = FootnoteText.parseCombined(raw).text
    for (rule in rules) {
        if (!rule.isEnabled || rule.pattern.isEmpty() || rule.replacement.startsWith("@js:")) continue
        val before = text
        try {
            text = withAgentDeadline(rule.getValidTimeoutMillisecond()) {
                applyAgentReplacement(before, rule.pattern, rule.replacement, rule.isRegex).first
            } ?: before
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Invalid regex or replacement: leave this rule and the original text intact.
        } catch (_: StackOverflowError) {
            // A deeply recursive regex can exhaust the matcher stack before its deadline.
        }
    }
    return text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
}

internal suspend fun truncateChapters(
    indices: List<Int>,
    maxChars: Int,
    load: suspend (Int) -> ChapterText?
): Pair<List<ChapterText>, Boolean> {
    val result = mutableListOf<ChapterText>()
    var remaining = maxChars
    for (index in indices) {
        if (remaining <= 0) return result to true
        val chapter = load(index) ?: continue
        if (chapter.text.length > remaining) {
            result.add(chapter.copy(text = chapter.text.safePrefix(remaining)))
            return result to true
        }
        result.add(chapter)
        remaining -= chapter.text.length
    }
    return result to false
}

// A blocking file read or regex match may ignore coroutine cancellation. Bound the
// worker pool and the caller's wait separately; cancel the worker on every exit.
private val agentWorkers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(4))

internal suspend fun <T : Any> withAgentDeadline(timeoutMs: Long, work: suspend () -> T): T? {
    val task = agentWorkers.async { work() }
    return try {
        withTimeoutOrNull(timeoutMs) { task.await() }
    } finally {
        task.cancel()
    }
}

object AgentContentController {
    private fun shelfBooks() = appDb.bookDao.all.filterNot { it.isNotShelf }

    private fun List<Book>.lastRead() = asSequence().filter { it.isType(BookType.text) }
        .maxByOrNull { it.durChapterTime }

    private val defaultScopes = setOf(
        "books", "bookmarks", "sources", "replace_rules", "txt_toc_rules", "tts_engines", "settings"
    )

    private fun Book.summary() = mapOf(
        "bookUrl" to bookUrl, "name" to name, "author" to author,
        "durChapterIndex" to durChapterIndex, "durChapterTitle" to durChapterTitle,
        "totalChapterNum" to totalChapterNum, "isLocal" to isLocal
    )

    fun getStatus(): ReturnData = agentResult {
        val sources = appDb.bookSourceDao.allPart
        val shelf = shelfBooks()
        mapOf(
            "packageName" to appCtx.packageName,
            "appVersion" to BuildConfig.VERSION_NAME,
            "versionCode" to BuildConfig.VERSION_CODE,
            "webPort" to AppConfig.webPort,
            "agentLoopbackOnly" to AppConfig.agentLoopbackOnly,
            "counts" to mapOf(
                "books" to shelf.size,
                "bookGroups" to appDb.bookGroupDao.all.size,
                "bookSources" to sources.size,
                "enabledBookSources" to sources.count { it.enabled },
                "rssSources" to appDb.rssSourceDao.size,
                "replaceRules" to appDb.replaceRuleDao.all.size,
                "txtTocRules" to appDb.txtTocRuleDao.count,
                "bookmarks" to appDb.bookmarkDao.all.size,
                "ttsEngines" to appDb.httpTTSDao.count
            ),
            "lastReadBook" to shelf.lastRead()?.summary()
        )
    }

    private fun Book.matches(query: String) =
        matchesQuery(query, name, author, kind, originName, intro, customIntro)

    private fun Book.toc(guard: Boolean) = if (guard) {
        appDb.bookChapterDao.getChapterList(bookUrl, 0, durChapterIndex)
    } else {
        appDb.bookChapterDao.getChapterList(bookUrl)
    }

    private fun BookChapter.summary(reader: AgentChapterReader) = mapOf(
        "index" to index, "title" to title, "isVolume" to isVolume,
        "isCached" to reader.isCached(this)
    )

    suspend fun find(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val query = body.required("query").trim()
        val url = body.field("bookUrl")?.takeIf { it.isNotBlank() }
        val scopes = body.getAsJsonArray("scopes")?.map { it.asString }?.toSet()
            ?: if (url == null) defaultScopes else defaultScopes + setOf("toc", "content")
        val limit = body.intParam("maxPerScope", 10).coerceIn(1, 30)
        val guard = body.flag("upToCurrentProgress", true)
        val book = url?.let(::agentBook)
        val shelf by lazy { shelfBooks() }
        val results = linkedMapOf<String, Any>()
        var truncated = false
        if ("books" in scopes) {
            results["books"] = shelf.asSequence().filter { it.matches(query) }
                .take(limit).map { it.summary() }.toList()
        }
        if ("bookmarks" in scopes) {
            results["bookmarks"] = bookmarks(book, query, guard, limit) { shelf }
        }
        if ("sources" in scopes) results["sources"] = AgentRulesController.sources(query, limit)
        if ("replace_rules" in scopes) {
            results["replace_rules"] = AgentRulesController.replaceRules(query, limit)
        }
        if ("txt_toc_rules" in scopes) {
            results["txt_toc_rules"] = AgentRulesController.txtTocRules(query, limit)
        }
        if ("tts_engines" in scopes) {
            results["tts_engines"] = appDb.httpTTSDao.all.asSequence()
                .filter { it.name.contains(query, ignoreCase = true) }
                .take(limit).map { mapOf("id" to it.id.toString(), "name" to it.name) }.toList()
        }
        if ("settings" in scopes) {
            results["settings"] = AgentSettingsRegistry.searchSettings(query, limit)
        }
        if ("toc" in scopes || "content" in scopes) {
            val target = requireNotNull(book ?: shelf.lastRead()) { "未找到书籍" }
            val chapters by lazy { target.toc(guard) }
            if ("toc" in scopes) {
                val reader = AgentChapterReader(target)
                results["toc"] = chapters.asSequence()
                    .filter { it.title.contains(query, ignoreCase = true) }
                    .take(limit).map { it.summary(reader) }.toList()
            }
            if ("content" in scopes) {
                val reader = AgentChapterReader(target, body.flag("cachedOnly", true))
                val hits = CopyOnWriteArrayList<Map<String, Any>>()
                val complete = withAgentDeadline(3_000L) {
                    for ((position, chapter) in chapters.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        val raw = reader.read(chapter)
                        if (raw.skippedReason != null) continue
                        currentCoroutineContext().ensureActive()
                        val snippet = extractSnippet(raw.text, query) ?: continue
                        hits.add(mapOf(
                            "chapterIndex" to chapter.index, "chapterTitle" to chapter.title,
                            "snippet" to snippet
                        ))
                        if (hits.size == limit) return@withAgentDeadline position == chapters.lastIndex
                    }
                    true
                }
                results["content"] = hits.toList()
                truncated = complete != true
            }
        }
        mapOf("query" to query, "results" to results, "truncated" to truncated)
    }

    fun getBooks(parameters: Map<String, List<String>>): ReturnData = agentResult {
        val filter = parameters.param("filter") ?: "all"
        require(filter in setOf("all", "reading", "unread", "finished", "local")) { "无效的 filter" }
        val groupId = parameters.param("groupId")?.toLong()
        val query = parameters.param("query").orEmpty()
        val times = appDb.readRecordDao.allShow.associate { it.bookName to it.readTime }
        val allGroups = appDb.bookGroupDao.all
        val rootVisible = allGroups.find { it.groupId == BookGroup.IdNetNone }?.show == false
        val groups = allGroups.filter { it.groupId > 0 }
        val groupMask = groups.fold(0L) { mask, group -> mask or group.groupId }
        shelfBooks().sortedByDescending { it.durChapterTime }.asSequence().filter { book ->
            val started = book.durChapterIndex > 0 || book.durChapterPos > 0 ||
                (times[book.name] ?: 0L) > 0
            val finished = started && book.totalChapterNum > 0 && book.durChapterIndex >= book.lastChapterIndex
            val inGroup = when (groupId) {
                null, BookGroup.IdAll -> true
                BookGroup.IdRoot -> rootVisible && book.isType(BookType.text) &&
                    !book.isType(BookType.local) && book.group and groupMask == 0L
                BookGroup.IdLocal -> book.isLocal
                BookGroup.IdAudio -> book.isAudio
                BookGroup.IdError -> book.isUpError
                BookGroup.IdNetNone -> !book.isAudio && !book.isType(BookType.local) &&
                    book.group and groupMask == 0L
                BookGroup.IdLocalNone -> book.isLocal && book.group and groupMask == 0L
                0L -> book.group and groupMask == 0L
                else -> book.group and groupId != 0L
            }
            inGroup && book.matches(query) && when (filter) {
                "reading" -> started && !finished
                "unread" -> !started
                "finished" -> finished
                "local" -> book.isLocal
                else -> true
            }
        }.take(parameters.pageSize(50)).map { book ->
            book.summary() + mapOf(
                "kind" to book.kind, "originName" to book.originName,
                "group" to book.group.toString(),
                "groups" to groups.filter { book.group and it.groupId != 0L }.map { it.groupName },
                "readTime" to (times[book.name] ?: 0L),
                "durChapterTime" to book.durChapterTime, "durChapterPos" to book.durChapterPos
            )
        }.toList()
    }

    fun getToc(parameters: Map<String, List<String>>): ReturnData = agentResult {
        val book = agentBook(requireNotNull(parameters.param("bookUrl")) { "缺少 bookUrl" })
        val query = parameters.param("query").orEmpty()
        val offset = parameters.param("offset")?.toInt()?.coerceAtLeast(0) ?: 0
        val guard = parameters.param("upToCurrentProgress")?.toBooleanStrict() ?: true
        val toc = book.toc(guard)
        val reader = AgentChapterReader(book)
        val chapters = if (query.isEmpty()) toc else toc.filter { it.title.contains(query, ignoreCase = true) }
        mapOf(
            "bookUrl" to book.bookUrl, "bookName" to book.name,
            "total" to chapters.size, "durChapterIndex" to book.durChapterIndex,
            "chapters" to chapters.asSequence().drop(offset).take(parameters.pageSize(100, 500))
                .map { it.summary(reader) }.toList()
        )
    }

    suspend fun getChapters(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val book = agentBook(body.required("bookUrl"))
        val start = body.intParam("startIndex", book.durChapterIndex)
        val count = body.intParam("count", 1).coerceIn(1, 10)
        val requested = body.getAsJsonArray("indices")?.map { it.asString.toInt() }
            ?: List(count) { start + it }
        val selection = clampChapterIndices(
            requested, book.durChapterIndex, body.flag("upToCurrentProgress", true)
        )
        val reader = AgentChapterReader(book, body.flag("cachedOnly", true))
        val clean = body.flag("cleanText", true)
        val rules by lazy {
            if (book.getUseReplaceRule()) {
                appDb.replaceRuleDao.findEnabledByContentScope(book.name, book.origin)
            } else emptyList()
        }
        val maxChars = body.intParam("maxChars", 20_000).coerceIn(1, 60_000)
        val missing = mutableListOf<Int>()
        val (chapters, truncated) = truncateChapters(selection.indices, maxChars) { index ->
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, index)
            val result = if (chapter != null) reader.read(chapter)
            else ChapterText(index, "", "", cached = false, skippedReason = "chapter_not_found")
            if (result.skippedReason != null) missing.add(index)
            if (clean && result.skippedReason == null) {
                result.copy(text = cleanAgentText(result.text, rules))
            } else result
        }
        mapOf(
            "bookUrl" to book.bookUrl, "bookName" to book.name, "chapters" to chapters,
            "missingIndices" to missing, "spoilerGuardApplied" to selection.spoilerGuardApplied,
            "truncated" to truncated
        )
    }

    suspend fun manageBook(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val book = agentBook(body.required("bookUrl"))
        val action = body.required("action")
        when (action) {
            "set_group" -> {
                val group = body.required("groupId").toLong()
                require(group == 0L || group > 0 && appDb.bookGroupDao.getByID(group) != null) {
                    "无效的 groupId"
                }
                book.group = group
            }
            "update_progress" -> {
                require(body.has("durChapterIndex") || body.has("durChapterPos")) { "缺少阅读进度" }
                val index = body.intParam("durChapterIndex", book.durChapterIndex)
                val chapter = requireNotNull(appDb.bookChapterDao.getChapter(book.bookUrl, index)) {
                    "未找到章节"
                }
                val pos = body.intParam("durChapterPos", 0)
                require(pos >= 0) { "无效的 durChapterPos" }
                book.durChapterIndex = index
                book.durChapterPos = pos
                book.durChapterTitle = chapter.title
                book.durChapterTime = System.currentTimeMillis()
            }
            "refresh_toc" -> {
                val refreshed = BookController.refreshToc(mapOf("url" to listOf(book.bookUrl)))
                if (!refreshed.isSuccess) error(refreshed.errorMsg)
                val updated = agentBook(book.bookUrl)
                syncReader(updated, action, body)
                postEvent(EventBus.UP_BOOKSHELF, book.bookUrl)
                return@agentResult updated.summary()
            }
            "set_overrides" -> {
                if (body.has("useReplaceRule")) {
                    val use = body.field("useReplaceRule")?.toBooleanStrict()
                    if (use == null) book.config.useReplaceRule = null else book.setUseReplaceRule(use)
                }
                if (body.has("readAloudRubyMode")) {
                    book.setReadAloudUseRuby(when (body.field("readAloudRubyMode")?.lowercase()) {
                        null, "inherit", "default", "global", "0" -> null
                        "ruby", "true", "1", "on" -> true
                        "original", "false", "2", "off" -> false
                        else -> error("无效的 readAloudRubyMode")
                    })
                }
                if (body.has("ttsEngine")) book.setTtsEngine(body.field("ttsEngine"))
                if (body.has("translatedTtsEngine")) book.setTranslatedTtsEngine(body.field("translatedTtsEngine"))
                if (body.has("translateMode")) {
                    book.setTranslateMode(when (body.field("translateMode")?.lowercase()) {
                        "off", "original", "0", null -> io.readr.app.translate.model.TranslationModes.MODE_OFF
                        "replace", "translated", "1" -> io.readr.app.translate.model.TranslationModes.MODE_REPLACE
                        "bilingual", "2" -> io.readr.app.translate.model.TranslationModes.MODE_BILINGUAL
                        else -> error("无效的 translateMode")
                    })
                }
                if (body.has("translateTtsMode")) {
                    book.setTranslateTtsMode(when (body.field("translateTtsMode")?.lowercase()) {
                        "translated", "chinese", "0", null -> io.readr.app.translate.model.TranslationModes.TTS_TRANSLATED_ONLY
                        "original", "1" -> io.readr.app.translate.model.TranslationModes.TTS_ORIGINAL_ONLY
                        "bilingual", "2" -> io.readr.app.translate.model.TranslationModes.TTS_BILINGUAL
                        else -> error("无效的 translateTtsMode")
                    })
                }
            }
            else -> error("无效的 action")
        }
        appDb.bookDao.update(book)
        syncReader(book, action, body)
        postEvent(EventBus.UP_BOOKSHELF, book.bookUrl)
        book.summary() + mapOf(
            "group" to book.group.toString(), "durChapterPos" to book.durChapterPos,
            "useReplaceRule" to book.readConfig?.useReplaceRule,
            "readAloudRubyMode" to when (book.getReadAloudUseRubyOverride()) {
                true -> "ruby"
                false -> "original"
                null -> "inherit"
            },
            "ttsEngine" to book.getTtsEngine(),
            "translatedTtsEngine" to book.getTranslatedTtsEngine(),
            "translateMode" to when (book.getTranslateMode()) {
                io.readr.app.translate.model.TranslationModes.MODE_REPLACE -> "replace"
                io.readr.app.translate.model.TranslationModes.MODE_BILINGUAL -> "bilingual"
                else -> "off"
            },
            "translateTtsMode" to when (book.getTranslateTtsMode()) {
                io.readr.app.translate.model.TranslationModes.TTS_ORIGINAL_ONLY -> "original"
                io.readr.app.translate.model.TranslationModes.TTS_BILINGUAL -> "bilingual"
                else -> "translated"
            },
        )
    }

    private suspend fun syncReader(book: Book, action: String, body: JsonObject) {
        // Dispatchers.Main posts through the main looper and waits for the update before returning.
        withContext(Dispatchers.Main) {
            val active = ReadBook.book?.takeIf { it.bookUrl == book.bookUrl } ?: return@withContext
            when (action) {
                "set_group" -> active.group = book.group
                "set_overrides" -> {
                    var reload = false
                    var refreshTts = false
                    if (body.has("ttsEngine")) {
                        active.setTtsEngine(book.getTtsEngine())
                        refreshTts = true
                    }
                    if (body.has("translatedTtsEngine")) {
                        active.setTranslatedTtsEngine(book.getTranslatedTtsEngine())
                        refreshTts = true
                    }
                    if (body.has("translateTtsMode")) {
                        active.setTranslateTtsMode(book.getTranslateTtsMode())
                        reload = true
                        refreshTts = true
                    }
                    if (body.has("readAloudRubyMode")) {
                        active.setReadAloudUseRuby(book.getReadAloudUseRubyOverride())
                        reload = true
                        refreshTts = true
                    }
                    if (body.has("translateMode")) {
                        active.setTranslateMode(book.getTranslateMode())
                        reload = true
                        refreshTts = true
                    }
                    if (body.has("useReplaceRule")) {
                        active.config.useReplaceRule = book.readConfig?.useReplaceRule
                        reload = true
                        refreshTts = true
                    }
                    if (reload) {
                        if (ReadBook.callBack != null || BaseReadAloudService.isRun) {
                            ReadBook.loadContent(resetPageOffset = false, preserveReadAloud = true) {
                                if (refreshTts && BaseReadAloudService.isRun) {
                                    ReadAloud.upReadAloudClass(true)
                                }
                            }
                        } else {
                            ReadBook.clearTextChapter()
                        }
                    } else if (refreshTts && BaseReadAloudService.isRun) {
                        ReadAloud.upReadAloudClass(true)
                    }
                }
                "update_progress" -> {
                    ReadBook.webBookProgress = null
                    active.durChapterTitle = book.durChapterTitle
                    ReadBook.durChapterIndex = book.durChapterIndex
                    ReadBook.durChapterPos = book.durChapterPos
                    ReadBook.saveRead()
                    ReadBook.clearTextChapter()
                    ReadBook.callBack?.upContent()
                    if (ReadBook.callBack != null) ReadBook.loadContent(resetPageOffset = true)
                }
                "refresh_toc" -> {
                    ReadBook.onChapterListUpdated(book, resetChapterIndex = true)
                    return@withContext
                }
            }
            ReadBook.callBack?.upMenuView()
        }
    }

    fun deleteBook(postData: String?): ReturnData = agentResult {
        agentBook(agentBody(postData).required("bookUrl")).delete()
        true
    }

    private fun bookmarks(
        book: Book?, query: String, guard: Boolean, limit: Int,
        shelf: () -> List<Book> = ::shelfBooks
    ): List<JsonObject> {
        val progress = when {
            !guard -> null
            book != null -> mapOf((book.name to book.author) to book.durChapterIndex)
            else -> shelf().associate { (it.name to it.author) to it.durChapterIndex }
        }
        val marks = if (book == null) appDb.bookmarkDao.all
        else appDb.bookmarkDao.getByBook(book.name, book.author)
        return marks.asSequence().filter {
            bookmarkVisible(progress, it.bookName, it.bookAuthor, it.chapterIndex) &&
                matchesQuery(query, it.bookText, it.content, it.chapterName, it.bookName)
        }.take(limit).map { agentEntity(it, "time") }.toList()
    }

    fun getBookmarks(parameters: Map<String, List<String>>): ReturnData = agentResult {
        val book = parameters.param("bookUrl")?.let(::agentBook)
        bookmarks(
            book, parameters.param("query").orEmpty(),
            parameters.param("upToCurrentProgress")?.toBooleanStrict() ?: true,
            parameters.pageSize(50)
        )
    }

    fun saveBookmark(postData: String?): ReturnData = agentResult {
        val body = agentBody(postData)
        val book = agentBook(body.required("bookUrl"))
        val index = body.intParam("chapterIndex", book.durChapterIndex)
        val current = index == book.durChapterIndex
        val pos = body.intParam("chapterPos", if (current) book.durChapterPos else 0)
        require(index >= 0 && pos >= 0) { "无效的书签位置" }
        val title = appDb.bookChapterDao.getChapter(book.bookUrl, index)?.title
            ?: if (current) book.durChapterTitle.orEmpty() else error("未找到章节")
        val bookmark = book.createBookMark().apply {
            chapterIndex = index
            chapterPos = pos
            chapterName = title
            bookText = body.field("bookText").orEmpty()
            content = requireNotNull(body.field("content")) { "缺少 content" }
        }
        appDb.bookmarkDao.insert(bookmark)
        agentEntity(bookmark, "time")
    }

    fun deleteBookmark(postData: String?): ReturnData = agentResult {
        val time = agentBody(postData).required("time").toLong()
        val bookmark = requireNotNull(appDb.bookmarkDao.all.find { it.time == time }) { "未找到书签" }
        appDb.bookmarkDao.delete(bookmark)
        mapOf("time" to time.toString(), "deleted" to true)
    }
}
