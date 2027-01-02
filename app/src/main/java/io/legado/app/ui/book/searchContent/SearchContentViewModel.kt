package io.legado.app.ui.book.searchContent


import android.app.Application
import io.legado.app.base.BaseViewModel
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.getFolderNameNoCache
import io.legado.app.help.config.ReadBookConfig
import kotlinx.coroutines.ensureActive
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.translate.TranslationHub
import io.readr.app.translate.model.TranslationComposer
import io.readr.app.translate.model.TranslationModes
import kotlin.coroutines.coroutineContext

class SearchContentViewModel(application: Application) : BaseViewModel(application) {
    var bookUrl: String = ""
    var book: Book? = null
    private var contentProcessor: ContentProcessor? = null
    var lastQuery: String = ""
    var searchResultCounts = 0
    val cacheChapterNames = hashSetOf<String>()
    val searchResultList: MutableList<SearchResult> = mutableListOf()
    var replaceEnabled = false

    fun initBook(bookUrl: String, success: () -> Unit) {
        this.bookUrl = bookUrl
        execute {
            book = appDb.bookDao.getBook(bookUrl)
            book?.let {
                contentProcessor = ContentProcessor.get(it.name, it.origin)
            }
        }.onSuccess {
            success.invoke()
        }
    }

    suspend fun searchChapter(
        query: String,
        chapter: BookChapter
    ): List<SearchResult> {
        val searchResultsWithinChapter: MutableList<SearchResult> = mutableListOf()
        val book = book ?: return searchResultsWithinChapter
        val chapterContent = BookHelp.getContent(book, chapter) ?: return searchResultsWithinChapter
        coroutineContext.ensureActive()
        val processor = contentProcessor!!
        val title = chapter.getDisplayTitle(processor.getTitleReplaceRules(), replaceEnabled && book.getUseReplaceRule())
        val sourceContent = processor.getContent(
            book, chapter, chapterContent, includeTitle = false, useReplace = replaceEnabled
        )
        val effectiveTranslateMode = book.getEffectiveTranslateMode()
        val translation = if (effectiveTranslateMode != TranslationModes.MODE_OFF) {
            TranslationHub.translationStore.getChapter(book.getFolderNameNoCache(), chapter.index)
        } else null
        val composed = TranslationComposer.compose(
            title, sourceContent, translation, effectiveTranslateMode,
            splitLongBilingual = TranslateLlmConfig.isSplitLongBilingual()
        )
        val includeTitle = ReadBookConfig.titleMode != 2 || chapter.isVolume || composed.content.textList.isEmpty()
        val mContent = if (!includeTitle || composed.displayTitle.isBlank()) composed.content.toString()
        else "${composed.displayTitle}\n${composed.content}"
        val positions = searchPosition(mContent, query)
        positions.forEachIndexed { index, position ->
            coroutineContext.ensureActive()
            val construct = getResultAndQueryIndex(mContent, position, query)
            val result = SearchResult(
                resultCountWithinChapter = index,
                resultText = construct.second,
                chapterTitle = composed.displayTitle,
                query = query,
                chapterIndex = chapter.index,
                queryIndexInResult = construct.first,
                queryIndexInChapter = position
            )
            searchResultsWithinChapter.add(result)
        }
        searchResultCounts += searchResultsWithinChapter.size
        return searchResultsWithinChapter
    }

    private suspend fun searchPosition(content: String, pattern: String): List<Int> {
        val position: MutableList<Int> = mutableListOf()
        var index = content.indexOf(pattern)
        while (index >= 0) {
            coroutineContext.ensureActive()
            position.add(index)
            index = content.indexOf(pattern, index + pattern.length)
        }
        return position
    }

    private fun getResultAndQueryIndex(
        content: String,
        queryIndexInContent: Int,
        query: String
    ): Pair<Int, String> {
        // 左右移动20个字符，构建关键词周边文字，在搜索结果里显示
        // 判断段落，只在关键词所在段落内分割
        // 利用标点符号分割完整的句
        // length和设置结合，自由调整周边文字长度
        val length = 20
        var po1 = queryIndexInContent - length
        var po2 = queryIndexInContent + query.length + length
        if (po1 < 0) {
            po1 = 0
        }
        if (po2 > content.length) {
            po2 = content.length
        }
        val queryIndexInResult = queryIndexInContent - po1
        val newText = content.substring(po1, po2)
        return queryIndexInResult to newText
    }

}
