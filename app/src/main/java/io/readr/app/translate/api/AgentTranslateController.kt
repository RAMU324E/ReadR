package io.readr.app.translate.api

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.legado.app.api.ReturnData
import io.legado.app.api.agent.AgentAuth
import io.legado.app.api.agent.agentInt
import io.legado.app.api.agent.parseAgentObject
import io.legado.app.data.appDb
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.mcp.McpHttpClient
import io.readr.app.mcp.McpServerConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID
import io.readr.app.translate.TranslateExportOptions
import io.readr.app.translate.TranslationHub.glossaryStore
import io.readr.app.translate.TranslationHub.translationStore
import io.readr.app.translate.engine.TranslationBatchManager
import io.readr.app.translate.engine.entries
import io.readr.app.translate.engine.loadSource
import io.readr.app.translate.engine.refreshTranslation
import io.readr.app.translate.engine.requireBook
import io.readr.app.translate.model.TranslationModes.MODE_BILINGUAL
import io.readr.app.translate.model.TranslationModes.MODE_REPLACE
import io.readr.app.translate.model.TranslationComposer
import kotlinx.coroutines.CancellationException

object AgentTranslateController {
    private val engine = TranslationBatchManager

    internal fun collectTranslateSecrets(): List<String> = buildList {
        runCatching { TranslateLlmConfig.load().apiKey }.getOrNull()?.takeIf { it.isNotBlank() }?.let(::add)
        runCatching { McpServerConfig.load() }.getOrDefault(emptyList()).forEach { srv ->
            srv.headers.values.filter { it.isNotBlank() }.forEach(::add)
            srv.url.toHttpUrlOrNull()?.let { u ->
                if (u.username.isNotBlank()) add(u.username)
                if (u.password.isNotBlank()) add(u.password)
                for (i in 0 until u.querySize) {
                    u.queryParameterValue(i)?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
    }

    private fun redactAll(message: String): String =
        AgentAuth.redactSecrets(message, *collectTranslateSecrets().toTypedArray())

    private inline fun respond(block: () -> Any): ReturnData = try {
        ReturnData().setData(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ReturnData().setErrorMsg(redactAll(e.message ?: "Translation request failed"))
    }

    private fun body(data: String?) = requireNotNull(parseAgentObject(data)) { "Expected JSON object" }
    private fun JsonObject.text(key: String) = requireNotNull(get(key)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isString
    }?.asString?.takeIf { it.isNotBlank() }) { "Missing $key" }

    private fun JsonObject.index(key: String) =
        requireNotNull(get(key)?.agentInt()?.takeIf { it >= 0 }) { "Invalid $key" }

    private fun JsonObject.flag(key: String): Boolean {
        val value = get(key) ?: return false
        require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { "Invalid $key" }
        return value.asBoolean
    }

    private fun sharedId(id: String): String {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) { "Invalid sharedId" }
        return id
    }

    fun status(params: Map<String, List<String>>) = respond {
        val config = TranslateLlmConfig.load()
        val book = params["bookUrl"]?.firstOrNull()?.let(::requireBook)
        val progress = if (book == null) engine.progressFlow.value else
            mapOf(book.bookUrl to engine.progressFlow.value[book.bookUrl])
        mapOf(
            "progress" to progress.mapValues { (_, state) ->
                state?.copy(error = state.error?.let(::redactAll))
            },
            "config" to mapOf("enabled" to config.enabled, "useSharedEndpoint" to config.useSharedEndpoint,
                "mainModel" to config.resolveMain()?.model, "subModel" to config.resolveSub()?.model,
                "targetLang" to config.targetLang, "splitLongBilingual" to config.splitLongBilingual,
                "customPrompt" to config.customPrompt,
                "activePresetName" to TranslateLlmConfig.resolveActivePresetName(
                    config.customPrompt, config.activePresetName, config.customStylePresets
                ),
                "builtInStylePresets" to TranslateLlmConfig.BUILT_IN_STYLE_PRESETS,
                "customStylePresets" to config.customStylePresets,
                "enableNativeWebSearch" to config.enableNativeWebSearch,
                "autoContinueBuffer" to config.autoContinueBuffer, "autoContinueThreshold" to config.autoContinueThreshold,
                "autoContinueCount" to config.autoContinueCount),
            "mcpServers" to McpServerConfig.load().map(::mcpSummary),
            "translatedChapterIndices" to book?.let {
                translationStore.listTranslatedChapterIndices(it.getFolderName()).sorted()
            }
        )
    }

    private fun mcpSummary(server: McpServerConfig): Map<String, Any> {
        val safeUrl = server.url.toHttpUrlOrNull()?.let { u ->
            val clean = u.newBuilder().username("").password("").query(null).build().toString()
            if (u.query == null) clean else "$clean?***"
        } ?: server.url
        return mapOf(
            "id" to server.id,
            "name" to server.name,
            "url" to safeUrl,
            "enabled" to server.enabled,
            "enabledTools" to server.enabledTools.sorted(),
            "headerKeys" to server.headers.keys.sorted()
        )
    }

    suspend fun saveMcp(data: String?) = respond {
        val args = body(data)
        val existing = McpServerConfig.load().toMutableList()
        if (args.has("deleteId") || args.has("deleteName")) {
            val delId = args["deleteId"]?.asString?.trim()
            val delName = args["deleteName"]?.asString?.trim()
            val before = existing.size
            existing.removeAll { (delId != null && it.id == delId) || (delName != null && it.name.equals(delName, true)) }
            McpServerConfig.save(existing)
            return@respond mapOf("deleted" to (before - existing.size), "mcpServers" to existing.map(::mcpSummary))
        }
        val srvObj = args.getAsJsonObject("server") ?: args
        val name = srvObj.text("name").trim()
        val url = srvObj.text("url").trim()
        val parsed = requireNotNull(url.toHttpUrlOrNull()?.takeIf { it.scheme in listOf("http", "https") }) {
            "Invalid HTTP(S) MCP URL"
        }
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "Do not embed credentials in MCP URL; use headers instead"
        }
        val idArg = srvObj["id"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim()?.takeIf { it.isNotEmpty() }
        val idx = if (idArg != null) {
            existing.indexOfFirst { it.id == idArg }
        } else {
            existing.indexOfFirst { it.name.equals(name, true) }
        }
        require(existing.withIndex().none { (i, s) -> i != idx && s.name.equals(name, true) }) {
            "MCP server name already exists: $name"
        }
        val prev = existing.getOrNull(idx)
        val sameOrigin = prev?.url?.toHttpUrlOrNull()?.let {
            it.scheme == parsed.scheme && it.host == parsed.host && it.port == parsed.port
        } == true
        val headers = if (srvObj.has("headers") && srvObj["headers"].isJsonObject) {
            srvObj.getAsJsonObject("headers").entrySet().associate { (k, v) ->
                val key = k.trim()
                require(key.isNotEmpty() && v.isJsonPrimitive && v.asJsonPrimitive.isString) { "Invalid header $k" }
                val rawVal = v.asString.trim()
                val finalVal = if (rawVal == "***") {
                    require(sameOrigin && prev != null) { "Supply full header value when changing MCP origin" }
                    requireNotNull(prev.headers.entries.firstOrNull { it.key.equals(key, true) }?.value) {
                        "No existing header $key to preserve"
                    }
                } else rawVal
                key to finalVal
            }
        } else {
            if (sameOrigin && prev != null) prev.headers else emptyMap()
        }
        val enabled = if (srvObj.has("enabled")) srvObj.flag("enabled") else (prev?.enabled ?: true)
        val enabledTools = if (srvObj.has("enabledTools") && srvObj["enabledTools"].isJsonArray) {
            srvObj.getAsJsonArray("enabledTools").map { it.asString.trim() }.filter { it.isNotEmpty() }.toSet()
        } else prev?.enabledTools.orEmpty()
        val updated = McpServerConfig(
            id = prev?.id ?: srvObj["id"]?.takeIf { it.isJsonPrimitive }?.asString?.ifBlank { null } ?: UUID.randomUUID().toString(),
            name = name,
            url = url,
            headers = headers,
            enabled = enabled,
            enabledTools = enabledTools
        )
        val verifiedTools = if (args.flag("verify")) {
            McpHttpClient(updated.copy(enabled = true), timeoutMs = 30_000L).use { client ->
                client.listTools().map { it.remoteName }
            }
        } else null
        if (idx >= 0) existing[idx] = updated else existing += updated
        McpServerConfig.save(existing)
        buildMap {
            put("server", mcpSummary(updated))
            if (verifiedTools != null) put("verifiedTools", verifiedTools)
            put("mcpServers", existing.map(::mcpSummary))
        }
    }

    fun start(data: String?) = respond {
        require(TranslateLlmConfig.isEnabled()) { "请先开启 AI 翻译开关" }
        val args = body(data)
        val url = requireBook(args.text("bookUrl")).bookUrl
        val modeCount = listOf("chapterCount", "approxPages", "termSrc").count { args.has(it) }
        require(modeCount == 1) { "Supply chapterCount, approxPages or termSrc" }
        if (args.has("termSrc")) {
            require(
                !args.has("startChapterIndex") && !args.has("charsPerPage") &&
                    !args.has("forceRetranslate") && !args.has("overwriteManual")
            ) { "termSrc cannot be combined with batch range or overwrite flags" }
            engine.retranslateAffectedSegments(url, args.text("termSrc"))
            return@respond engine.progressFlow.value.getValue(url)
        }
        val first = args.index("startChapterIndex")
        val force = args.flag("forceRetranslate")
        val overwrite = args.flag("overwriteManual")
        if (args.has("approxPages")) {
            val chars = if (args.has("charsPerPage")) args.index("charsPerPage") else 500
            engine.startPages(url, first, args.index("approxPages"), chars, force, overwrite)
        } else {
            engine.startChapterBatch(url, first, args.index("chapterCount"), force, overwrite)
        }
        engine.progressFlow.value.getValue(url)
    }

    fun cancel(data: String?) = respond {
        val url = body(data).text("bookUrl")
        engine.cancel(url)
        mapOf("bookUrl" to url, "running" to (engine.progressFlow.value[url]?.running == true))
    }

    fun glossary(params: Map<String, List<String>>) = respond {
        val id = params["sharedId"]?.firstOrNull()
        val url = params["bookUrl"]?.firstOrNull()
        require((id == null) xor (url == null)) { "Supply bookUrl or sharedId" }
        if (id != null) requireNotNull(glossaryStore.readSharedGlossary(sharedId(id))) { "Shared glossary not found" }
        else {
            val folder = requireBook(requireNotNull(url)).getFolderName()
            mapOf("glossary" to glossaryStore.readBookGlossary(folder),
                "effectiveEntries" to glossaryStore.resolveEffectiveEntries(folder))
        }
    }

    fun saveGlossary(data: String?) = respond {
        val args = body(data)
        val id = args["sharedId"]?.let { sharedId(args.text("sharedId")) }
        require((id != null) xor args.has("bookUrl")) { "Supply bookUrl or sharedId" }
        val book = if (id == null) requireBook(args.text("bookUrl")) else null
        val folder = book?.getFolderName().orEmpty()
        val action = listOf("entry", "deleteSrc", "shareLiveWithBookUrl", "copyFromBookUrl", "importRaw", "styleDirective")
            .singleOrNull { args.has(it) } ?: error("Supply one glossary operation")
        with(glossaryStore) {
            when (action) {
                "shareLiveWithBookUrl" -> {
                    requireNotNull(book)
                    val target = requireBook(args.text(action))
                    mapOf("sharedId" to shareLiveBetweenBooks(folder, target.getFolderName(), book.name))
                }
                "copyFromBookUrl" -> {
                    requireNotNull(book)
                    mapOf("copied" to copyFromBook(requireBook(args.text(action)).getFolderName(), folder))
                }
                "deleteSrc" -> mapOf("deleted" to deleteEntry(folder, args.text(action), id))
                "styleDirective" -> {
                    requireNotNull(book)
                    setStyleDirective(folder, args[action].asString)
                    true
                }
                else -> {
                    val additions = if (action == "entry") {
                        JsonArray().apply { add(args.getAsJsonObject(action)) }.entries()
                    } else {
                        importStandalone(args.text(action).trim())
                    }
                    require(additions.isNotEmpty() && additions.all { it.src.isNotBlank() && it.dst.isNotBlank() }) {
                        "Expected nonblank src and dst"
                    }
                    synchronized(glossaryStore) {
                        additions.forEach { upsertManual(folder, it, id) }
                    }
                    mapOf("saved" to additions.size)
                }
            }
        }
    }

    suspend fun chapter(data: String?) = respond {
        val args = body(data)
        val book = requireBook(args.text("bookUrl"))
        val folder = book.getFolderName()
        val action = args["action"]?.asString ?: when {
            args.has("exportDirPath") -> "export"
            args.has("archivePath") -> "importArchive"
            else -> "read"
        }
        val bilingual = args.flag("bilingual")
        if (action == "export") {
            val fmt = (args["format"]?.asString ?: "epub").lowercase()
            if (fmt == "archive" || fmt == "zip") {
                val dir = java.io.File(args.text("exportDirPath")).apply { mkdirs() }
                val safe = book.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "book" }
                val file = java.io.File(dir, "$safe.readr-trans.zip")
                file.outputStream().use { out ->
                    translationStore.exportArchive(folder, book.name, book.author, glossaryStore, out)
                }
                return@respond mapOf("path" to file.absolutePath)
            }
            val options = TranslateExportOptions(fmt, bilingual, args.flag("onlyTranslatedChapters"))
            return@respond mapOf("path" to engine.exportTranslatedBook(book.bookUrl, args.text("exportDirPath"), options))
        }
        if (action == "importArchive") {
            val file = java.io.File(args.text("archivePath"))
            require(file.isFile) { "Archive file not found" }
            val summary = file.inputStream().use {
                translationStore.importArchive(folder, glossaryStore, it, args.flag("overwriteManual"))
            }
            refreshTranslation(book, book.durChapterIndex)
            return@respond mapOf("chaptersImported" to summary.chaptersImported)
        }
        val index = args.index("chapterIndex")
        val chapter = requireNotNull(appDb.bookChapterDao.getChapter(book.bookUrl, index)) { "Chapter not found" }
        val result = when (action) {
            "read" -> translationStore.getChapter(folder, index)
            "rollback" -> translationStore.rollbackChapter(folder, index)
            "editParagraph" -> translationStore.editParagraphManually(
                folder, index, args.index("paragraphIndex"), args.text("newDst")
            )
            else -> error("Unknown chapter action")
        } ?: error("Translation or paragraph not found")
        if (action != "read") {
            refreshTranslation(book, index)
            return@respond result
        }
        val composed = TranslationComposer.compose(chapter.title, loadSource(book, chapter), result,
            if (bilingual) MODE_BILINGUAL else MODE_REPLACE)
        mapOf("title" to composed.displayTitle, "text" to composed.content.toString(), "translation" to result,
            "historyCount" to translationStore.getHistoryCount(folder, index))
    }
}
