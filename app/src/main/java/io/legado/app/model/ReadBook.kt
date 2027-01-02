package io.legado.app.model

import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.PageAnim.scrollPageAnim
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookProgress
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.ReadRecord
import io.legado.app.help.AppWebDav
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isImage
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isPdf
import io.legado.app.help.book.getFolderNameNoCache
import io.legado.app.help.book.isSameNameAuthor
import io.legado.app.help.book.update
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.globalExecutor
import io.legado.app.model.localBook.TextFile
import io.legado.app.model.webBook.WebBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.CacheBookService
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.book.read.page.provider.LayoutProgressListener
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.translate.TranslationHub
import io.readr.app.translate.model.TranslationComposer
import io.readr.app.translate.model.TranslationModes
import io.legado.app.utils.postEvent
import io.legado.app.utils.splitNotBlank
import io.legado.app.utils.stackTraceStr
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min


@Suppress("MemberVisibilityCanBePrivate")
object ReadBook : CoroutineScope by MainScope() {
    var book: Book? = null
    var callBack: CallBack? = null
    var inBookshelf = false
    var chapterSize = 0
    var durChapterIndex = 0
    var durChapterPos = 0
    var isLocalBook = true
    var chapterChanged = false
    var prevTextChapter: TextChapter? = null
    var curTextChapter: TextChapter? = null
    var nextTextChapter: TextChapter? = null
    var bookSource: BookSource? = null
    var msg: String? = null
    private val loadingChapters = arrayListOf<Int>()
    private val readRecord = ReadRecord()
    private val chapterLoadingJobs = ConcurrentHashMap<Int, Coroutine<*>>()
    private val manualNavGeneration = AtomicLong(0L)
    private val prevChapterLoadingLock = Mutex()
    private val curChapterLoadingLock = Mutex()
    private val nextChapterLoadingLock = Mutex()
    var readStartTime: Long = System.currentTimeMillis()

    /* 跳转进度前进度记录 */
    var lastBookProgress: BookProgress? = null

    /* web端阅读进度记录 */
    var webBookProgress: BookProgress? = null

    var preDownloadTask: Job? = null
    @Volatile
    private var preDownloadChapterIndex = -1
    private const val SAVE_READ_DEBOUNCE_MS = 1500L
    private val saveLock = Any()
    private var saveSeq = 0L
    private val pendingFullSaveBooks = HashMap<String, Long>()
    private var saveReadJob: Job? = null
    private var pendingSaveSnapshot: SaveReadSnapshot? = null
    private var upReadTimeSeq = 0L
    private var upReadTimeJob: Job? = null
    val downloadedChapters = hashSetOf<Int>()

    private data class SaveReadSnapshot(
        val seq: Long,
        val book: Book,
        val chapterIndex: Int,
        val chapterPos: Int,
        val chapterTime: Long,
        val pageChanged: Boolean,
    )
    val downloadFailChapters = hashMapOf<Int, Int>()
    var contentProcessor: ContentProcessor? = null
    val downloadScope = CoroutineScope(SupervisorJob() + IO)
    val preDownloadSemaphore = Semaphore(2)
    val executor = globalExecutor

    fun resetData(book: Book) {
        releaseAndCancel()
        ReadBook.book = book
        readRecord.bookName = book.name
        readRecord.readTime = appDb.readRecordDao.getReadTime(book.name) ?: 0
        chapterSize = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        contentProcessor = ContentProcessor.get(book)
        durChapterIndex = book.durChapterIndex
        durChapterPos = book.durChapterPos
        isLocalBook = book.isLocal
        clearTextChapter()
        callBack?.upContent()
        callBack?.upMenuView()
        callBack?.upPageAnim()
        upWebBook(book)
        lastBookProgress = null
        webBookProgress = null
        TextFile.clear()
        synchronized(this) {
            loadingChapters.clear()
            downloadedChapters.clear()
            downloadFailChapters.clear()
        }
    }

    fun upData(book: Book) {
        releaseAndCancel()
        ReadBook.book = book
        chapterSize = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        if (durChapterIndex != book.durChapterIndex) {
            durChapterIndex = book.durChapterIndex
            durChapterPos = book.durChapterPos
            clearTextChapter()
        }
        if (curTextChapter?.isCompleted == false) {
            curTextChapter = null
        }
        if (nextTextChapter?.isCompleted == false) {
            nextTextChapter = null
        }
        if (prevTextChapter?.isCompleted == false) {
            prevTextChapter = null
        }
        callBack?.upMenuView()
        upWebBook(book)
        synchronized(this) {
            loadingChapters.clear()
            downloadedChapters.clear()
            downloadFailChapters.clear()
        }
    }

    fun upWebBook(book: Book) {
        if (book.isLocal) {
            bookSource = null
            if (book.getImageStyle().isNullOrBlank() && (book.isImage || book.isPdf)) {
                book.setImageStyle(Book.imgStyleFull)
            }
        } else {
            appDb.bookSourceDao.getBookSource(book.origin)?.let {
                bookSource = it
                if (book.getImageStyle().isNullOrBlank()) {
                    var imageStyle = it.getContentRule().imageStyle
                    if (imageStyle.isNullOrBlank() && (book.isImage || book.isPdf)) {
                        imageStyle = Book.imgStyleFull
                    }
                    book.setImageStyle(imageStyle)
                    if (imageStyle.equals(Book.imgStyleSingle, true)) {
                        book.setPageAnim(0)
                    }
                }
            } ?: let {
                bookSource = null
            }
        }
    }

