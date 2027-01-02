package io.legado.app.model

import android.content.Context
import android.content.Intent
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.IntentAction
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.service.BaseReadAloudService
import io.legado.app.service.HttpReadAloudService
import io.legado.app.service.TTSReadAloudService
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.StringUtils
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.startForegroundServiceCompat
import io.legado.app.utils.toastOnUi
import io.readr.app.translate.model.TranslationModes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import splitties.init.appCtx
import java.util.concurrent.atomic.AtomicLong

object ReadAloud {
    data class EffectiveEngine(
        val rawSpec: String?,
        val canonicalId: String,
        val displayName: String,
        val isBookOverride: Boolean,
        val httpTts: HttpTTS?,
    )

    private data class PendingSession(
        val pageIdx: Int,
        val cursor: Int?,
        val timeMinute: Int,
        val stopAfterChapter: Boolean,
        val prevClass: Class<*>,
        val prevCanonicalId: String?,
        val bookUrl: String?,
        val chapterIndex: Int,
    )

    private var aloudClass: Class<*> = TTSReadAloudService::class.java
    private var activeCanonicalId: String? = null
    @Volatile
    private var activeServiceClass: Class<*>? = null
    @Volatile
    private var pendingShutdown: CompletableDeferred<Unit>? = null
    private val pendingLock = Any()
    private var pendingRestartSession: PendingSession? = null
    @Volatile
    private var desiredPlayState: Boolean? = null
    private val engineSwitchMutex = Mutex()
    private val transitionGen = AtomicLong(0L)
    val ttsEngine: String?
        get() {
            val book = ReadBook.book
            val mode = book?.getEffectiveTranslateMode()
            return when {
                mode == TranslationModes.MODE_REPLACE ->
                    book.getTranslatedTtsEngine() ?: AppConfig.ttsEngine
                mode == TranslationModes.MODE_BILINGUAL &&
                    book.getTranslateTtsMode() != TranslationModes.TTS_ORIGINAL_ONLY ->
                    book.getTranslatedTtsEngine() ?: AppConfig.ttsEngine
                else -> book?.getTtsEngine() ?: AppConfig.ttsEngine
            }
        }
    @Volatile
    var resolvedEngineSpec: String? = null
    @Volatile
    var httpTTS: HttpTTS? = null

    fun canonicalEngineId(raw: String?, httpTts: HttpTTS?): String {
        if (httpTts != null) {
            return "http:${httpTts.id}"
        }
        if (!raw.isNullOrBlank() && !StringUtils.isNumeric(raw)) {
            val pkg = GSON.fromJsonObject<SelectItem<String>>(raw).getOrNull()?.value.orEmpty()
            return "sys:$pkg"
        }
        return "sys:"
    }

    private fun resolveSystemEngineTitle(raw: String, defaultSysName: String): String {
        val item = GSON.fromJsonObject<SelectItem<String>>(raw).getOrNull() ?: return defaultSysName
        if (item.value.isNullOrEmpty()) return defaultSysName
        return item.title.takeIf { it.isNotBlank() } ?: defaultSysName
    }

