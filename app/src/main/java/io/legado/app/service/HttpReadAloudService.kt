package io.legado.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.net.Uri
import android.os.Looper
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.script.ScriptException
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.exoplayer.InputStreamDataSource
import io.legado.app.help.http.okHttpClient
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.utils.FileUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import org.mozilla.javascript.WrappedException
import splitties.init.appCtx
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

/**
 * 在线朗读
 */
@SuppressLint("UnsafeOptInUsageError")
class HttpReadAloudService : BaseReadAloudService(),
    Player.Listener {

    companion object {
        private const val SILENT_FALLBACK_NAME = "silent_fallback.mp3"
        private const val MAX_TTS_DISK_CACHE_BYTES = 64L * 1024 * 1024
    }

    private class StreamCancelledException(cause: Throwable? = null) :
        IOException("Stream cancelled", cause)

    private data class ParagraphAudio(
        val paragraphIndex: Int,
        val files: List<File>,
        val isSilentFallback: Boolean
    )

    private val exoPlayer: ExoPlayer by lazy {
        ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER)
                    .build(),
                false
            )
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        30_000,
                        60_000,
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                    )
                    .setTargetBufferBytes(16 * 1024 * 1024)
                    .build()
            )
            .build()
    }
    private val ttsFolderPath: String by lazy {
        cacheDir.absolutePath + File.separator + "httpTTS" + File.separator
    }
    private val cache by lazy {
        SimpleCache(
            File(cacheDir, "httpTTS_cache"),
            LeastRecentlyUsedCacheEvictor(128 * 1024 * 1024),
            StandaloneDatabaseProvider(appCtx)
        )
    }
    private val cacheDataSinkFactory by lazy {
        CacheDataSink.Factory()
            .setCache(cache)
    }
    private val loadErrorHandlingPolicy by lazy {
        CustomLoadErrorHandlingPolicy()
    }
    private var speechRate: Int = AppConfig.speechRatePlay + 5
    private var downloadTask: Coroutine<*>? = null
    @Volatile
    private var streamPlaybackJob: CompletableJob? = null
    private val playGeneration = AtomicLong(0)
    private var playIndexJob: Job? = null
    private val downloadErrorNo = AtomicInteger(0)
    private var playErrorNo = 0
    private val downloadTaskActiveLock = Mutex()
    private val cacheCleanupLock = Any()
    private val loadingState = MutableStateFlow(false)
    private val paragraphCacheMap = ConcurrentHashMap<String, List<String>>()

    override fun onCreate() {
        super.onCreate()
        exoPlayer.addListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        playGeneration.incrementAndGet()
        playIndexJob?.cancel()
        exoPlayer.stop()
        cancelActiveDownload()
        exoPlayer.release()
        cache.release()
        Coroutine.async {
            removeCacheFile()
        }
    }

    private fun cancelActiveDownload() {
        downloadTask?.cancel()
        streamPlaybackJob?.cancel()
        streamPlaybackJob = null
    }

    override fun play() {
        pageChanged = false
        playGeneration.incrementAndGet()
        exoPlayer.stop()
        cancelActiveDownload()
        if (!requestFocus()) return
        if (contentList.isEmpty()) {
            AppLog.putDebug("朗读列表为空")
            ReadBook.readAloud()
        } else {
            super.play()
            Coroutine.async {
                removeCacheFile()
            }
            if (AppConfig.streamReadAloudAudio) {
                downloadAndPlayAudiosStream()
            } else {
                downloadAndPlayAudios()
            }
        }
    }

    override fun playStop() {
        playGeneration.incrementAndGet()
        exoPlayer.stop()
        cancelActiveDownload()
        playIndexJob?.cancel()
    }

    override fun nextChapter(autoAdvance: Boolean) {
        if (!(autoAdvance && stopAfterChapter)) {
            Coroutine.async {
                removeCacheFile()
            }
        }
        super.nextChapter(autoAdvance)
    }

    private fun updateNextPos() {
        if (!advanceParagraphPos()) {
            nextChapter(autoAdvance = true)
        }
    }

    private fun snapshotSpeakTextsFromCurrent(): Pair<Int, List<String>> {
        val startSpeak = nowSpeak
        val initialStartPos = paragraphStartPos
        val totalCount = contentList.size
        if (startSpeak < 0 || startSpeak >= totalCount) {
            return startSpeak to emptyList()
        }
        val texts = ArrayList<String>(totalCount - startSpeak)
        for (i in startSpeak until totalCount) {
            var speakText = getSpeakText(i)
            if (initialStartPos > 0 && i == startSpeak) {
                val speakStart = mapDisplayOffset(i, initialStartPos).coerceIn(0, speakText.length)
                speakText = speakText.substring(speakStart)
            }
            texts.add(speakText)
        }
        return startSpeak to texts
    }

    private fun resolveSynthesisConcurrency(httpTts: HttpTTS): Int {
        val rate = httpTts.concurrentRate?.trim().orEmpty()
        if (rate.isEmpty() || rate == "0") return 2
        val slash = rate.indexOf('/')
        if (slash > 0) {
            val count = rate.substring(0, slash).trim().toIntOrNull() ?: return 1
            return if (count >= 2) 2 else 1
        }
        return 1
    }

    private fun downloadAndPlayAudios() {
        val gen = playGeneration.incrementAndGet()
        exoPlayer.clearMediaItems()
        paragraphCacheMap.clear()
        cancelActiveDownload()
        val (startSpeak, paragraphSpeakTexts) = snapshotSpeakTextsFromCurrent()
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                ensureActive()
                if (gen != playGeneration.get()) return@withLock
                val httpTts = ReadAloud.httpTTS ?: throw NoStackTraceException("tts is null")
                val concurrency = resolveSynthesisConcurrency(httpTts)
                val semaphore = Semaphore(concurrency)
                val lookaheadWindow = if (concurrency > 1) 3 else 1
                try {
                    coroutineScope {
                        val pending = ArrayDeque<Deferred<ParagraphAudio>>()
                        var nextOffset = 0

                        fun fillWindow() {
                            while (nextOffset < paragraphSpeakTexts.size && pending.size < lookaheadWindow) {
                                val offset = nextOffset++
                                val paragraphIndex = startSpeak + offset
                                val speakText = paragraphSpeakTexts[offset]
                                val deferred = async(start = CoroutineStart.UNDISPATCHED) {
                                    synthesizeParagraphAudio(httpTts, paragraphIndex, speakText, semaphore)
                                }
                                pending.addLast(deferred)
                            }
                        }

                        fillWindow()
                        while (pending.isNotEmpty()) {
                            ensureActive()
                            if (gen != playGeneration.get()) return@coroutineScope
                            val audio = pending.removeFirst().await()
                            ensureActive()
                            if (gen != playGeneration.get()) return@coroutineScope
                            enqueueParagraphAudio(audio, gen)
                            fillWindow()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (gen == playGeneration.get()) {
                        pauseReadAloud()
                    }
                    return@withLock
                }
                if (gen == playGeneration.get()) {
                    preDownloadAudios(httpTts)
                }
            }
        }.onError {
            AppLog.put("朗读下载出错\n${it.localizedMessage}", it, true)
        }
    }

    private suspend fun synthesizeParagraphAudio(
        httpTts: HttpTTS,
        paragraphIndex: Int,
        speakText: String,
        semaphore: Semaphore
    ): ParagraphAudio {
        currentCoroutineContext().ensureActive()
        val requestText = speakText.replace(AppPattern.notReadAloudRegex, "")
        if (requestText.isEmpty()) {
            AppLog.put("阅读段落内容为空，使用无声音频代替。\n朗读文本：$speakText")
            return ParagraphAudio(
                paragraphIndex = paragraphIndex,
                files = listOf(getOrCreateSilentFallbackFile()),
                isSilentFallback = true
            )
        }
        val chunks = HttpTtsHelper.splitLongSpeakText(requestText)
        val chunkFiles = ArrayList<File>(chunks.size)
        for (chunk in chunks) {
            currentCoroutineContext().ensureActive()
            val chunkFileName = md5SpeakFileName(chunk, httpTts = httpTts)
            val cached = getExistingSpeakFile(chunkFileName)
            if (cached != null) {
                chunkFiles.add(cached)
                continue
            }
            val synthesizedFile = semaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val rechecked = getExistingSpeakFile(chunkFileName)
                if (rechecked != null) {
                    rechecked
                } else {
                    val inputStream = getSpeakStream(httpTts, chunk)
                    if (inputStream != null) {
                        createSpeakFile(chunkFileName, inputStream)
                        getSpeakFileAsMd5(chunkFileName)
                    } else {
                        getOrCreateSilentFallbackFile()
                    }
                }
            }
            chunkFiles.add(synthesizedFile)
        }
        val allSilent = chunkFiles.all { it.name == SILENT_FALLBACK_NAME }
        return ParagraphAudio(
            paragraphIndex = paragraphIndex,
            files = chunkFiles,
            isSilentFallback = allSilent
        )
    }

    private suspend fun enqueueParagraphAudio(audio: ParagraphAudio, gen: Long) {
        val chunkFiles = audio.files
        if (chunkFiles.isEmpty()) return
        if (chunkFiles.size == 1) {
            val file = chunkFiles[0]
            val mediaId = if (audio.isSilentFallback) {
                "silent_${audio.paragraphIndex}_${System.nanoTime()}"
            } else {
                file.nameWithoutExtension
            }
            if (!audio.isSilentFallback) {
                paragraphCacheMap[mediaId] = listOf(file.absolutePath)
            }
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(file))
                .setMediaId(mediaId)
                .build()
            withContext(Main) {
                if (gen == playGeneration.get()) {
                    exoPlayer.addMediaItem(mediaItem)
                }
            }
        } else {
            val mediaId = "file_para_${audio.paragraphIndex}_${chunkFiles.first().nameWithoutExtension}"
            val deletablePaths = chunkFiles
                .filter { it.name != SILENT_FALLBACK_NAME }
                .map { it.absolutePath }
            if (deletablePaths.isNotEmpty()) {
                paragraphCacheMap[mediaId] = deletablePaths
            }
            val mediaSourceFactory = DefaultMediaSourceFactory(this@HttpReadAloudService)
            val concatBuilder = ConcatenatingMediaSource2.Builder()
                .setMediaItem(
                    MediaItem.Builder()
                        .setUri(Uri.fromFile(chunkFiles.first()))
                        .setMediaId(mediaId)
                        .build()
                )
            chunkFiles.forEach { file ->
                concatBuilder.add(
                    mediaSourceFactory.createMediaSource(MediaItem.fromUri(Uri.fromFile(file))),
                    5_000L
                )
            }
            val concatSource = concatBuilder.build()
            withContext(Main) {
                if (gen == playGeneration.get()) {
                    exoPlayer.addMediaSource(concatSource)
                }
            }
        }
    }

    private suspend fun preDownloadAudios(httpTts: HttpTTS) {
        val textChapter = ReadBook.nextTextChapter ?: return
        val contentList = textChapter.getNeedReadAloudSegments(0, readAloudByPage, 0, 1)
            .asSequence()
            .map { it.speakText }
            .filter { it.isNotEmpty() }
            .take(10)
            .toList()
        contentList.forEach { speakText ->
            currentCoroutineContext().ensureActive()
            val requestText = speakText.replace(AppPattern.notReadAloudRegex, "")
            if (requestText.isEmpty()) {
                return@forEach
            }
            val chunks = HttpTtsHelper.splitLongSpeakText(requestText)
            for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                val fileName = md5SpeakFileName(chunk, textChapter, httpTts)
                if (!hasSpeakFile(fileName)) {
                    runCatching {
                        val inputStream = getSpeakStream(httpTts, chunk)
                        if (inputStream != null) {
                            createSpeakFile(fileName, inputStream)
                        }
                    }
                }
            }
        }
    }

    private fun downloadAndPlayAudiosStream() {
        val gen = playGeneration.incrementAndGet()
        exoPlayer.clearMediaItems()
        paragraphCacheMap.clear()
        cancelActiveDownload()
        val playbackJob = SupervisorJob()
        streamPlaybackJob = playbackJob
        val (startSpeak, paragraphSpeakTexts) = snapshotSpeakTextsFromCurrent()
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                ensureActive()
                if (gen != playGeneration.get()) return@withLock
                val httpTts = ReadAloud.httpTTS ?: throw NoStackTraceException("tts is null")
                val downloaderChannel = Channel<Downloader>()
                val activeDownloaders = Collections.newSetFromMap(ConcurrentHashMap<Downloader, Boolean>())
                val cancelActiveDownloaders = {
                    activeDownloaders.forEach { downloader ->
                        runCatching { downloader.cancel() }
                    }
                }
                val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        cancelActiveDownloaders()
                    }
                }
                val consumerJob = launch {
                    for (downloader in downloaderChannel) {
                        ensureActive()
                        activeDownloaders.add(downloader)
                        try {
                            runCatching {
                                downloader.download(null)
                            }.onFailure { e ->
                                if (e is CancellationException) throw e
                                AppLog.put("预下载朗读音频失败：${e.localizedMessage}", e)
                            }
                        } finally {
                            activeDownloaders.remove(downloader)
                        }
                    }
                }
                try {
                    paragraphSpeakTexts.forEachIndexed { offset, speakText ->
                        ensureActive()
                        if (gen != playGeneration.get()) return@forEachIndexed
                        val index = startSpeak + offset
                        val requestText = speakText.replace(AppPattern.notReadAloudRegex, "")
                        if (requestText.isEmpty()) {
                            AppLog.put("阅读段落内容为空，使用无声音频代替。\n朗读文本：$speakText")
                            val fileName = md5SpeakFileName(speakText, httpTts = httpTts)
                            paragraphCacheMap[fileName] = listOf(fileName)
                            val dataSourceFactory = createDataSourceFactory(
                                httpTts,
                                "",
                                playbackJob,
                                gen,
                                allowCacheWrite = false
                            )
                            val mediaSource = createMediaSource(dataSourceFactory, fileName)
                            withContext(Main) {
                                if (gen == playGeneration.get()) {
                                    exoPlayer.addMediaSource(mediaSource)
                                }
                            }
                            return@forEachIndexed
                        }
                        val chunks = HttpTtsHelper.splitLongSpeakText(requestText)
                        if (chunks.size == 1) {
                            val fileName = md5SpeakFileName(chunks[0], httpTts = httpTts)
                            paragraphCacheMap[fileName] = listOf(fileName)
                            val dataSourceFactory = createDataSourceFactory(
                                httpTts,
                                chunks[0],
                                playbackJob,
                                gen
                            )
                            val mediaSource = createMediaSource(dataSourceFactory, fileName)
                            withContext(Main) {
                                if (gen == playGeneration.get()) {
                                    exoPlayer.addMediaSource(mediaSource)
                                }
                            }
                        } else {
                            val chunkKeys = chunks.map { md5SpeakFileName(it, httpTts = httpTts) }
                            val mediaId = "stream_para_${index}_${chunkKeys.first()}"
                            paragraphCacheMap[mediaId] = chunkKeys
                            val concatBuilder = ConcatenatingMediaSource2.Builder()
                                .setMediaItem(
                                    MediaItem.Builder()
                                        .setUri(chunkKeys.first())
                                        .setMediaId(mediaId)
                                        .build()
                                )
                            chunks.forEachIndexed { chunkIdx, chunk ->
                                val dataSourceFactory = createDataSourceFactory(
                                    httpTts,
                                    chunk,
                                    playbackJob,
                                    gen
                                )
                                concatBuilder.add(
                                    createMediaSource(dataSourceFactory, chunkKeys[chunkIdx]),
                                    5_000L
                                )
                            }
                            val concatSource = concatBuilder.build()
                            withContext(Main) {
                                if (gen == playGeneration.get()) {
                                    exoPlayer.addMediaSource(concatSource)
                                }
                            }
                        }
                    }
                    if (gen == playGeneration.get()) {
                        preDownloadAudiosStream(httpTts, downloaderChannel, playbackJob, gen)
                    }
                } finally {
                    cancelHandle?.dispose()
                    downloaderChannel.close()
                    if (!currentCoroutineContext().isActive) {
                        cancelActiveDownloaders()
                        consumerJob.cancel()
                    }
                }
            }
        }.onError {
            AppLog.put("朗读下载出错\n${it.localizedMessage}", it, true)
        }
    }

    @OptIn(FlowPreview::class)
    private suspend fun preDownloadAudiosStream(
        httpTts: HttpTTS,
        downloaderChannel: Channel<Downloader>,
        playbackJob: Job,
        gen: Long
    ) {
        val textChapter = ReadBook.nextTextChapter ?: return
        val contentList = textChapter.getNeedReadAloudSegments(0, readAloudByPage, 0, 1)
            .asSequence()
            .map { it.speakText }
            .filter { it.isNotEmpty() }
            .toList()
        val flow = loadingState.debounce(3.seconds)
        contentList.forEach { speakText ->
            currentCoroutineContext().ensureActive()
            if (gen != playGeneration.get()) return
            val requestText = speakText.replace(AppPattern.notReadAloudRegex, "")
            if (requestText.isEmpty()) return@forEach
            val chunks = HttpTtsHelper.splitLongSpeakText(requestText)
            for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                if (gen != playGeneration.get()) return
                val fileName = md5SpeakFileName(chunk, textChapter, httpTts)
                val dataSourceFactory = createDataSourceFactory(httpTts, chunk, playbackJob, gen)
                val downloader = createDownloader(dataSourceFactory, fileName)
                downloaderChannel.send(downloader)
                flow.first { !it }
            }
        }
    }

    private fun createDataSourceFactory(
        httpTts: HttpTTS,
        speakText: String,
        playbackJob: Job,
        gen: Long,
        allowCacheWrite: Boolean = true
    ): CacheDataSource.Factory {
        val upstreamFactory = DataSource.Factory {
            InputStreamDataSource {
                if (gen != playGeneration.get()) {
                    throw StreamCancelledException()
                }
                if (speakText.isEmpty()) {
                    resources.openRawResource(R.raw.silent_sound)
                } else {
                    val stream = try {
                        runBlocking(playbackJob) {
                            getSpeakStream(httpTts, speakText)
                        }
                    } catch (e: CancellationException) {
                        throw StreamCancelledException(e)
                    } catch (e: InterruptedException) {
                        throw StreamCancelledException(e)
                    } catch (e: Throwable) {
                        if (gen == playGeneration.get()) {
                            pauseReadAloud()
                        }
                        if (e is IOException) throw e
                        throw IOException(e.localizedMessage ?: "TTS stream error", e)
                    }
                    stream ?: throw IOException("TTS transient failure")
                }
            }
        }
        val factory = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(
                if (allowCacheWrite && speakText.isNotEmpty()) cacheDataSinkFactory else null
            )
        return factory
    }

    private fun createDownloader(factory: CacheDataSource.Factory, fileName: String): Downloader {
        val uri = fileName.toUri()
        val request = DownloadRequest.Builder(fileName, uri).build()
        return DefaultDownloaderFactory(factory, okHttpClient.dispatcher.executorService)
            .createDownloader(request)
    }

    private fun createMediaSource(factory: DataSource.Factory, fileName: String): MediaSource {
        val mediaItem = MediaItem.Builder()
            .setUri(fileName)
            .setMediaId(fileName)
            .build()
        return DefaultMediaSourceFactory(this)
            .setDataSourceFactory(factory)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            .createMediaSource(mediaItem)
    }

    private suspend fun getSpeakStream(
        httpTts: HttpTTS,
        speakText: String
    ): InputStream? {
        for (attempt in 0..HttpTtsHelper.MAX_RETRIES_PER_REQUEST) {
            currentCoroutineContext().ensureActive()
            var response: Response? = null
            try {
                val analyzeUrl = AnalyzeUrl(
                    httpTts.url,
                    speakText = speakText,
                    speakSpeed = speechRate,
                    source = httpTts,
                    readTimeout = HttpTtsHelper.DEFAULT_READ_TIMEOUT_MS,
                    coroutineContext = currentCoroutineContext()
                )
                response = analyzeUrl.getResponseAwait()
                currentCoroutineContext().ensureActive()
                val checkJs = httpTts.loginCheckJs
                if (checkJs?.isNotBlank() == true) {
                    response = analyzeUrl.evalJS(checkJs, response) as Response
                }
                if (!response.isSuccessful) {
                    val statusCode = response.code
                    val retryAfter = response.header("Retry-After")
                    val errSnippet = HttpTtsHelper.summarizeErrorBody(
                        kotlin.runCatching { response.body.string() }.getOrDefault("")
                    )
                    response.close()
                    response = null
                    if (HttpTtsHelper.isRetryableStatus(statusCode)
                        && attempt < HttpTtsHelper.MAX_RETRIES_PER_REQUEST
                    ) {
                        val waitMs = HttpTtsHelper.computeRetryDelayMs(attempt, retryAfter)
                        AppLog.put(
                            "TTS请求返回 HTTP $statusCode，${waitMs}ms 后重试" +
                                "(${attempt + 1}/${HttpTtsHelper.MAX_RETRIES_PER_REQUEST})" +
                                if (errSnippet.isNotEmpty()) "\n$errSnippet" else ""
                        )
                        delay(waitMs)
                        continue
                    }
                    val detail = if (errSnippet.isNotEmpty()) "：$errSnippet" else ""
                    throw NoStackTraceException("TTS请求失败 (HTTP $statusCode)$detail")
                }

                val rawContentType = response.headers["Content-Type"]
                val contentType = rawContentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
                val ct = httpTts.contentType
                if (contentType == "application/json" || contentType.startsWith("text/")) {
                    val bodyString = response.body.string()
                    response.close()
                    response = null
                    when (val payload = HttpTtsHelper.extractAudioPayload(bodyString)) {
                        is HttpTtsHelper.AudioPayload.Base64Bytes -> {
                            downloadErrorNo.set(0)
                            return ByteArrayInputStream(payload.bytes)
                        }

                        is HttpTtsHelper.AudioPayload.AudioUrl -> {
                            val urlStream = fetchAudioFromUrl(payload.url)
                            downloadErrorNo.set(0)
                            return urlStream
                        }

                        null -> {
                            val snippet = HttpTtsHelper.summarizeErrorBody(bodyString)
                            throw NoStackTraceException("TTS返回非音频内容 ($contentType)：$snippet")
                        }
                    }
                } else if (ct?.isNotBlank() == true && contentType.isNotEmpty()) {
                    if (!contentType.matches(ct.toRegex())) {
                        val errSnippet = HttpTtsHelper.summarizeErrorBody(
                            kotlin.runCatching { response.body.string() }.getOrDefault("")
                        )
                        response.close()
                        response = null
                        throw NoStackTraceException(
                            "TTS服务器返回类型不匹配 ($contentType)：$errSnippet"
                        )
                    }
                }
                currentCoroutineContext().ensureActive()
                val stream = response.body.byteStream()
                downloadErrorNo.set(0)
                return stream
            } catch (e: Exception) {
                kotlin.runCatching { response?.close() }
                when (e) {
                    is CancellationException -> throw e
                    is ScriptException, is WrappedException -> {
                        AppLog.put("js错误\n${e.localizedMessage}", e, true)
                        e.printOnDebug()
                        throw e
                    }

                    is SocketTimeoutException, is ConnectException, is IOException -> {
                        if (attempt < HttpTtsHelper.MAX_RETRIES_PER_REQUEST) {
                            val waitMs = HttpTtsHelper.computeRetryDelayMs(attempt)
                            AppLog.put(
                                "TTS网络异常(${e.javaClass.simpleName})，${waitMs}ms 后重试" +
                                    "(${attempt + 1}/${HttpTtsHelper.MAX_RETRIES_PER_REQUEST})\n${e.localizedMessage}"
                            )
                            delay(waitMs)
                            continue
                        }
                        if (downloadErrorNo.incrementAndGet() > 5) {
                            val msg = "TTS超时或连接错误超过5次\n${e.localizedMessage}"
                            AppLog.put(msg, e, true)
                            throw e
                        } else {
                            AppLog.put("TTS重试后仍失败，使用无声音频代替。\n${e.localizedMessage}\n朗读文本：$speakText")
                            return null
                        }
                    }

                    else -> {
                        val errCount = downloadErrorNo.incrementAndGet()
                        val msg = "TTS下载错误\n${e.localizedMessage}"
                        AppLog.put(msg, e)
                        e.printOnDebug()
                        if (errCount > 5) {
                            val msg1 = "TTS服务器连续5次错误，已暂停阅读。\n${e.localizedMessage}"
                            AppLog.put(msg1, e, true)
                            throw e
                        } else {
                            AppLog.put("TTS下载音频出错，使用无声音频代替。\n${e.localizedMessage}\n朗读文本：$speakText")
                            return null
                        }
                    }
                }
            }
        }
        return null
    }

    private suspend fun fetchAudioFromUrl(audioUrl: String): InputStream {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(audioUrl).get().build()
        val resp = suspendCancellableCoroutine { cont ->
            val call = okHttpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }
        if (!resp.isSuccessful) {
            val code = resp.code
            val snippet = HttpTtsHelper.summarizeErrorBody(
                kotlin.runCatching { resp.body.string() }.getOrDefault("")
            )
            resp.close()
            throw NoStackTraceException("TTS音频链接下载失败 (HTTP $code)：$snippet")
        }
        return resp.body.byteStream()
    }

    private fun md5SpeakFileName(
        content: String,
        textChapter: TextChapter? = this.textChapter,
        httpTts: HttpTTS? = ReadAloud.httpTTS,
    ): String {
        return HttpTtsHelper.buildCacheKey(
            chapterTitle = textChapter?.title,
            engineId = httpTts?.id,
            url = httpTts?.url,
            header = httpTts?.header,
            contentType = httpTts?.contentType,
            speechRate = speechRate,
            content = content
        )
    }

    private fun getOrCreateSilentFallbackFile(): File {
        val file = File("${ttsFolderPath}$SILENT_FALLBACK_NAME")
        if (!file.exists() || file.length() == 0L) {
            synchronized(cacheCleanupLock) {
                if (!file.exists() || file.length() == 0L) {
                    file.parentFile?.mkdirs()
                    resources.openRawResource(R.raw.silent_sound).use { input ->
                        file.writeBytes(input.readBytes())
                    }
                }
            }
        }
        return file
    }

    private fun getExistingSpeakFile(name: String): File? {
        val file = getSpeakFileAsMd5(name)
        return if (file.exists() && file.length() > 0L) {
            file.setLastModified(System.currentTimeMillis())
            file
        } else {
            null
        }
    }

    private fun hasSpeakFile(name: String): Boolean {
        val file = getSpeakFileAsMd5(name)
        return file.exists() && file.length() > 0L
    }

    private fun getSpeakFileAsMd5(name: String): File {
        return File("${ttsFolderPath}$name.mp3")
    }

    private fun createSpeakFile(name: String, inputStream: InputStream) {
        val target = File("${ttsFolderPath}$name.mp3")
        target.parentFile?.mkdirs()
        val tmpFile = File("${ttsFolderPath}$name.${Thread.currentThread().id}_${System.nanoTime()}.mp3.tmp")
        try {
            inputStream.use { input ->
                tmpFile.outputStream().use { out ->
                    input.copyTo(out)
                }
            }
            if (tmpFile.length() == 0L) {
                tmpFile.delete()
                throw NoStackTraceException("TTS返回空音频流")
            }
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
        } catch (e: Throwable) {
            tmpFile.delete()
            throw e
        }
    }

    /**
     * 移除旧章节缓存并执行 64MB LRU 磁盘容量上限
     */
    private fun removeCacheFile() {
        synchronized(cacheCleanupLock) {
            val dir = File(ttsFolderPath)
            if (!dir.exists()) return
            val curTitleMd5 = MD5Utils.md5Encode16(textChapter?.title ?: "")
            val nextTitleMd5 = ReadBook.nextTextChapter?.title
                ?.takeIf { it.isNotEmpty() }
                ?.let { MD5Utils.md5Encode16(it) }
            val now = System.currentTimeMillis()
            val remaining = ArrayList<File>()
            var totalBytes = 0L

            dir.listFiles()?.forEach { file ->
                if (!file.isFile) {
                    FileUtils.delete(file.absolutePath)
                    return@forEach
                }
                val name = file.name
                if (name == SILENT_FALLBACK_NAME) {
                    return@forEach
                }
                if (name.endsWith(".tmp")) {
                    if (now - file.lastModified() > 60_000L) {
                        file.delete()
                    }
                    return@forEach
                }
                val isCurrentChapter = curTitleMd5.isNotEmpty() && name.startsWith(curTitleMd5)
                val isNextChapter = !nextTitleMd5.isNullOrEmpty() && name.startsWith(nextTitleMd5)
                val isLegacySilent = file.length() == 2160L
                if (isLegacySilent || (!isCurrentChapter && !isNextChapter && now - file.lastModified() > 600_000L)) {
                    file.delete()
                } else {
                    remaining.add(file)
                    totalBytes += file.length()
                }
            }

            if (totalBytes > MAX_TTS_DISK_CACHE_BYTES) {
                remaining.sortWith(
                    compareBy<File>(
                        { curTitleMd5.isNotEmpty() && it.name.startsWith(curTitleMd5) },
                        { it.lastModified() }
                    )
                )
                for (file in remaining) {
                    if (totalBytes <= MAX_TTS_DISK_CACHE_BYTES) break
                    val len = file.length()
                    if (file.delete()) {
                        totalBytes -= len
                    }
                }
            }
        }
    }


    override fun pauseReadAloud(abandonFocus: Boolean) {
        super.pauseReadAloud(abandonFocus)
        kotlin.runCatching {
            playIndexJob?.cancel()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                exoPlayer.pause()
            } else {
                lifecycleScope.launch(Main) {
                    kotlin.runCatching { exoPlayer.pause() }
                }
            }
        }
    }

    override fun resumeReadAloud() {
        super.resumeReadAloud()
        kotlin.runCatching {
            if (pageChanged) {
                play()
            } else if (exoPlayer.mediaItemCount == 0) {
                if (nowSpeak >= contentList.size) {
                    nextChapter()
                } else {
                    play()
                }
            } else {
                exoPlayer.play()
                upPlayPos()
            }
        }
    }

    private fun upPlayPos() {
        playIndexJob?.cancel()
        val textChapter = textChapter ?: return
        playIndexJob = lifecycleScope.launch {
            upTtsProgress(readAloudNumber + 1)
            if (exoPlayer.duration <= 0) {
                return@launch
            }
            val speakBase = if (paragraphStartPos > 0) {
                mapDisplayOffset(nowSpeak, paragraphStartPos)
            } else {
                0
            }
            val speakTextLength = (getSpeakText(nowSpeak).length - speakBase).coerceAtLeast(0)
            if (speakTextLength <= 0) {
                return@launch
            }
            val sleep = exoPlayer.duration / speakTextLength
            val start = speakTextLength * exoPlayer.currentPosition / exoPlayer.duration
            for (i in start..speakTextLength) {
                val displayOffset = (mapSpeakOffset(nowSpeak, speakBase + i.toInt()) - paragraphStartPos)
                    .coerceAtLeast(0)
                currentDisplayCursor = (readAloudNumber + displayOffset).coerceAtLeast(0)
                if (pageIndex + 1 < textChapter.pageSize
                    && readAloudNumber + displayOffset > textChapter.getReadLength(pageIndex + 1)
                ) {
                    pageIndex++
                    ReadBook.moveToNextPage()
                    upTtsProgress(readAloudNumber + displayOffset)
                }
                delay(sleep)
            }
        }
    }

    override fun onStreamModeChanged() {
        playGeneration.incrementAndGet()
        playIndexJob?.cancel()
        playIndexJob = null
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        cancelActiveDownload()
        if (pause) {
            pageChanged = true
        } else {
            play()
        }
    }

    /**
     * 更新朗读速度
     */
    override fun upSpeechRate(reset: Boolean) {
        val newRate = AppConfig.speechRatePlay + 5
        if (speechRate == newRate && !reset) return
        if (speechRate == newRate && !pause && exoPlayer.mediaItemCount > 0) return
        speechRate = newRate
        playGeneration.incrementAndGet()
        playIndexJob?.cancel()
        playIndexJob = null
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        cancelActiveDownload()
        if (pause) {
            pageChanged = true
            return
        }
        if (AppConfig.streamReadAloudAudio) {
            downloadAndPlayAudiosStream()
        } else {
            downloadAndPlayAudios()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        super.onPlaybackStateChanged(playbackState)
        when (playbackState) {
            Player.STATE_IDLE -> {
                // 空闲
            }

            Player.STATE_BUFFERING -> {
                // 缓冲中
            }

            Player.STATE_READY -> {
                // 准备好
                if (pause) return
                exoPlayer.play()
                upPlayPos()
            }

            Player.STATE_ENDED -> {
                // 结束
                playErrorNo = 0
                updateNextPos()
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
            }
        }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        when (reason) {
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED -> {
                if (!timeline.isEmpty && exoPlayer.playbackState == Player.STATE_IDLE) {
                    exoPlayer.prepare()
                }
            }

            else -> {}
        }
    }

    override fun onIsLoadingChanged(isLoading: Boolean) {
        loadingState.value = isLoading
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            playErrorNo = 0
        }
        updateNextPos()
        upPlayPos()
    }

    override fun onPlayerError(error: PlaybackException) {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is StreamCancelledException || cause is CancellationException) {
                return
            }
            cause = cause.cause
        }
        super.onPlayerError(error)
        AppLog.put("朗读错误\n${getSpeakText(nowSpeak)}", error)
        deleteCurrentSpeakFile()
        if (pause) {
            return
        }
        playErrorNo++
        if (playErrorNo >= 5) {
            toastOnUi("朗读连续5次错误, 最后一次错误代码(${error.localizedMessage})")
            AppLog.put("朗读连续5次错误, 最后一次错误代码(${error.localizedMessage})", error)
            pauseReadAloud()
        } else {
            if (exoPlayer.hasNextMediaItem()) {
                exoPlayer.seekToNextMediaItem()
                exoPlayer.prepare()
            } else {
                exoPlayer.clearMediaItems()
                updateNextPos()
            }
        }
    }

    private fun deleteCurrentSpeakFile() {
        val mediaItem = exoPlayer.currentMediaItem ?: return
        val mediaId = mediaItem.mediaId
        if (AppConfig.streamReadAloudAudio) {
            val keys = paragraphCacheMap[mediaId]
                ?: listOfNotNull(mediaItem.localConfiguration?.uri?.toString())
            keys.forEach { key ->
                kotlin.runCatching { cache.removeResource(key) }
            }
            return
        }
        val paths = paragraphCacheMap[mediaId]
            ?: listOfNotNull(mediaItem.localConfiguration?.uri?.path)
        paths.forEach { filePath ->
            kotlin.runCatching {
                val file = File(filePath)
                if (file.name != SILENT_FALLBACK_NAME) {
                    file.delete()
                }
            }
        }
    }

    override fun aloudServicePendingIntent(actionStr: String): PendingIntent? {
        return servicePendingIntent<HttpReadAloudService>(actionStr)
    }

    class CustomLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(0) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            return C.TIME_UNSET
        }
    }

}