    fun upReadBookConfig(book: Book) {
        val oldIndex = ReadBookConfig.styleSelect
        ReadBookConfig.isComic = book.isImage
        if (oldIndex != ReadBookConfig.styleSelect) {
            postEvent(EventBus.UP_CONFIG, arrayListOf(1, 2, 5))
            if (AppConfig.readBarStyleFollowPage) {
                postEvent(EventBus.UPDATE_READ_ACTION_BAR, true)
            }
        }
    }

    fun setProgress(progress: BookProgress) {
        manualNavGeneration.incrementAndGet()
        if (progress.durChapterIndex < chapterSize &&
            (durChapterIndex != progress.durChapterIndex
                    || durChapterPos != progress.durChapterPos)
        ) {
            durChapterIndex = progress.durChapterIndex
            durChapterPos = progress.durChapterPos
            saveRead()
            clearTextChapter()
            callBack?.upContent()
            loadContent(resetPageOffset = true)
        }
    }

    //暂时保存跳转前进度
    fun saveCurrentBookProgress() {
        if (lastBookProgress != null) return //避免进度条连续跳转不能覆盖最初的进度记录
        lastBookProgress = book?.let { BookProgress(it) }
    }

    //恢复跳转前进度
    fun restoreLastBookProgress() {
        lastBookProgress?.let {
            setProgress(it)
            lastBookProgress = null
        }
    }

    fun clearTextChapter() {
        clearExpiredChapterLoadingJob(true)
        prevTextChapter = null
        curTextChapter = null
        nextTextChapter = null
    }

    fun clearSearchResult() {
        curTextChapter?.clearSearchResult()
        prevTextChapter?.clearSearchResult()
        nextTextChapter?.clearSearchResult()
    }

    fun uploadProgress(toast: Boolean = false, successAction: (() -> Unit)? = null) {
        book?.let {
            launch(IO) {
                AppWebDav.uploadBookProgress(it, toast) {
                    successAction?.invoke()
                }
                ensureActive()
                it.update()
            }
        }
    }

    /**
     * 同步阅读进度
     * 如果当前进度快于服务器进度或者没有进度进行上传，如果慢与服务器进度则执行传入动作
     */
    fun syncProgress(
        newProgressAction: ((progress: BookProgress) -> Unit)? = null,
        uploadSuccessAction: (() -> Unit)? = null,
        syncSuccessAction: (() -> Unit)? = null
    ) {
        if (!AppConfig.syncBookProgress) return
        val book = book ?: return
        Coroutine.async {
            AppWebDav.getBookProgress(book)
        }.onError {
            AppLog.put("拉取阅读进度失败", it)
        }.onSuccess { progress ->
            if (progress == null || progress.durChapterIndex < book.durChapterIndex ||
                (progress.durChapterIndex == book.durChapterIndex
                        && progress.durChapterPos < book.durChapterPos)
            ) {
                // 服务器没有进度或者进度比服务器快，上传现有进度
                Coroutine.async {
                    AppWebDav.uploadBookProgress(BookProgress(book), uploadSuccessAction)
                    book.update()
                }
            } else if (progress.durChapterIndex > book.durChapterIndex ||
                progress.durChapterPos > book.durChapterPos
            ) {
                // 进度比服务器慢，执行传入动作
                newProgressAction?.invoke(progress)
            } else {
                syncSuccessAction?.invoke()
            }
        }
    }

    private fun scheduleUpReadTime() {
        synchronized(saveLock) {
            upReadTimeSeq++
            val seq = upReadTimeSeq
            upReadTimeJob?.cancel()
            upReadTimeJob = launch(IO) {
                delay(SAVE_READ_DEBOUNCE_MS)
                val shouldRun = synchronized(saveLock) {
                    if (seq == upReadTimeSeq) {
                        upReadTimeJob = null
                        true
                    } else {
                        false
                    }
                }
                if (shouldRun) {
                    upReadTimeNow()
                }
            }
        }
    }

    private fun flushPendingUpReadTime() {
        val hasPending = synchronized(saveLock) {
            val active = upReadTimeJob?.isActive == true
            upReadTimeJob?.cancel()
            upReadTimeJob = null
            if (active) {
                upReadTimeSeq++
            }
            active
        }
        if (hasPending) {
            upReadTimeNow()
        }
    }

    fun upReadTime() {
        synchronized(saveLock) {
            upReadTimeSeq++
            upReadTimeJob?.cancel()
            upReadTimeJob = null
        }
        upReadTimeNow()
    }

    private fun upReadTimeNow() {
        executor.execute {
            if (!AppConfig.enableReadRecord) {
                return@execute
            }
            synchronized(readRecord) {
                val now = System.currentTimeMillis()
                readRecord.readTime = readRecord.readTime + now - readStartTime
                readStartTime = now
                readRecord.lastRead = now
                appDb.readRecordDao.insert(readRecord)
            }
        }
    }

    fun upMsg(msg: String?) {
        if (ReadBook.msg != msg) {
            ReadBook.msg = msg
            callBack?.upContent()
        }
    }