    /**
     * Strictly read-only effective engine resolution. Never mutates DB or preferences.
     */
    suspend fun resolveEffectiveEngine(book: Book? = ReadBook.book): EffectiveEngine {
        val defaultSysName = appCtx.getString(R.string.system_tts)
        return withContext(IO) {
            val bookRaw = book?.let {
                val mode = it.getEffectiveTranslateMode()
                when {
                    mode == TranslationModes.MODE_REPLACE -> it.getTranslatedTtsEngine()
                    mode == TranslationModes.MODE_BILINGUAL &&
                        it.getTranslateTtsMode() != TranslationModes.TTS_ORIGINAL_ONLY -> it.getTranslatedTtsEngine()
                    else -> it.getTtsEngine()
                }
            }
            if (bookRaw != null) {
                if (StringUtils.isNumeric(bookRaw)) {
                    val entity = bookRaw.toLongOrNull()?.let { appDb.httpTTSDao.get(it) }
                    if (entity != null) {
                        return@withContext EffectiveEngine(
                            rawSpec = bookRaw,
                            canonicalId = canonicalEngineId(bookRaw, entity),
                            displayName = entity.name,
                            isBookOverride = true,
                            httpTts = entity
                        )
                    }
                    // Deleted/stale HTTP ID on book: fall through to global without mutating DB
                } else {
                    val title = resolveSystemEngineTitle(bookRaw, defaultSysName)
                    return@withContext EffectiveEngine(
                        rawSpec = bookRaw,
                        canonicalId = canonicalEngineId(bookRaw, null),
                        displayName = title,
                        isBookOverride = true,
                        httpTts = null
                    )
                }
            }
            val globalRaw = AppConfig.ttsEngine
            if (globalRaw != null) {
                if (StringUtils.isNumeric(globalRaw)) {
                    val entity = globalRaw.toLongOrNull()?.let { appDb.httpTTSDao.get(it) }
                    if (entity != null) {
                        return@withContext EffectiveEngine(
                            rawSpec = globalRaw,
                            canonicalId = canonicalEngineId(globalRaw, entity),
                            displayName = entity.name,
                            isBookOverride = false,
                            httpTts = entity
                        )
                    }
                    // Deleted/stale global HTTP ID: fall back to system default without mutating prefs
                } else {
                    val title = resolveSystemEngineTitle(globalRaw, defaultSysName)
                    return@withContext EffectiveEngine(
                        rawSpec = globalRaw,
                        canonicalId = canonicalEngineId(globalRaw, null),
                        displayName = title,
                        isBookOverride = false,
                        httpTts = null
                    )
                }
            }
            EffectiveEngine(
                rawSpec = null,
                canonicalId = "sys:",
                displayName = defaultSysName,
                isBookOverride = false,
                httpTts = null
            )
        }
    }

    internal fun onServiceCreated(serviceClass: Class<*>) {
        activeServiceClass = serviceClass
    }

    internal fun onServiceDestroyed(serviceClass: Class<*>) {
        if (activeServiceClass == serviceClass) {
            activeServiceClass = null
        }
        pendingShutdown?.complete(Unit)
    }

    internal fun onServicePauseStateChanged(isPaused: Boolean) {
        desiredPlayState = !isPaused
    }

    private fun startAloudIntent(
        context: Context,
        targetClass: Class<*>,
        play: Boolean,
        pageIndex: Int,
        startPos: Int,
        chapterPosOverride: Int = -1,
        restoreTimeMinute: Int? = null,
        restoreStopAfterChapter: Boolean? = null,
    ) {
        val intent = Intent(context, targetClass)
        intent.action = IntentAction.play
        intent.putExtra("play", play)
        intent.putExtra("pageIndex", pageIndex)
        intent.putExtra("startPos", startPos)
        if (chapterPosOverride >= 0) {
            intent.putExtra(BaseReadAloudService.EXTRA_CHAPTER_POS, chapterPosOverride)
        }
        if (restoreTimeMinute != null) {
            intent.putExtra(BaseReadAloudService.EXTRA_TIME_MINUTE, restoreTimeMinute)
        }
        if (restoreStopAfterChapter != null) {
            intent.putExtra(BaseReadAloudService.EXTRA_STOP_AFTER_CHAPTER, restoreStopAfterChapter)
        }
        LogUtils.d("ReadAloud", intent.toString())
        try {
            context.startForegroundServiceCompat(intent)
        } catch (e: Exception) {
            val msg = "启动朗读服务出错\n${e.localizedMessage}"
            AppLog.put(msg, e)
            context.toastOnUi(msg)
        }
    }

    private suspend fun awaitShutdown(context: Context, targetClass: Class<*>): Boolean {
        if (!BaseReadAloudService.isRun) return true
        val latch = CompletableDeferred<Unit>()
        pendingShutdown = latch
        try {
            stopServiceClass(context, targetClass)
            if (!BaseReadAloudService.isRun) return true
            withTimeoutOrNull(1500L) { latch.await() }
            return !BaseReadAloudService.isRun
        } finally {
            if (pendingShutdown === latch) {
                pendingShutdown = null
            }
        }
    }

