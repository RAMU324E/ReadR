package io.readr.app.translate.engine

import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookContent
import io.readr.app.llm.ChatMessage
import io.readr.app.llm.OpenAiChatClient
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.translate.BatchProgress
import io.readr.app.translate.TranslateExportOptions
import io.readr.app.translate.TranslationHub.glossaryStore
import io.readr.app.translate.TranslationHub.translationStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal fun requireBook(url: String) = requireNotNull(appDb.bookDao.getBook(url)) { "Book not found" }

object TranslationBatchManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()
    private val progress = MutableStateFlow<Map<String, BatchProgress>>(emptyMap())
    val progressFlow = progress.asStateFlow()

    private class Batch(val book: Book, private val job: Job) {
        val folder = book.getFolderName()
        val config = TranslateLlmConfig.load()
        private var completed = 0
        private var total = 0

        fun report(index: Int, stage: String) {
            job.ensureActive()
            if (stage == "committed") completed++
            val state = BatchProgress(book.bookUrl, true, index, completed, total, stage)
            progress.update { if (job.isActive) it + (book.bookUrl to state) else it }
        }

        suspend fun isCurrent(chapter: BookChapter, source: BookContent? = null): Boolean {
            job.ensureActive()
            val saved = translationStore.getChapter(folder, chapter.index) ?: return false
            val lines = (source ?: loadSource(book, chapter)).textList
            return saved.sourceContentHash == io.readr.app.translate.model.SegmentCodec.chapterHash(lines) ||
                saved.sourceContentHash == lines.joinToString("\n").hashCode().toString()
        }

        suspend fun translatePending(pending: List<BookChapter>, overwrite: Boolean) {
            if (pending.isEmpty()) return
            total = pending.size
            report(pending.first().index, "starting")
            withMcpTools { tools ->
                val director = MainTranslationDirector(config, translationStore, glossaryStore, tools)
                for (group in pending.chunked(5)) director.run(book, group, overwrite, ::report)
            }
        }

        suspend fun repair(chapters: List<BookChapter>, paragraph: Int? = null, term: String = "") {
            total = chapters.size
            if (total == 0) return
            report(chapters.first().index, "starting")
            withMcpTools { tools ->
                val translator = TranslatorSubagent(config, translationStore, glossaryStore, tools)
                for (chapter in chapters) {
                    currentCoroutineContext().ensureActive()
                    val index = chapter.index
                    report(index, "checking")
                    val original = loadSource(book, chapter)
                    val existing = requireNotNull(translationStore.getChapter(folder, index)) { "Chapter not translated" }
                    val indices = if (paragraph != null) listOf(paragraph) else {
                        val editable = existing.paragraphs.filterNot { it.manualEdited }.map { it.index }.toSet()
                        glossaryStore.findAffectedSegments(folder, term, mapOf(index to original.textList), translationStore)
                            .map { it.second }.filter { it in editable }
                    }
                    if (indices.isNotEmpty()) {
                        report(index, "translating")
                        val result = translator.retranslateSpecificParagraphs(
                            book, chapter, original, existing, indices, "Apply the latest glossary and style."
                        )
                        currentCoroutineContext().ensureActive()
                        val replacements = result.paragraphs.associateBy { it.index }
                        synchronized(translationStore) {
                            val latest = requireNotNull(translationStore.getChapter(folder, index)) { "Chapter not translated" }
                            val patched = latest.paragraphs.associateBy { it.index }.toMutableMap()
                            for (i in indices) replacements[i]?.let { patched[i] = it }
                            val updated = latest.copy(paragraphs = patched.values.sortedBy { it.index }, updatedAt = result.updatedAt)
                            translationStore.saveChapter(folder, updated, preserveManualEdits = paragraph == null)
                        }
                        refreshTranslation(book, index)
                    }
                    report(index, "committed")
                }
            }
        }
    }

    private fun start(url: String, work: suspend Batch.() -> Unit) {
        synchronized(jobs) {
            fun publish(state: BatchProgress) = progress.update { it + (url to state) }
            if (!TranslateLlmConfig.isEnabled()) {
                publish(BatchProgress(url, false, stage = "failed", error = "请先开启 AI 翻译开关"))
                return
            }
            if (url in jobs) return
            publish(BatchProgress(url, true, stage = "preparing"))
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val book = requireBook(url)
                    Batch(book, coroutineContext.job).work()
                    ensureActive()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    publish(progress.value.getValue(url).copy(running = false, stage = "failed", error = e.message))
                }
            }
            jobs[url] = job
            job.invokeOnCompletion { cause ->
                synchronized(jobs) {
                    if (jobs[url] !== job) return@invokeOnCompletion
                    jobs.remove(url)
                    val state = progress.value.getValue(url)
                    if (state.running) publish(state.copy(running = false, stage = if (cause == null) "done" else "cancelled"))
                }
            }
            job.start()
        }
    }

    fun startChapterBatch(
        bookUrl: String,
        startChapterIndex: Int,
        chapterCount: Int,
        forceRetranslate: Boolean = false,
        overwriteManual: Boolean = false,
    ) {
        require(startChapterIndex >= 0 && chapterCount > 0)
        start(bookUrl) {
            val end = (startChapterIndex.toLong() + chapterCount - 1).coerceAtMost(Int.MAX_VALUE.toLong())
            val chapters = appDb.bookChapterDao.getChapterList(bookUrl, startChapterIndex, end.toInt())
            require(chapters.isNotEmpty()) { "No chapters in range" }
            translatePending(if (forceRetranslate) chapters else chapters.filterNot { isCurrent(it) }, overwriteManual)
        }
    }

    fun startPages(
        bookUrl: String,
        startChapterIndex: Int,
        approxPages: Int,
        charsPerPage: Int = 500,
        forceRetranslate: Boolean = false,
        overwriteManual: Boolean = false,
    ) {
        require(startChapterIndex >= 0 && approxPages > 0 && charsPerPage > 0)
        start(bookUrl) {
            val pending = mutableListOf<BookChapter>()
            var next = startChapterIndex
            var remaining = approxPages.toLong() * charsPerPage
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                val chapter = appDb.bookChapterDao.getChapter(bookUrl, next) ?: break
                val source = loadSource(book, chapter)
                if (forceRetranslate || !isCurrent(chapter, source)) pending += chapter
                remaining -= source.textList.sumOf { it.length }
                next++
            }
            require(next > startChapterIndex) { "No chapters in range" }
            translatePending(pending, overwriteManual)
        }
    }

    fun retranslateParagraph(bookUrl: String, chapterIndex: Int, paragraphIndex: Int) = start(bookUrl) {
        repair(listOf(requireNotNull(appDb.bookChapterDao.getChapter(bookUrl, chapterIndex))), paragraphIndex)
    }

    fun retranslateAffectedSegments(bookUrl: String, termSrc: String) = start(bookUrl) {
        require(termSrc.isNotBlank())
        val translated = translationStore.listTranslatedChapterIndices(folder)
        repair(appDb.bookChapterDao.getChapterList(bookUrl).filter { it.index in translated }, term = termSrc)
    }

    fun maybeTriggerRollingBuffer(bookUrl: String, currentChapterIndex: Int) {
        val currentConfig = TranslateLlmConfig.load()
        if (!currentConfig.enabled || !currentConfig.autoContinueBuffer) return
        start(bookUrl) {
            if (book.getEffectiveTranslateMode() == io.readr.app.translate.model.TranslationModes.MODE_OFF) return@start
            val pending = mutableListOf<BookChapter>()
            var next = currentChapterIndex + 1
            while (pending.size < config.autoContinueCount) {
                val chapter = appDb.bookChapterDao.getChapter(bookUrl, next) ?: break
                if (!isCurrent(chapter)) pending += chapter
                if (pending.isEmpty() && next - currentChapterIndex > config.autoContinueThreshold) return@start
                next++
            }
            translatePending(pending, overwrite = false)
        }
    }

    fun cancel(bookUrl: String) {
        synchronized(jobs) {
            val job = jobs.remove(bookUrl) ?: return
            job.cancel()
            progress.update { states ->
                states + (bookUrl to states.getValue(bookUrl).copy(running = false, stage = "cancelled"))
            }
        }
    }

    fun cancelAll() {
        synchronized(jobs) {
            if (jobs.isEmpty()) return
            val active = jobs.toMap()
            jobs.clear()
            active.values.forEach { it.cancel() }
            progress.update { states ->
                states.mapValues { (url, state) ->
                    if (url in active && state.running) state.copy(running = false, stage = "cancelled") else state
                }
            }
        }
    }

    suspend fun translateSelectionOnce(bookUrl: String?, selectedText: String) = withContext(Dispatchers.IO) {
        val config = TranslateLlmConfig.load()
        require(config.enabled) { "请先开启 AI 翻译开关" }
        val folder = bookUrl?.let { requireBook(it).getFolderName() }
        val terms = folder?.let { glossaryStore.matchForText(it, selectedText) }
        val style = folder?.let { effectiveStyle(config, glossaryStore, it) } ?: config.customPrompt.trim()
        val stylePart = if (style.isNotEmpty()) " Style: $style." else ""
        val system = "Translate into ${config.targetLang}. Return only the translation.$stylePart Glossary: ${json.toJson(terms)}"
        OpenAiChatClient().chat(requireNotNull(config.resolveSub()) { "请先在 AI 翻译与 MCP 设置中配置接口地址和翻译模型" },
            listOf(ChatMessage("system", system), ChatMessage("user", selectedText)), includeNativeWebSearch = false
        ).text
    }

    suspend fun exportTranslatedBook(bookUrl: String, exportDirPath: String, options: TranslateExportOptions) =
        withContext(Dispatchers.IO) {
            TranslationBookExporter(translationStore).export(requireBook(bookUrl), exportDirPath, options)
        }
}