    fun moveToNextPage(manual: Boolean = true): Boolean {
        if (manual) manualNavGeneration.incrementAndGet()
        var hasNextPage = false
        curTextChapter?.let {
            val nextPagePos = it.getNextPageLength(it.positionMapper.sourceToDisplayPos(durChapterPos))
            if (nextPagePos >= 0) {
                hasNextPage = true
                it.getPage(durPageIndex)?.removePageAloudSpan()
                durChapterPos = it.positionMapper.pageStartToSourcePos(nextPagePos)
                callBack?.cancelSelect()
                callBack?.upContent()
                saveRead(true)
            }
        }
        return hasNextPage
    }

    fun moveToPrevPage(manual: Boolean = true): Boolean {
        if (manual) manualNavGeneration.incrementAndGet()
        var hasPrevPage = false
        curTextChapter?.let {
            val prevPagePos = it.getPrevPageLength(it.positionMapper.sourceToDisplayPos(durChapterPos))
            if (prevPagePos >= 0) {
                hasPrevPage = true
                durChapterPos = it.positionMapper.pageStartToSourcePos(prevPagePos)
                callBack?.upContent()
                saveRead(true)
            }
        }
        return hasPrevPage
    }

    private fun replenishRollingBuffer() {
        val book = book ?: return
        if (book.getEffectiveTranslateMode() == TranslationModes.MODE_OFF) return
        runCatching { TranslationHub.engine.maybeTriggerRollingBuffer(book.bookUrl, durChapterIndex) }
    }

    fun moveToNextChapter(
        upContent: Boolean,
        upContentInPlace: Boolean = true,
        manual: Boolean = true
    ): Boolean {
        if (manual) manualNavGeneration.incrementAndGet()
        if (durChapterIndex < chapterSize - 1) {
            durChapterPos = 0
            durChapterIndex++
            clearExpiredChapterLoadingJob()
            prevTextChapter = curTextChapter
            curTextChapter = nextTextChapter
            nextTextChapter = null
            if (curTextChapter == null) {
                AppLog.putDebug("moveToNextChapter-章节未加载,开始加载")
                if (upContentInPlace) callBack?.upContent()
                loadContent(durChapterIndex, upContent, resetPageOffset = false)
            } else {
                replenishRollingBuffer()
                if (upContent && upContentInPlace) {
                    AppLog.putDebug("moveToNextChapter-章节已加载,刷新视图")
                    callBack?.upContent()
                }
            }
            loadContent(durChapterIndex.plus(1), upContent, false)
            saveRead()
            callBack?.upMenuView()
            AppLog.putDebug("moveToNextChapter-curPageChanged()")
            curPageChanged()
            return true
        } else {
            AppLog.putDebug("跳转下一章失败,没有下一章")
            return false
        }
    }

    suspend fun moveToNextChapterAwait(
        upContent: Boolean,
        upContentInPlace: Boolean = true
    ): Boolean {
        manualNavGeneration.incrementAndGet()
        if (durChapterIndex < chapterSize - 1) {
            durChapterPos = 0
            durChapterIndex++
            clearExpiredChapterLoadingJob()
            prevTextChapter = curTextChapter
            curTextChapter = nextTextChapter
            nextTextChapter = null
            if (curTextChapter == null) {
                AppLog.putDebug("moveToNextChapter-章节未加载,开始加载")
                if (upContentInPlace) callBack?.upContentAwait()
                loadContentAwait(durChapterIndex, upContent, resetPageOffset = false)
            } else {
                replenishRollingBuffer()
                if (upContent && upContentInPlace) {
                    AppLog.putDebug("moveToNextChapter-章节已加载,刷新视图")
                    callBack?.upContentAwait()
                }
            }
            loadContent(durChapterIndex.plus(1), upContent, false)
            saveRead()
            callBack?.upMenuView()
            AppLog.putDebug("moveToNextChapter-curPageChanged()")
            curPageChanged()
            return true
        } else {
            AppLog.putDebug("跳转下一章失败,没有下一章")
            return false
        }
    }

    fun moveToPrevChapter(
        upContent: Boolean,
        toLast: Boolean = true,
        upContentInPlace: Boolean = true,
        manual: Boolean = true
    ): Boolean {
        if (manual) manualNavGeneration.incrementAndGet()
        if (durChapterIndex > 0) {
            durChapterPos = if (toLast) {
                prevTextChapter?.let { it.positionMapper.pageStartToSourcePos(it.lastReadLength) } ?: Int.MAX_VALUE
            } else 0
            durChapterIndex--
            clearExpiredChapterLoadingJob()
            nextTextChapter = curTextChapter
            curTextChapter = prevTextChapter
            prevTextChapter = null
            if (curTextChapter == null) {
                if (upContentInPlace) callBack?.upContent()
                loadContent(durChapterIndex, upContent, resetPageOffset = false)
            } else {
                replenishRollingBuffer()
                if (upContent && upContentInPlace) callBack?.upContent()
            }
            loadContent(durChapterIndex.minus(1), upContent, false)
            saveRead()
            callBack?.upMenuView()
            curPageChanged()
            return true
        } else {
            return false
        }
    }