    @JvmOverloads
    fun upReadAloudClass(forceReload: Boolean = false) {
        val myGen = transitionGen.incrementAndGet()
        Coroutine.async {
            engineSwitchMutex.withLock {
                if (transitionGen.get() != myGen) return@withLock
                val snapshot = withContext(Main) {
                    val curBook = ReadBook.book
                    val curBookUrl = curBook?.bookUrl
                    val curChapterIndex = ReadBook.durChapterIndex
                    if (BaseReadAloudService.isRun) {
                        val wasPlaying = BaseReadAloudService.isPlay()
                        desiredPlayState = wasPlaying
                        val session = PendingSession(
                            pageIdx = ReadBook.durPageIndex,
                            cursor = BaseReadAloudService.currentDisplayCursor.takeIf { it >= 0 },
                            timeMinute = BaseReadAloudService.timeMinute,
                            stopAfterChapter = BaseReadAloudService.stopAfterChapter,
                            prevClass = activeServiceClass ?: aloudClass,
                            prevCanonicalId = activeCanonicalId,
                            bookUrl = curBookUrl,
                            chapterIndex = curChapterIndex,
                        )
                        synchronized(pendingLock) {
                            pendingRestartSession = session
                        }
                        Triple(true, wasPlaying, session)
                    } else {
                        val inherited = synchronized(pendingLock) {
                            pendingRestartSession?.takeIf {
                                it.bookUrl == curBookUrl && it.chapterIndex == curChapterIndex
                            }
                        }
                        if (inherited != null) {
                            Triple(true, desiredPlayState ?: false, inherited)
                        } else {
                            Triple(false, false, null)
                        }
                    }
                }
                val wasRunningOrPending = snapshot.first
                val snapshotWasPlaying = snapshot.second
                val session = snapshot.third
                val snapshotBook = withContext(Main) { ReadBook.book }
                val snapshotBookUrl = session?.bookUrl ?: snapshotBook?.bookUrl
                val snapshotChapterIndex = session?.chapterIndex ?: withContext(Main) { ReadBook.durChapterIndex }

                val resolved = resolveEffectiveEngine(snapshotBook)
                if (transitionGen.get() != myGen) return@withLock
                val nextClass = if (resolved.httpTts != null) {
                    HttpReadAloudService::class.java
                } else {
                    TTSReadAloudService::class.java
                }
                val nextCanonical = resolved.canonicalId
                val stillSameContext = withContext(Main) {
                    ReadBook.book?.bookUrl == snapshotBookUrl &&
                        ReadBook.durChapterIndex == snapshotChapterIndex
                }
                if (!stillSameContext || transitionGen.get() != myGen) return@withLock

                if (!wasRunningOrPending || session == null) {
                    withContext(Main) {
                        httpTTS = resolved.httpTts
                        aloudClass = nextClass
                        activeCanonicalId = nextCanonical
                        resolvedEngineSpec = resolved.rawSpec
                    }
                    return@withLock
                }
                val unchanged = !forceReload &&
                    BaseReadAloudService.isRun &&
                    session.prevClass == nextClass &&
                    session.prevCanonicalId == nextCanonical
                if (unchanged) {
                    synchronized(pendingLock) {
                        pendingRestartSession = null
                    }
                    return@withLock
                }

                if (BaseReadAloudService.isRun) {
                    val stopped = awaitShutdown(appCtx, session.prevClass)
                    if (!stopped || transitionGen.get() != myGen) return@withLock
                }

                withContext(Main) {
                    if (transitionGen.get() != myGen) return@withContext
                    if (ReadBook.book?.bookUrl != snapshotBookUrl ||
                        ReadBook.durChapterIndex != snapshotChapterIndex ||
                        ReadBook.curTextChapter?.isCompleted != true
                    ) {
                        synchronized(pendingLock) {
                            pendingRestartSession = null
                        }
                        return@withContext
                    }
                    val playToApply = desiredPlayState ?: snapshotWasPlaying
                    synchronized(pendingLock) {
                        pendingRestartSession = null
                    }
                    httpTTS = resolved.httpTts
                    aloudClass = nextClass
                    activeCanonicalId = nextCanonical
                    resolvedEngineSpec = resolved.rawSpec
                    startAloudIntent(
                        context = appCtx,
                        targetClass = nextClass,
                        play = playToApply,
                        pageIndex = session.pageIdx,
                        startPos = 0,
                        chapterPosOverride = session.cursor ?: -1,
                        restoreTimeMinute = session.timeMinute,
                        restoreStopAfterChapter = session.stopAfterChapter,
                    )
                }
            }
        }
    }

