@file:Suppress("DEPRECATION")

package io.legado.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.annotation.CallSuper
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import io.legado.app.R
import io.legado.app.base.BaseService
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.constant.NotificationId
import io.legado.app.constant.PreferKey
import io.legado.app.constant.Status
import io.legado.app.help.MediaHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.glide.ImageLoader
import io.legado.app.lib.permission.Permissions
import io.legado.app.lib.permission.PermissionsCompat
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.receiver.MediaButtonReceiver
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.entities.ReadAloudSegment
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.entities.areReadAloudSegmentsCompatible
import io.legado.app.utils.LogUtils
import io.legado.app.utils.activityPendingIntent
import io.legado.app.utils.broadcastPendingIntent
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.observeEvent
import io.legado.app.utils.observeSharedPreferences
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import splitties.systemservices.audioManager
import splitties.systemservices.notificationManager
import splitties.systemservices.powerManager
import splitties.systemservices.telephonyManager
import splitties.systemservices.wifiManager
import java.util.concurrent.atomic.AtomicLong

/**
 * 朗读服务
 */
abstract class BaseReadAloudService : BaseService(),
    AudioManager.OnAudioFocusChangeListener {

    companion object {
        @JvmStatic
        @Volatile
        var isRun = false
            private set

        @JvmStatic
        @Volatile
        var pause = true
            private set

        @JvmStatic
        @Volatile
        var timeMinute: Int = 0
            private set

        @JvmStatic
        @Volatile
        var stopAfterChapter: Boolean = false

        @JvmStatic
        @Volatile
        var currentDisplayCursor: Int = -1
            internal set

        const val ACTION_STOP_AFTER_CHAPTER = "stopAfterChapter"
        const val EXTRA_CHAPTER_POS = "chapterPos"
        const val EXTRA_TIME_MINUTE = "restoreTimeMinute"
        const val EXTRA_STOP_AFTER_CHAPTER = "restoreStopAfterChapter"

        fun isPlay(): Boolean {
            return isRun && !pause
        }

        private const val TAG = "BaseReadAloudService"

    }

    private val useWakeLock = appCtx.getPrefBoolean(PreferKey.readAloudWakeLock, false)
    private val wakeLock by lazy {
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "readr:ReadAloudService")
            .apply {
                this.setReferenceCounted(false)
            }
    }
    private val wifiLock by lazy {
        @Suppress("DEPRECATION")
        wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "readr:ReadAloudService")
            ?.apply {
                setReferenceCounted(false)
            }
    }
    private val mFocusRequest: AudioFocusRequestCompat by lazy {
        MediaHelp.buildAudioFocusRequestCompat(this, AudioAttributesCompat.CONTENT_TYPE_SPEECH)
    }
    private val mediaSessionCompat: MediaSessionCompat by lazy {
        MediaSessionCompat(this, "readAloud")
    }
    private val phoneStateListener by lazy {
        ReadAloudPhoneStateListener()
    }
    internal var contentList = emptyList<String>()
    internal var speakContentList = emptyList<String>()
    internal var contentSpeakToDisplayMaps = emptyList<IntArray>()
    internal var contentDisplayToSpeakMaps = emptyList<IntArray>()
    internal var contentShouldSpeak = emptyList<Boolean>()
    internal var contentSpeakRoles = emptyList<Byte>()
    internal var nowSpeak: Int = 0
    internal var readAloudNumber: Int = 0
    internal var textChapter: TextChapter? = null
    internal var pageIndex = 0
    private var needResumeOnAudioFocusGain = false
    private var needResumeOnCallStateIdle = false
    private var registeredPhoneStateListener = false
    private var dsJob: Job? = null
    private var newReadAloudJob: Coroutine<*>? = null
    private var relayoutCheckJob: Job? = null
    private var upNotificationJob: Coroutine<*>? = null
    private var cover: Bitmap =
        BitmapFactory.decodeResource(appCtx.resources, R.drawable.icon_read_book)
    var pageChanged = false
    private var toLast = false
    var paragraphStartPos = 0
    var readAloudByPage = false
        private set
    private var waitNewReadAloud = true
    private var playCommandSeq = 0L
    protected val playbackGeneration = AtomicLong(0)

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY == intent.action) {
                pauseReadAloud()
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        isRun = true
        pause = true
        currentDisplayCursor = -1
        ReadAloud.onServiceCreated(javaClass)
        observeLiveBus()
        initMediaSession()
        initBroadcastReceiver()
        initPhoneStateListener()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
        setTimer(AppConfig.ttsTimer)
        if (AppConfig.ttsTimer > 0) {
            toastOnUi("朗读定时 ${AppConfig.ttsTimer} 分钟")
        }
        execute {
            ImageLoader
                .loadBitmap(this@BaseReadAloudService, ReadBook.book?.getDisplayCover())
                .submit()
                .get()
        }.onSuccess {
            if (it.width > 16 && it.height > 16) {
                cover = it
                upReadAloudNotification()
            }
        }
    }

    fun observeLiveBus() {
        observeEvent<TextChapter>(EventBus.READ_ALOUD_RELAYOUT) { updatedChapter ->
            lifecycleScope.launch(Main) {
                onTextChapterRelayout(updatedChapter)
            }
        }
        observeSharedPreferences { _, key ->
            when (key) {
                PreferKey.ignoreAudioFocus,
                PreferKey.pauseReadAloudWhilePhoneCalls -> {
                    initPhoneStateListener()
                }

                PreferKey.readAloudByPage -> {
                    reloadForPageModeChange()
                }

                PreferKey.streamReadAloudAudio -> {
                    onStreamModeChanged()
                }
            }
        }
    }

    protected open fun onStreamModeChanged() {}

    protected open fun onTextChapterRelayout(updatedChapter: TextChapter) {
        if (updatedChapter !== ReadBook.curTextChapter) return
        relayoutCheckJob?.cancel()
        val cur = textChapter
        if (
            waitNewReadAloud ||
            cur == null ||
            cur.chapter.url != updatedChapter.chapter.url ||
            cur.chapter.index != updatedChapter.chapter.index
        ) {
            ReadBook.readAloud(!pause)
            return
        }
        if (readAloudByPage) {
            if (cur !== updatedChapter) reloadForPageModeChange()
            return
        }
        relayoutCheckJob = lifecycleScope.launch(Main) {
            val compatible = withContext(Dispatchers.Default) {
                val oldSegments = cur.getNeedReadAloudSegments(0, false, 0)
                ensureActive()
                val updatedSegments = updatedChapter.getNeedReadAloudSegments(0, false, 0)
                areReadAloudSegmentsCompatible(oldSegments, updatedSegments)
            }
            if (updatedChapter !== ReadBook.curTextChapter || waitNewReadAloud) return@launch
            if (!compatible) {
                ReadBook.readAloud(!pause)
                return@launch
            }
            if (textChapter !== cur || readAloudByPage) return@launch
            textChapter = updatedChapter
            val cursor = currentDisplayCursor.takeIf { it >= 0 } ?: readAloudNumber
            pageIndex = updatedChapter.getPageIndexByCharIndex(cursor).coerceAtLeast(0)
            if (!pause) upTtsProgress(cursor)
        }
    }

    private fun reloadForPageModeChange() {
        val chapter = ReadBook.curTextChapter ?: return
        val cursor = currentDisplayCursor.takeIf { it >= 0 } ?: readAloudNumber
        val curIdx = chapter.getPageIndexByCharIndex(cursor).coerceAtLeast(0)
        newReadAloud(!pause, curIdx, 0, cursor)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (useWakeLock) {
            wakeLock.release()
            wifiLock?.release()
        }
        isRun = false
        pause = true
        stopAfterChapter = false
        currentDisplayCursor = -1
        relayoutCheckJob?.cancel()
        newReadAloudJob?.cancel()
        abandonFocus()
        unregisterReceiver(broadcastReceiver)
        postEvent(EventBus.ALOUD_STATE, Status.STOP)
        notificationManager.cancel(NotificationId.ReadAloudService)
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_STOPPED)
        mediaSessionCompat.release()
        ReadBook.uploadProgress()
        unregisterPhoneStateListener(phoneStateListener)
        ReadAloud.onServiceDestroyed(javaClass)
        upNotificationJob?.invokeOnCompletion {
            notificationManager.cancel(NotificationId.ReadAloudService)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            IntentAction.play -> {
                playCommandSeq++
                val wantPlay = intent.getBooleanExtra("play", true)
                pause = !wantPlay
                if (!wantPlay) {
                    upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
                }
                if (intent.hasExtra(EXTRA_TIME_MINUTE)) {
                    setTimer(intent.getIntExtra(EXTRA_TIME_MINUTE, 0))
                }
                if (intent.hasExtra(EXTRA_STOP_AFTER_CHAPTER)) {
                    applyStopAfterChapter(intent.getBooleanExtra(EXTRA_STOP_AFTER_CHAPTER, false))
                }
                val chapterPosOverride = if (intent.hasExtra(EXTRA_CHAPTER_POS)) {
                    intent.getIntExtra(EXTRA_CHAPTER_POS, -1)
                } else {
                    -1
                }
                newReadAloud(
                    wantPlay,
                    intent.getIntExtra("pageIndex", ReadBook.durPageIndex),
                    intent.getIntExtra("startPos", 0),
                    chapterPosOverride
                )
            }

            IntentAction.pause -> pauseReadAloud()
            IntentAction.resume -> resumeReadAloud()
            IntentAction.upTtsSpeechRate -> upSpeechRate(true)
            IntentAction.prevParagraph -> prevP()
            IntentAction.nextParagraph -> nextP()
            IntentAction.prev -> prevChapter()
            IntentAction.next -> nextChapter()
            IntentAction.addTimer -> addTimer()
            IntentAction.setTimer -> setTimer(intent.getIntExtra("minute", 0))
            ACTION_STOP_AFTER_CHAPTER -> applyStopAfterChapter(
                intent.getBooleanExtra("stopAfterChapter", !stopAfterChapter)
            )
            IntentAction.stop -> stopSelf()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun newReadAloud(
        play: Boolean,
        pageIndex: Int,
        startPos: Int,
        chapterPosOverride: Int = -1
    ) {
        playbackGeneration.incrementAndGet()
        relayoutCheckJob?.cancel()
        newReadAloudJob?.cancel()
        val goToLast = toLast
        val seqAtLaunch = playCommandSeq
        newReadAloudJob = execute(executeContext = IO) {
            ensureActive()
            val chapter = ReadBook.curTextChapter ?: return@execute
            if (!chapter.isCompleted) {
                return@execute
            }
            val byPage = getPrefBoolean(PreferKey.readAloudByPage)
            val readAloudSegments = chapter.getNeedReadAloudSegments(0, byPage, 0)
            val segParagraphs = chapter.getParagraphs(byPage)
            if (readAloudSegments.isEmpty() || segParagraphs.isEmpty() || chapter.pageSize == 0) {
                return@execute
            }
            val localContentList = readAloudSegments.map(ReadAloudSegment::displayText)
            val localSpeakContentList = readAloudSegments.map(ReadAloudSegment::speakText)
            val localSpeakToDisplayMaps = readAloudSegments.map(ReadAloudSegment::speakToDisplayMap)
            val localDisplayToSpeakMaps = readAloudSegments.map(ReadAloudSegment::displayToSpeakMap)
            val localShouldSpeak = readAloudSegments.map(ReadAloudSegment::shouldSpeak)
            val localSpeakRoles = readAloudSegments.map(ReadAloudSegment::speakRole)

            val maxIndex = (localContentList.lastIndex).coerceAtLeast(0)
            var resolvedPageIndex = pageIndex
            var localReadAloudNumber: Int
            var pos: Int
            var localNowSpeak: Int

            if (chapterPosOverride >= 0 && !goToLast) {
                val chapterMaxPos = (segParagraphs.last().chapterIndices.last - 1).coerceAtLeast(0)
                val clampedCursor = chapterPosOverride.coerceIn(0, chapterMaxPos)
                localNowSpeak = segParagraphs.indexOfLast { it.chapterPosition <= clampedCursor }
                    .coerceIn(0, maxIndex)
                val segStart = segParagraphs[localNowSpeak].chapterPosition
                val segLen = localContentList.getOrNull(localNowSpeak)?.length ?: 0
                pos = (clampedCursor - segStart).coerceIn(0, (segLen - 1).coerceAtLeast(0))
                localReadAloudNumber = segStart + pos
                resolvedPageIndex = chapter.getPageIndexByCharIndex(localReadAloudNumber).coerceAtLeast(0)
            } else {
                localReadAloudNumber = chapter.getReadLength(pageIndex) + startPos
                pos = startPos
                val page = chapter.getPage(pageIndex) ?: return@execute
                if (pos > 0) {
                    for (paragraph in page.paragraphs) {
                        val tmp = pos - paragraph.length - 1
                        if (tmp < 0) break
                        pos = tmp
                    }
                }
                localNowSpeak = (chapter.getParagraphNum(localReadAloudNumber + 1, byPage) - 1)
                    .coerceIn(0, maxIndex)
                if (!byPage && startPos == 0 && !goToLast) {
                    chapter.paragraphs.getOrNull(localNowSpeak)?.let { paragraph ->
                        pos = (page.chapterPosition - paragraph.chapterPosition).coerceAtLeast(0)
                    }
                }
                if (goToLast) {
                    localReadAloudNumber = chapter.getLastParagraphPosition()
                    localNowSpeak = maxIndex
                    if (page.paragraphs.size == 1) {
                        chapter.paragraphs.getOrNull(localNowSpeak)?.let { paragraph ->
                            pos = (page.chapterPosition - paragraph.chapterPosition).coerceAtLeast(0)
                        }
                    }
                }
            }
            if (goToLast && !localShouldSpeak[localNowSpeak]) {
                localNowSpeak = localShouldSpeak.lastIndexOf(true).coerceAtLeast(0)
                localReadAloudNumber = segParagraphs[localNowSpeak].chapterPosition
                pos = 0
            }
            while (localNowSpeak <= maxIndex && !localShouldSpeak.getOrElse(localNowSpeak) { true }) {
                localReadAloudNumber += localContentList[localNowSpeak].length + 1 - pos
                if (byPage && !segParagraphs[localNowSpeak].isParagraphEnd) localReadAloudNumber--
                localNowSpeak++
                pos = 0
            }
            ensureActive()
            withContext(Main) {
                ensureActive()
                if (goToLast) {
                    toLast = false
                }
                this@BaseReadAloudService.pageIndex = resolvedPageIndex
                textChapter = chapter
                readAloudByPage = byPage
                contentList = localContentList
                speakContentList = localSpeakContentList
                contentSpeakToDisplayMaps = localSpeakToDisplayMaps
                contentDisplayToSpeakMaps = localDisplayToSpeakMaps
                contentShouldSpeak = localShouldSpeak
                contentSpeakRoles = localSpeakRoles
                nowSpeak = localNowSpeak
                readAloudNumber = localReadAloudNumber
                paragraphStartPos = pos
                currentDisplayCursor = localReadAloudNumber
                waitNewReadAloud = false
                val shouldPlayNow = if (playCommandSeq == seqAtLaunch) play else !pause
                if (shouldPlayNow) {
                    if (nowSpeak > maxIndex) {
                        nextChapter(autoAdvance = true)
                        return@withContext
                    }
                    syncParagraphPage(manual = false)
                    play()
                } else {
                    pause = true
                    pageChanged = true
                    upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
                    postEvent(EventBus.ALOUD_STATE, Status.PAUSE)
                }
            }
        }.onError {
            AppLog.put("启动朗读出错\n${it.localizedMessage}", it, true)
        }
    }

    @SuppressLint("WakelockTimeout")
    open fun play() {
        playbackGeneration.incrementAndGet()
        if (useWakeLock) {
            wakeLock.acquire()
            wifiLock?.acquire()
        }
        isRun = true
        pause = false
        needResumeOnAudioFocusGain = false
        needResumeOnCallStateIdle = false
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
        postEvent(EventBus.ALOUD_STATE, Status.PLAY)
    }

    abstract fun playStop()

    @CallSuper
    open fun pauseReadAloud(abandonFocus: Boolean = true) {
        playbackGeneration.incrementAndGet()
        playCommandSeq++
        if (useWakeLock) {
            wakeLock.release()
            wifiLock?.release()
        }
        pause = true
        ReadAloud.onServicePauseStateChanged(true)
        if (abandonFocus) {
            abandonFocus()
        }
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
        postEvent(EventBus.ALOUD_STATE, Status.PAUSE)
        ReadBook.uploadProgress()
        doDs()
    }

    @SuppressLint("WakelockTimeout")
    @CallSuper
    open fun resumeReadAloud() {
        playCommandSeq++
        resumeReadAloudInternal()
    }

    private fun resumeReadAloudInternal() {
        pause = false
        ReadAloud.onServicePauseStateChanged(false)
        needResumeOnAudioFocusGain = false
        needResumeOnCallStateIdle = false
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
        postEvent(EventBus.ALOUD_STATE, Status.PLAY)
    }

    abstract fun upSpeechRate(reset: Boolean = false)

    internal fun getSpeakText(index: Int): String {
        return speakContentList.getOrElse(index) { contentList.getOrElse(index) { "" } }
    }

    internal fun mapSpeakOffset(index: Int, offset: Int): Int {
        val map = contentSpeakToDisplayMaps.getOrNull(index) ?: return offset
        return map[offset.coerceIn(0, map.lastIndex)]
    }

    internal fun mapDisplayOffset(index: Int, offset: Int): Int {
        val map = contentDisplayToSpeakMaps.getOrNull(index) ?: return offset
        return map[offset.coerceIn(0, map.lastIndex)]
    }

    fun upTtsProgress(progress: Int) {
        postEvent(EventBus.TTS_PROGRESS, progress)
    }

    /**
     * Advances [readAloudNumber] and [nowSpeak] past the current paragraph, compensating for
     * page-split paragraphs (where [readAloudByPage] splits a single paragraph without a newline).
     * Returns true if another paragraph remains in [contentList].
     */
    protected fun advanceParagraphPos(): Boolean {
        if (nowSpeak !in contentList.indices) return false
        do {
            readAloudNumber += contentList[nowSpeak].length + 1 - paragraphStartPos
            paragraphStartPos = 0
            if (readAloudByPage && textChapter?.getParagraphs(true)?.getOrNull(nowSpeak)?.isParagraphEnd == false) {
                readAloudNumber--
            }
            nowSpeak++
        } while (nowSpeak < contentList.size && !contentShouldSpeak.getOrElse(nowSpeak) { true })
        currentDisplayCursor = readAloudNumber.coerceAtLeast(0)
        return nowSpeak < contentList.size
    }

    protected fun syncParagraphPage(manual: Boolean) {
        val chapter = textChapter ?: return
        while (pageIndex > 0 && readAloudNumber < chapter.getReadLength(pageIndex)) {
            pageIndex--
            ReadBook.moveToPrevPage(manual)
        }
        while (pageIndex + 1 < chapter.pageSize && readAloudNumber >= chapter.getReadLength(pageIndex + 1)) {
            pageIndex++
            ReadBook.moveToNextPage(manual)
        }
    }

    private fun prevP() {
        if (waitNewReadAloud) {
            return
        }
        val previous = (nowSpeak - 1 downTo 0).firstOrNull { contentShouldSpeak.getOrElse(it) { true } }
        if (previous != null) {
            val paragraph = textChapter?.getParagraphs(readAloudByPage)?.get(previous) ?: return
            playStop()
            nowSpeak = previous
            paragraphStartPos = 0
            readAloudNumber = paragraph.chapterPosition
            syncParagraphPage(manual = true)
            currentDisplayCursor = readAloudNumber.coerceAtLeast(0)
            upTtsProgress(readAloudNumber + 1)
            play()
        } else {
            toLast = true
            waitNewReadAloud = true
            ReadBook.moveToPrevChapter(true)
        }
    }

    private fun nextP() {
        if (waitNewReadAloud) {
            return
        }
        playStop()
        if (advanceParagraphPos()) {
            syncParagraphPage(manual = true)
            upTtsProgress(readAloudNumber + 1)
            play()
        } else {
            waitNewReadAloud = true
            nextChapter()
        }
    }

    private fun setTimer(minute: Int) {
        timeMinute = minute
        doDs()
    }

    private fun applyStopAfterChapter(enabled: Boolean) {
        stopAfterChapter = enabled
        postEvent(EventBus.READ_ALOUD_DS, timeMinute)
        upReadAloudNotification()
    }

    private fun addTimer() {
        if (timeMinute == 180) {
            timeMinute = 0
        } else {
            timeMinute += 10
            if (timeMinute > 180) timeMinute = 180
        }
        doDs()
    }

    /**
     * 定时
     */
    @Synchronized
    private fun doDs() {
        postEvent(EventBus.READ_ALOUD_DS, timeMinute)
        upReadAloudNotification()
        dsJob?.cancel()
        dsJob = lifecycleScope.launch {
            while (isActive) {
                delay(60000)
                if (!pause) {
                    if (timeMinute >= 0) {
                        timeMinute--
                    }
                    if (timeMinute == 0) {
                        ReadAloud.stop(this@BaseReadAloudService)
                        postEvent(EventBus.READ_ALOUD_DS, timeMinute)
                        break
                    }
                }
                postEvent(EventBus.READ_ALOUD_DS, timeMinute)
                upReadAloudNotification()
            }
        }
    }

    /**
     * 请求音频焦点
     * @return 音频焦点
     */
    fun requestFocus(): Boolean {
        if (AppConfig.ignoreAudioFocus) {
            return true
        }
        val requestFocus = MediaHelp.requestFocus(mFocusRequest)
        if (!requestFocus) {
            pauseReadAloud(false)
            toastOnUi("未获取到音频焦点")
        }
        return requestFocus
    }

    /**
     * 放弃音频焦点
     */
    private fun abandonFocus() {
        AudioManagerCompat.abandonAudioFocusRequest(audioManager, mFocusRequest)
    }

    /**
     * 更新媒体状态
     */
    private fun upMediaSessionPlaybackState(state: Int) {
        mediaSessionCompat.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(MediaHelp.MEDIA_SESSION_ACTIONS)
                .setState(state, nowSpeak.toLong(), 1f)
                // 为系统媒体控件添加定时按钮
                .addCustomAction(
                    PlaybackStateCompat.CustomAction.Builder(
                        "ACTION_ADD_TIMER",
                        getString(R.string.set_timer),
                        R.drawable.ic_time_add_24dp
                    ).build()
                )
                .build()
        )
    }

    /**
     * 初始化MediaSession, 注册多媒体按钮
     */
    @SuppressLint("UnspecifiedImmutableFlag")
    private fun initMediaSession() {
        if (getPrefBoolean("systemMediaControlCompatibilityChange")) {
            mediaSessionCompat.setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    resumeReadAloud()
                }

                override fun onPause() {
                    pauseReadAloud()
                }

                override fun onSkipToNext() {
                    if (getPrefBoolean("mediaButtonPerNext", false)) {
                        nextChapter()
                    } else {
                        nextP()
                    }
                }

                override fun onSkipToPrevious() {
                    if (getPrefBoolean("mediaButtonPerNext", false)) {
                        prevChapter()
                    } else {
                        prevP()
                    }
                }

                override fun onStop() {
                    stopSelf()
                }

                override fun onCustomAction(action: String, extras: Bundle?) {
                    if (action == "ACTION_ADD_TIMER") addTimer()
                }

                override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                    return MediaButtonReceiver.handleIntent(
                        this@BaseReadAloudService, mediaButtonEvent
                    )
                }
            })
        } else {
            mediaSessionCompat.setCallback(object : MediaSessionCompat.Callback() {
                override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                    return MediaButtonReceiver.handleIntent(
                        this@BaseReadAloudService, mediaButtonEvent
                    )
                }
            })
        }
        mediaSessionCompat.setMediaButtonReceiver(
            broadcastPendingIntent<MediaButtonReceiver>(Intent.ACTION_MEDIA_BUTTON)
        )
        mediaSessionCompat.isActive = true
    }

    /**
     * 注册多媒体按钮监听
     */
    private fun initBroadcastReceiver() {
        val intentFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        registerReceiver(broadcastReceiver, intentFilter)
    }

    /**
     * 音频焦点变化
     */
    override fun onAudioFocusChange(focusChange: Int) {
        if (AppConfig.ignoreAudioFocus) {
            AppLog.put("忽略音频焦点处理(TTS)")
            return
        }
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (needResumeOnAudioFocusGain) {
                    AppLog.put("音频焦点获得,继续朗读")
                    resumeReadAloud()
                } else {
                    AppLog.put("音频焦点获得")
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                AppLog.put("音频焦点丢失,暂停朗读")
                pauseReadAloud()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                AppLog.put("音频焦点暂时丢失并会很快再次获得,暂停朗读")
                if (!pause) {
                    needResumeOnAudioFocusGain = true
                    pauseReadAloud(false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // 短暂丢失焦点，这种情况是被其他应用申请了短暂的焦点希望其他声音能压低音量（或者关闭声音）凸显这个声音（比如短信提示音），
                AppLog.put("音频焦点短暂丢失,不做处理")
            }
        }
    }

    private fun upReadAloudNotification() {
        upNotificationJob = execute {
            try {
                val notification = createNotification()
                notificationManager.notify(NotificationId.ReadAloudService, notification.build())
            } catch (e: Exception) {
                AppLog.put("创建朗读通知出错,${e.localizedMessage}", e, true)
            }
        }
    }

    private fun choiceMediaStyle(): androidx.media.app.NotificationCompat.MediaStyle {
        val mediaStyle = androidx.media.app.NotificationCompat.MediaStyle()
            .setShowActionsInCompactView(1, 2, 4)
        if (getPrefBoolean("systemMediaControlCompatibilityChange")) {
            //fix #4090 android 14 can not show play control in lock screen
            mediaStyle.setMediaSession(mediaSessionCompat.sessionToken)
        }
        return mediaStyle
    }

    private fun createNotification(): NotificationCompat.Builder {
        var nTitle: String = when {
            pause -> getString(R.string.read_aloud_pause)
            timeMinute > 0 -> getString(
                R.string.read_aloud_timer,
                timeMinute
            )
            stopAfterChapter -> "读完本章停止"

            else -> getString(R.string.read_aloud_t)
        }
        nTitle += ": ${ReadBook.book?.name}"
        var nSubtitle = ReadBook.curTextChapter?.title
        if (nSubtitle.isNullOrBlank())
            nSubtitle = getString(R.string.read_aloud_s)
        val builder = NotificationCompat
            .Builder(this, AppConst.channelIdReadAloud)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setSmallIcon(R.drawable.ic_volume_up)
            .setSubText(getString(R.string.read_aloud))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(nTitle)
            .setContentText(nSubtitle)
            .setContentIntent(
                activityPendingIntent<ReadBookActivity>("activity")
            )
            .setVibrate(null)
            .setSound(null)
            .setLights(0, 0, 0)
        builder.setLargeIcon(cover)
        // 按钮定义：上一章、播放、停止、下一章、定时
        builder.addAction(
            R.drawable.ic_skip_previous,
            getString(R.string.previous_chapter),
            aloudServicePendingIntent(IntentAction.prev)
        )
        if (pause) {
            builder.addAction(
                R.drawable.ic_play_24dp,
                getString(R.string.resume),
                aloudServicePendingIntent(IntentAction.resume)
            )
        } else {
            builder.addAction(
                R.drawable.ic_pause_24dp,
                getString(R.string.pause),
                aloudServicePendingIntent(IntentAction.pause)
            )
        }
        builder.addAction(
            R.drawable.ic_stop_black_24dp,
            getString(R.string.stop),
            aloudServicePendingIntent(IntentAction.stop)
        )
        builder.addAction(
            R.drawable.ic_skip_next,
            getString(R.string.next_chapter),
            aloudServicePendingIntent(IntentAction.next)
        )
        builder.addAction(
            R.drawable.ic_time_add_24dp,
            getString(R.string.set_timer),
            aloudServicePendingIntent(IntentAction.addTimer)
        )
        builder.setStyle(choiceMediaStyle())
        return builder
    }

    /**
     * 更新通知
     */
    override fun startForegroundNotification() {
        execute {
            try {
                val notification = createNotification()
                startForeground(NotificationId.ReadAloudService, notification.build())
            } catch (e: Exception) {
                AppLog.put("创建朗读通知出错,${e.localizedMessage}", e, true)
                //创建通知出错不结束服务就会崩溃,服务必须绑定通知
                stopSelf()
            }
        }
    }

    abstract fun aloudServicePendingIntent(actionStr: String): PendingIntent?

    open fun prevChapter() {
        toLast = false
        resumeReadAloudInternal()
        ReadBook.moveToPrevChapter(true, toLast = false)
    }

    open fun nextChapter(autoAdvance: Boolean = false) {
        ReadBook.upReadTime()
        if (autoAdvance && stopAfterChapter) {
            stopAfterChapter = false
            postEvent(EventBus.READ_ALOUD_DS, timeMinute)
            toastOnUi("本章朗读结束，已停止朗读")
            pauseReadAloud()
            return
        }
        AppLog.putDebug("${ReadBook.curTextChapter?.chapter?.title} 朗读结束跳转下一章并朗读")
        resumeReadAloudInternal()
        if (!ReadBook.moveToNextChapter(true, manual = !autoAdvance)) {
            stopSelf()
        }
    }

    private fun initPhoneStateListener() {
        val needRegister = AppConfig.ignoreAudioFocus && AppConfig.pauseReadAloudWhilePhoneCalls
        if (needRegister && registeredPhoneStateListener) {
            return
        }
        if (needRegister) {
            registerPhoneStateListener(phoneStateListener)
        } else {
            unregisterPhoneStateListener(phoneStateListener)
        }
    }

    private fun unregisterPhoneStateListener(l: PhoneStateListener) {
        if (registeredPhoneStateListener) {
            withReadPhoneStatePermission {
                telephonyManager.listen(l, PhoneStateListener.LISTEN_NONE)
                registeredPhoneStateListener = false
            }
        }
    }

    private fun registerPhoneStateListener(l: PhoneStateListener) {
        withReadPhoneStatePermission {
            telephonyManager.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
            registeredPhoneStateListener = true
        }
    }

    private fun withReadPhoneStatePermission(block: () -> Unit) {
        try {
            block.invoke()
        } catch (_: SecurityException) {
            PermissionsCompat.Builder()
                .addPermissions(Permissions.READ_PHONE_STATE)
                .rationale(R.string.read_aloud_read_phone_state_permission_rationale)
                .onGranted {
                    try {
                        block.invoke()
                    } catch (_: SecurityException) {
                        LogUtils.d(TAG, "Grant read phone state permission fail.")
                    }
                }
                .request()
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    inner class ReadAloudPhoneStateListener : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, phoneNumber: String?) {
            super.onCallStateChanged(state, phoneNumber)
            when (state) {
                TelephonyManager.CALL_STATE_IDLE -> {
                    if (needResumeOnCallStateIdle) {
                        AppLog.put("来电结束,继续朗读")
                        resumeReadAloud()
                    } else {
                        AppLog.put("来电结束")
                    }
                }

                TelephonyManager.CALL_STATE_RINGING -> {
                    if (!pause) {
                        AppLog.put("来电响铃,暂停朗读")
                        needResumeOnCallStateIdle = true
                        pauseReadAloud()
                    } else {
                        AppLog.put("来电响铃")
                    }
                }

                TelephonyManager.CALL_STATE_OFFHOOK -> {
                    AppLog.put("来电接听,不做处理")
                }
            }
        }
    }

}