    fun skipToPage(index: Int, success: (() -> Unit)? = null) {
        manualNavGeneration.incrementAndGet()
        durChapterPos = curTextChapter?.let { it.positionMapper.pageStartToSourcePos(it.getReadLength(index)) } ?: index
        callBack?.upContent {
            success?.invoke()
        }
        curPageChanged()
        saveRead(true)
    }

    fun setPageIndex(index: Int) {
        manualNavGeneration.incrementAndGet()
        recycleRecorders(durPageIndex, index)
        durChapterPos = curTextChapter?.let { it.positionMapper.pageStartToSourcePos(it.getReadLength(index)) } ?: index
        saveRead(true)
        curPageChanged(true)
    }

    fun recycleRecorders(beforeIndex: Int, afterIndex: Int) {
        if (!AppConfig.optimizeRender) {
            return
        }
        executor.execute {
            val textChapter = curTextChapter ?: return@execute
            if (afterIndex > beforeIndex) {
                textChapter.getPage(afterIndex - 2)?.recycleRecorders()
            }
            if (afterIndex < beforeIndex) {
                textChapter.getPage(afterIndex + 3)?.recycleRecorders()
            }
        }
    }

    fun openChapter(
        index: Int,
        durChapterPos: Int = 0,
        upContent: Boolean = true,
        success: (() -> Unit)? = null
    ) {
        manualNavGeneration.incrementAndGet()
        if (index < chapterSize) {
            clearTextChapter()
            if (upContent) callBack?.upContent()
            durChapterIndex = index
            ReadBook.durChapterPos = durChapterPos
            saveRead()
            loadContent(resetPageOffset = true) {
                success?.invoke()
            }
        }
    }

    /**
     * 当前页面变化
     */
    private fun curPageChanged(
        pageChanged: Boolean = false,
        preserveReadAloud: Boolean = false
    ) {
        callBack?.pageChanged(isRelayout = preserveReadAloud)
        curTextChapter?.let {
            if (BaseReadAloudService.isRun && it.isCompleted) {
                if (preserveReadAloud) {
                    postEvent(EventBus.READ_ALOUD_RELAYOUT, it)
                } else {
                    val scrollPageAnim = pageAnim() == 3
                    if (scrollPageAnim && pageChanged) {
                        ReadAloud.pause(appCtx)
                    } else {
                        readAloud(!BaseReadAloudService.pause)
                    }
                }
            }
        }
        if (pageChanged) {
            scheduleUpReadTime()
        } else {
            upReadTime()
        }
        preDownload()
    }

    /**
     * 朗读
     */
    fun readAloud(play: Boolean = true, startPos: Int = 0) {
        book ?: return
        val textChapter = curTextChapter ?: return
        if (textChapter.isCompleted) {
            ReadAloud.play(appCtx, play, startPos = startPos)
        }
    }

    /**
     * 当前页数
     */
    val durPageIndex: Int
        get() {
            return curTextChapter?.let {
                it.getPageIndexByCharIndex(it.positionMapper.sourceToDisplayPos(durChapterPos))
            } ?: durChapterPos
        }

    val isScroll inline get() = pageAnim() == scrollPageAnim

    val contentLoadFinish get() = curTextChapter != null || msg != null

    /**
     * chapterOnDur: 0为当前页,1为下一页,-1为上一页
     */
    fun textChapter(chapterOnDur: Int = 0): TextChapter? {
        return when (chapterOnDur) {
            0 -> curTextChapter
            1 -> nextTextChapter
            -1 -> prevTextChapter
            else -> null
        }
    }

    /**
     * 加载当前章节和前后一章内容
     * @param resetPageOffset 滚动阅读是否重置滚动位置
     * @param success 当前章节加载完成回调
     */
    fun loadContent(
        resetPageOffset: Boolean,
        preserveReadAloud: Boolean = false,
        success: (() -> Unit)? = null
    ) {
        val navGen = manualNavGeneration.get()
        loadContent(
            durChapterIndex,
            resetPageOffset = resetPageOffset,
            preserveReadAloud = preserveReadAloud,
            navGen = navGen,
            success = { success?.invoke() }
        )
        loadContent(
            durChapterIndex + 1, resetPageOffset = resetPageOffset,
            preserveReadAloud = preserveReadAloud, navGen = navGen
        )
        loadContent(
            durChapterIndex - 1, resetPageOffset = resetPageOffset,
            preserveReadAloud = preserveReadAloud, navGen = navGen
        )
    }

    fun loadOrUpContent() {
        if (curTextChapter == null) {
            loadContent(durChapterIndex)
        } else {
            callBack?.upContent()
        }
        if (nextTextChapter == null) {
            loadContent(durChapterIndex + 1)
        }
        if (prevTextChapter == null) {
            loadContent(durChapterIndex - 1)
        }
    }