    fun play(
        context: Context,
        play: Boolean = true,
        pageIndex: Int = ReadBook.durPageIndex,
        startPos: Int = 0
    ) {
        val appContext = context.applicationContext ?: context
        val myGen = transitionGen.incrementAndGet()
        desiredPlayState = play
        synchronized(pendingLock) {
            pendingRestartSession = null
        }
        Coroutine.async {
            engineSwitchMutex.withLock {
                if (transitionGen.get() != myGen) return@withLock
                val snapshot = withContext(Main) {
                    val runningClass = activeServiceClass
                    val runningCanonical = activeCanonicalId
                    arrayOf<Any?>(ReadBook.book, ReadBook.durChapterIndex, runningClass, runningCanonical)
                }
                val targetBook = snapshot[0] as? Book
                val targetBookUrl = targetBook?.bookUrl
                val targetChapterIndex = snapshot[1] as Int
                val runningClass = snapshot[2] as? Class<*>
                val runningCanonical = snapshot[3] as? String
                val resolved = resolveEffectiveEngine(targetBook)
                if (transitionGen.get() != myGen) return@withLock
                val nextClass = if (resolved.httpTts != null) {
                    HttpReadAloudService::class.java
                } else {
                    TTSReadAloudService::class.java
                }
                if (BaseReadAloudService.isRun &&
                    runningClass != null &&
                    (runningClass != nextClass || runningCanonical != resolved.canonicalId)
                ) {
                    val stopped = awaitShutdown(appContext, runningClass)
                    if (!stopped || transitionGen.get() != myGen) return@withLock
                }
                withContext(Main) {
                    if (transitionGen.get() != myGen) return@withContext
                    if (ReadBook.book?.bookUrl != targetBookUrl ||
                        ReadBook.durChapterIndex != targetChapterIndex
                    ) {
                        return@withContext
                    }
                    val effectivePlay = desiredPlayState ?: play
                    httpTTS = resolved.httpTts
                    aloudClass = nextClass
                    activeCanonicalId = resolved.canonicalId
                    resolvedEngineSpec = resolved.rawSpec
                    startAloudIntent(appContext, nextClass, effectivePlay, pageIndex, startPos)
                }
            }
        }
    }

    private fun dispatchServiceAction(
        context: Context,
        action: String,
        config: (Intent.() -> Unit)? = null
    ) {
        val target = activeServiceClass ?: aloudClass
        val intent = Intent(context, target).apply {
            this.action = action
            config?.invoke(this)
        }
        runCatching {
            context.startForegroundServiceCompat(intent)
        }.recoverCatching {
            context.startService(intent)
        }.onFailure { e ->
            AppLog.put("发送朗读控制指令($action)失败\n${e.localizedMessage}", e)
        }
    }

    private fun stopServiceClass(context: Context, targetClass: Class<*>) {
        if (BaseReadAloudService.isRun) {
            val stopped = runCatching {
                context.stopService(Intent(context, targetClass))
            }.getOrElse { e ->
                AppLog.put("停止朗读服务出错\n${e.localizedMessage}", e)
                false
            }
            if (!stopped && BaseReadAloudService.isRun) {
                val otherAloudClass = if (targetClass == HttpReadAloudService::class.java) {
                    TTSReadAloudService::class.java
                } else {
                    HttpReadAloudService::class.java
                }
                runCatching {
                    context.stopService(Intent(context, otherAloudClass))
                }.onFailure { e ->
                    AppLog.put("停止朗读服务出错\n${e.localizedMessage}", e)
                }
            }
        }
    }

    fun pause(context: Context) {
        desiredPlayState = false
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.pause)
        }
    }

    fun resume(context: Context) {
        desiredPlayState = true
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.resume)
        }
    }

    fun stop(context: Context) {
        transitionGen.incrementAndGet()
        desiredPlayState = null
        synchronized(pendingLock) {
            pendingRestartSession = null
        }
        resolvedEngineSpec = null
        stopServiceClass(context, activeServiceClass ?: aloudClass)
    }

    fun prevParagraph(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.prevParagraph)
        }
    }

    fun nextParagraph(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.nextParagraph)
        }
    }

    fun upTtsSpeechRate(context: Context) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.upTtsSpeechRate)
        }
    }

    fun setTimer(context: Context, minute: Int) {
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, IntentAction.setTimer) {
                putExtra("minute", minute)
            }
        }
    }

    fun setStopAfterChapter(context: Context, enabled: Boolean) {
        BaseReadAloudService.stopAfterChapter = enabled
        if (BaseReadAloudService.isRun) {
            dispatchServiceAction(context, BaseReadAloudService.ACTION_STOP_AFTER_CHAPTER) {
                putExtra("stopAfterChapter", enabled)
            }
        }
    }

}