    /**
     * 加载章节内容
     * @param index 章节序号
     * @param upContent 是否更新视图
     * @param resetPageOffset 滚动阅读是否重置滚动位置
     * @param success 加载完成回调
     */
    fun loadContent(
        index: Int,
        upContent: Boolean = true,
        resetPageOffset: Boolean = false,
        preserveReadAloud: Boolean = false,
        navGen: Long = manualNavGeneration.get(),
        success: (() -> Unit)? = null
    ) {
        Coroutine.async {
            val book = book!!
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, index) ?: return@async
            if (addLoading(index)) {
                BookHelp.getContent(book, chapter)?.let {
                    contentLoadFinish(
                        book,
                        chapter,
                        it,
                        upContent,
                        resetPageOffset,
                        success = success,
                        preserveReadAloud = preserveReadAloud,
                        expectedNavGen = navGen
                    )
                } ?: download(
                    downloadScope,
                    chapter,
                    resetPageOffset,
                    success = success,
                    preserveReadAloud = preserveReadAloud,
                    expectedNavGen = navGen
                )
            }
        }.onError {
            AppLog.put("加载正文出错\n${it.localizedMessage}")
        }
    }

    suspend fun loadContentAwait(
        index: Int,
        upContent: Boolean = true,
        resetPageOffset: Boolean = false,
        preserveReadAloud: Boolean = false,
        navGen: Long = manualNavGeneration.get(),
        success: (() -> Unit)? = null
    ) = withContext(IO) {
        if (addLoading(index)) {
            try {
                val book = book!!
                val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, index)!!
                val content = BookHelp.getContent(book, chapter) ?: downloadAwait(chapter)
                val loaded = contentLoadFinishAwait(
                    book, chapter, content, upContent, resetPageOffset,
                    preserveReadAloud = preserveReadAloud,
                    expectedNavGen = navGen
                )
                if (loaded) success?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("加载正文出错\n${e.localizedMessage}")
            } finally {
                removeLoading(index)
            }
        }
    }

    /**
     * 下载正文
     */
    private suspend fun downloadIndex(index: Int) {
        if (index < 0) return
        if (index > chapterSize - 1) {
            upToc()
            return
        }
        val book = book ?: return
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, index) ?: return
        if (BookHelp.hasContent(book, chapter)) {
            downloadedChapters.add(chapter.index)
        } else {
            delay(1000)
            if (addLoading(index)) {
                download(downloadScope, chapter, false, preDownloadSemaphore)
            }
        }
    }

    /**
     * 下载正文
     */
    private fun download(
        scope: CoroutineScope,
        chapter: BookChapter,
        resetPageOffset: Boolean,
        semaphore: Semaphore? = null,
        success: (() -> Unit)? = null,
        preserveReadAloud: Boolean = false,
        expectedNavGen: Long = manualNavGeneration.get()
    ) {
        val book = book ?: return removeLoading(chapter.index)
        val bookSource = bookSource
        if (bookSource != null) {
            CacheBook.getOrCreate(bookSource, book).download(
                scope, chapter, semaphore,
                preserveReadAloud = preserveReadAloud,
                expectedNavGen = expectedNavGen,
                resetPageOffset = resetPageOffset,
                success = success
            )
        } else {
            val msg = if (book.isLocal) "无内容" else "没有书源"
            contentLoadFinish(
                book,
                chapter,
                "加载正文失败\n$msg",
                resetPageOffset = resetPageOffset,
                success = success,
                preserveReadAloud = preserveReadAloud,
                expectedNavGen = expectedNavGen
            )
        }
    }

    private suspend fun downloadAwait(chapter: BookChapter): String {
        val book = book!!
        val bookSource = bookSource
        if (bookSource != null) {
            return CacheBook.getOrCreate(bookSource, book).downloadAwait(chapter)
        } else {
            val msg = if (book.isLocal) "无内容" else "没有书源"
            return "加载正文失败\n$msg"
        }
    }

    @Synchronized
    private fun addLoading(index: Int): Boolean {
        if (loadingChapters.contains(index)) return false
        loadingChapters.add(index)
        return true
    }

    @Synchronized
    fun removeLoading(index: Int) {
        loadingChapters.remove(index)
    }

    /**
     * 内容加载完成
     */
    @Synchronized
    fun contentLoadFinish(
        book: Book,
        chapter: BookChapter,
        content: String,
        upContent: Boolean = true,
        resetPageOffset: Boolean,
        canceled: Boolean = false,
        success: (() -> Unit)? = null,
        preserveReadAloud: Boolean = false,
        expectedNavGen: Long = manualNavGeneration.get()
    ) {
        removeLoading(chapter.index)
        if (canceled || chapter.index !in durChapterIndex - 1..durChapterIndex + 1) {
            return
        }
        chapterLoadingJobs[chapter.index]?.cancel()
        val job = Coroutine.async(this, start = CoroutineStart.LAZY) {
            buildAndConsumeTextChapter(
                this, book, chapter, content, upContent, resetPageOffset,
                preserveReadAloud, expectedNavGen, cancelPrevious = false
            )
        }.onError {
            if (it is CancellationException) {
                return@onError
            }
            AppLog.put("ChapterProvider ERROR", it)
            appCtx.toastOnUi("ChapterProvider ERROR:\n${it.stackTraceStr}")
        }.onSuccess { loaded ->
            if (loaded) success?.invoke()
        }
        chapterLoadingJobs[chapter.index] = job
        job.start()
    }

    suspend fun contentLoadFinishAwait(
        book: Book,
        chapter: BookChapter,
        content: String,
        upContent: Boolean = true,
        resetPageOffset: Boolean,
        preserveReadAloud: Boolean = false,
        expectedNavGen: Long = manualNavGeneration.get()
    ): Boolean {
        chapterLoadingJobs.remove(chapter.index)?.cancel()
        removeLoading(chapter.index)
        if (chapter.index !in durChapterIndex - 1..durChapterIndex + 1) {
            return false
        }
        return kotlin.runCatching {
            coroutineScope {
                buildAndConsumeTextChapter(
                    this, book, chapter, content, upContent, resetPageOffset,
                    preserveReadAloud, expectedNavGen, cancelPrevious = true
                )
            }
        }.onFailure {
            if (it is CancellationException) throw it
            AppLog.put("ChapterProvider ERROR", it)
            appCtx.toastOnUi("ChapterProvider ERROR:\n${it.stackTraceStr}")
        }.getOrDefault(false)
    }

    private suspend fun buildAndConsumeTextChapter(
        layoutScope: CoroutineScope,
        book: Book,
        chapter: BookChapter,
        content: String,
        upContent: Boolean,
        resetPageOffset: Boolean,
        preserveReadAloud: Boolean,
        expectedNavGen: Long,
        cancelPrevious: Boolean
    ): Boolean {
        val contentProcessor = ContentProcessor.get(book.name, book.origin)
        val displayTitle = chapter.getDisplayTitle(
            contentProcessor.getTitleReplaceRules(),
            book.getUseReplaceRule()
        )
        val contents = contentProcessor
            .getContent(book, chapter, content, includeTitle = false)
        currentCoroutineContext().ensureActive()
        val offset = chapter.index - durChapterIndex
        if (offset !in -1..1 || this.book?.bookUrl != book.bookUrl) return false
        val effectiveTranslateMode = book.getEffectiveTranslateMode()
        val translation = if (effectiveTranslateMode != TranslationModes.MODE_OFF) {
            TranslationHub.translationStore.getChapter(book.getFolderNameNoCache(), chapter.index)
        } else null
        val composed = TranslationComposer.compose(
            displayTitle, contents, translation, effectiveTranslateMode, ReadBookConfig.paragraphIndent,
            inlineImages = book.getImageStyle().equals(Book.imgStyleText, true),
            splitLongBilingual = TranslateLlmConfig.isSplitLongBilingual(),
            quoteInnerDistinct = AppConfig.quoteInnerDistinct
        )
        if (offset == 0) {
            replenishRollingBuffer()
        }
        val textChapter = ChapterProvider.getTextChapterAsync(
            layoutScope, book, chapter, composed.displayTitle, composed.content, chapterSize
        ).apply {
            positionMapper = composed.content.positionMapper
            if (translation != null && (ReadBookConfig.titleMode != 2 || chapter.isVolume || contents.textList.isEmpty())) {
                fun titleLength(title: String) = title.splitNotBlank("\n").sumOf { it.length + 1 }
                positionMapper = positionMapper.withTitle(titleLength(displayTitle), titleLength(composed.displayTitle))
            }
        }
        if (cancelPrevious) {
            // Stop the old producer before waiting for its consumer to release the lock.
            when (offset) {
                0 -> curTextChapter?.cancelLayout()
                -1 -> prevTextChapter?.cancelLayout()
                1 -> nextTextChapter?.cancelLayout()
            }
        }
        suspend fun publishIfCurrent(publish: () -> Unit): Boolean = withContext(Main) {
            ensureActive()
            if (ReadBook.book?.bookUrl != book.bookUrl || chapter.index - durChapterIndex != offset) {
                textChapter.cancelLayout()
                return@withContext false
            }
            publish()
            true
        }
        when (offset) {
            0 -> curChapterLoadingLock.withLock {
                if (!publishIfCurrent { curTextChapter = textChapter }) return false
                callBack?.upMenuView()
                var available = false
                for (page in textChapter.layoutChannel) {
                    val index = page.index
                    if (!available && page.containPos(textChapter.positionMapper.sourceToDisplayPos(durChapterPos))) {
                        if (upContent) {
                            callBack?.upContent(offset, resetPageOffset)
                        }
                        available = true
                    }
                    if (upContent && isScroll) {
                        if (max(index - 3, 0) < durPageIndex) {
                            callBack?.upContent(offset, false)
                        }
                    }
                    callBack?.onLayoutPageCompleted(index, page)
                }
                if (upContent) callBack?.upContent(offset, !available && resetPageOffset)
                curPageChanged(
                    preserveReadAloud = preserveReadAloud && expectedNavGen == manualNavGeneration.get()
                )
                callBack?.contentLoadFinish()
            }

            -1 -> prevChapterLoadingLock.withLock {
                if (!publishIfCurrent { prevTextChapter = textChapter }) return false
                textChapter.layoutChannel.receiveAsFlow().collect()
                if (upContent) callBack?.upContent(offset, resetPageOffset)
            }

            1 -> nextChapterLoadingLock.withLock {
                if (!publishIfCurrent { nextTextChapter = textChapter }) return false
                for (page in textChapter.layoutChannel) {
                    if (page.index > 1) {
                        continue
                    }
                    if (upContent) callBack?.upContent(offset, resetPageOffset)
                }
            }
        }
        return true
    }

    @Synchronized
    fun upToc() {
        val bookSource = bookSource ?: return
        val book = book ?: return
        if (!book.canUpdate) return
        if (chapterSize - durChapterIndex - 1 >= 3) return
        if (System.currentTimeMillis() - book.lastCheckTime < 600000) return
        book.lastCheckTime = System.currentTimeMillis()
        val oldBook = book.copy()
        WebBook.getChapterList(this, bookSource, book).onSuccess(IO) { cList ->
            ensureActive()
            if (cList.size > chapterSize) {
                if (oldBook.bookUrl == book.bookUrl) {
                    appDb.bookDao.update(book)
                } else {
                    appDb.bookDao.replace(oldBook, book)
                    BookHelp.updateCacheFolder(oldBook, book)
                }
                appDb.bookChapterDao.delByBook(oldBook.bookUrl)
                appDb.bookChapterDao.insert(*cList.toTypedArray())
                onChapterListUpdated(book, false)
                nextTextChapter ?: loadContent(durChapterIndex + 1)
            }
        }
    }

    fun pageAnim(): Int {
        return book?.getPageAnim() ?: ReadBookConfig.pageAnim
    }

    fun setCharset(charset: String) {
        book?.let {
            it.charset = charset
            callBack?.loadChapterList(it)
        }
        saveRead()
    }

    fun saveRead(pageChanged: Boolean = false) {
        val curBook = book ?: return
        val now = System.currentTimeMillis()
        val targetChapterIndex = durChapterIndex
        val targetChapterPos = durChapterPos
        val isChapterChanged = curBook.durChapterIndex != targetChapterIndex
        // Synchronously update in-memory progress so BookProgress(book) / WebDAV sync see fresh state
        curBook.lastCheckCount = 0
        curBook.durChapterTime = now
        curBook.durChapterIndex = targetChapterIndex
        curBook.durChapterPos = targetChapterPos

        val snapshot: SaveReadSnapshot
        val shouldDebounce: Boolean
        synchronized(saveLock) {
            saveSeq++
            val seq = saveSeq
            shouldDebounce = pageChanged && !isChapterChanged
            if (!shouldDebounce) {
                pendingFullSaveBooks[curBook.bookUrl] = seq
            }
            snapshot = SaveReadSnapshot(
                seq = seq,
                book = curBook,
                chapterIndex = targetChapterIndex,
                chapterPos = targetChapterPos,
                chapterTime = now,
                pageChanged = shouldDebounce
            )
            saveReadJob?.cancel()
            if (shouldDebounce) {
                pendingSaveSnapshot = snapshot
                saveReadJob = launch(IO) {
                    delay(SAVE_READ_DEBOUNCE_MS)
                    val toFlush = synchronized(saveLock) {
                        if (snapshot.seq == saveSeq) {
                            pendingSaveSnapshot = null
                            saveReadJob = null
                            snapshot
                        } else {
                            null
                        }
                    }
                    toFlush?.let { persistSaveReadSnapshot(it) }
                }
            } else {
                pendingSaveSnapshot = null
                saveReadJob = null
            }
        }
        if (!shouldDebounce) {
            flushPendingUpReadTime()
            persistSaveReadSnapshot(snapshot)
        }
    }

    private fun flushPendingSaveRead() {
        val toFlush = synchronized(saveLock) {
            saveReadJob?.cancel()
            saveReadJob = null
            pendingSaveSnapshot?.also { pendingSaveSnapshot = null }
        }
        toFlush?.let { persistSaveReadSnapshot(it) }
    }

    private fun persistSaveReadSnapshot(snapshot: SaveReadSnapshot) {
        executor.execute {
            kotlin.runCatching {
                val targetBook = snapshot.book
                if (!snapshot.pageChanged) {
                    appDb.bookChapterDao.getChapter(targetBook.bookUrl, snapshot.chapterIndex)?.let {
                        targetBook.durChapterTitle = it.getDisplayTitle(
                            ContentProcessor.get(targetBook.name, targetBook.origin).getTitleReplaceRules(),
                            targetBook.getUseReplaceRule()
                        )
                    }
                }
                val (stillLatest, needsFullSave, requiredFullSeq) = synchronized(saveLock) {
                    val reqSeq = pendingFullSaveBooks[targetBook.bookUrl]
                    Triple(
                        snapshot.seq == saveSeq,
                        !snapshot.pageChanged || reqSeq != null,
                        reqSeq
                    )
                }
                if (stillLatest || needsFullSave || targetBook.bookUrl != book?.bookUrl) {
                    if (!needsFullSave) {
                        appDb.bookDao.upReadProgress(
                            bookUrl = targetBook.bookUrl,
                            durChapterIndex = snapshot.chapterIndex,
                            durChapterPos = snapshot.chapterPos,
                            durChapterTitle = targetBook.durChapterTitle,
                            durChapterTime = snapshot.chapterTime
                        )
                    } else {
                        appDb.runInTransaction {
                            val latestDbBook = appDb.bookDao.getBook(targetBook.bookUrl)
                            val toSave = targetBook.copy()
                            toSave.lastCheckCount = 0
                            toSave.durChapterIndex = snapshot.chapterIndex
                            toSave.durChapterPos = snapshot.chapterPos
                            toSave.durChapterTitle = targetBook.durChapterTitle
                            toSave.durChapterTime = snapshot.chapterTime
                            if (latestDbBook != null) {
                                val mergedConfig = (toSave.readConfig?.copy() ?: latestDbBook.readConfig?.copy())
                                    ?.apply {
                                        ttsEngine = latestDbBook.readConfig?.ttsEngine
                                        translateMode = latestDbBook.readConfig?.translateMode ?: translateMode
                                        translateTtsMode = latestDbBook.readConfig?.translateTtsMode ?: translateTtsMode
                                        translatedTtsEngine = latestDbBook.readConfig?.translatedTtsEngine
                                    }
                                toSave.readConfig = mergedConfig
                            }
                            appDb.bookDao.update(toSave)
                        }
                        synchronized(saveLock) {
                            val curReq = pendingFullSaveBooks[targetBook.bookUrl]
                            if (curReq != null && (snapshot.seq >= curReq || requiredFullSeq == curReq)) {
                                pendingFullSaveBooks.remove(targetBook.bookUrl)
                            }
                        }
                    }
                }
            }.onFailure {
                AppLog.put("保存书籍阅读进度信息出错\n$it", it)
            }
        }
    }

    /**
     * 预下载
     */
    private fun preDownload() {
        if (book?.isLocal == true) return
        val targetChapterIndex = durChapterIndex
        executor.execute {
            if (AppConfig.preDownloadNum < 2) {
                upToc()
                return@execute
            }
            if (preDownloadTask?.isActive == true && preDownloadChapterIndex == targetChapterIndex) {
                return@execute
            }
            preDownloadTask?.cancel()
            preDownloadChapterIndex = targetChapterIndex
            preDownloadTask = launch(IO) {
                //预下载
                launch {
                    val maxChapterIndex =
                        min(targetChapterIndex + AppConfig.preDownloadNum, chapterSize)
                    for (i in targetChapterIndex.plus(2)..maxChapterIndex) {
                        if (downloadedChapters.contains(i)) continue
                        if ((downloadFailChapters[i] ?: 0) >= 3) continue
                        downloadIndex(i)
                    }
                }
                launch {
                    val minChapterIndex = targetChapterIndex - min(5, AppConfig.preDownloadNum)
                    for (i in targetChapterIndex.minus(2) downTo minChapterIndex) {
                        if (downloadedChapters.contains(i)) continue
                        if ((downloadFailChapters[i] ?: 0) >= 3) continue
                        downloadIndex(i)
                    }
                }
            }
        }
    }

    fun cancelPreDownloadTask() {
        if (contentLoadFinish) {
            preDownloadTask?.cancel()
            preDownloadChapterIndex = -1
            downloadScope.coroutineContext.cancelChildren()
        }
    }

    fun onChapterListUpdated(
        newBook: Book,
        loadContent: Boolean = true,
        resetChapterIndex: Boolean = false
    ) {
        if (newBook.isSameNameAuthor(book)) {
            val oldIndex = durChapterIndex
            book = newBook
            chapterSize = newBook.totalChapterNum
            val maxIndex = (chapterSize - 1).coerceAtLeast(0)
            durChapterIndex = if (resetChapterIndex) {
                newBook.durChapterIndex.coerceIn(0, maxIndex)
            } else {
                durChapterIndex.coerceIn(0, maxIndex)
            }
            if (resetChapterIndex && durChapterIndex != oldIndex) {
                durChapterPos = newBook.durChapterPos
            }
            callBack?.upMenuView()
            if (callBack == null) {
                clearTextChapter()
            } else if (loadContent) {
                clearTextChapter()
                loadContent(true)
            }
        }
    }

    private fun clearExpiredChapterLoadingJob(clearAll: Boolean = false) {
        val iterator = chapterLoadingJobs.iterator()
        while (iterator.hasNext()) {
            val (index, job) = iterator.next()
            if (clearAll || index !in durChapterIndex - 1..durChapterIndex + 1) {
                job.cancel()
                iterator.remove()
            }
        }
    }

    /**
     * 注册回调
     */
    fun register(cb: CallBack) {
        callBack?.notifyBookChanged()
        callBack = cb
    }

    /**
     * 取消注册回调
     */
    fun unregister(cb: CallBack) {
        if (callBack === cb) {
            callBack = null
        }
        releaseAndCancel()
        if (callBack == null && !BaseReadAloudService.isRun) {
            clearTextChapter()
        }
    }

    private fun releaseAndCancel() {
        flushPendingSaveRead()
        flushPendingUpReadTime()
        msg = null
        preDownloadTask?.cancel()
        preDownloadChapterIndex = -1
        downloadScope.coroutineContext.cancelChildren()
        coroutineContext.cancelChildren()
        ImageProvider.clear()
        clearExpiredChapterLoadingJob(true)
        if (!CacheBookService.isRun) {
            CacheBook.close()
        }
    }

    interface CallBack : LayoutProgressListener {
        fun upMenuView()

        fun loadChapterList(book: Book)

        fun upContent(
            relativePosition: Int = 0,
            resetPageOffset: Boolean = true,
            success: (() -> Unit)? = null
        )

        suspend fun upContentAwait(
            relativePosition: Int = 0,
            resetPageOffset: Boolean = true,
            success: (() -> Unit)? = null
        )

        fun pageChanged(isRelayout: Boolean = false)

        fun contentLoadFinish()

        fun upPageAnim(upRecorder: Boolean = false)

        fun notifyBookChanged()

        fun sureNewProgress(progress: BookProgress)

        fun cancelSelect()
    }

}
