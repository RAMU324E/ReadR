package io.legado.app.ui.book.read.config

import android.app.Application
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import io.legado.app.base.BaseViewModel
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.http.newCallResponse
import io.legado.app.help.http.okHttpClient
import io.legado.app.model.ReadAloud
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.service.HttpTtsHelper
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.utils.getClipText
import io.legado.app.utils.isJsonArray
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.Response
import java.io.File

class HttpTtsEditViewModel(app: Application) : BaseViewModel(app) {

    var id: Long? = null
    private var previewPlayer: MediaPlayer? = null

    fun initData(arguments: Bundle?, success: (httpTTS: HttpTTS?) -> Unit) {
        execute {
            if (id == null) {
                val argumentId = arguments?.getLong("id")
                if (argumentId != null && argumentId != 0L) {
                    id = argumentId
                    return@execute appDb.httpTTSDao.get(argumentId)
                }
            }
            return@execute null
        }.onSuccess {
            success.invoke(it)
        }
    }

    fun save(httpTTS: HttpTTS, success: (() -> Unit)? = null) {
        id = httpTTS.id
        execute {
            appDb.httpTTSDao.insert(httpTTS)
            val idStr = httpTTS.id.toString()
            if (ReadAloud.httpTTS?.id == httpTTS.id ||
                ReadAloud.resolvedEngineSpec == idStr ||
                ReadAloud.ttsEngine == idStr
            ) {
                ReadAloud.upReadAloudClass(true)
            }
        }.onSuccess {
            success?.invoke()
        }
    }

    fun saveAsClone(httpTTS: HttpTTS, success: (HttpTTS) -> Unit) {
        val clonedName = if (httpTTS.name.isBlank()) "新建 TTS" else "${httpTTS.name} (副本)"
        val cloned = httpTTS.copy(
            id = System.currentTimeMillis(),
            name = clonedName,
            lastUpdateTime = System.currentTimeMillis()
        )
        id = cloned.id
        execute {
            appDb.httpTTSDao.insert(cloned)
        }.onSuccess {
            success.invoke(cloned)
        }
    }

    fun stopPreview() {
        runCatching {
            previewPlayer?.stop()
            previewPlayer?.release()
        }
        previewPlayer = null
    }

    fun testSpeak(
        httpTTS: HttpTTS,
        sampleText: String = "你好，这是 ReadR 语音朗读测试。",
        onStart: () -> Unit,
        onPlaying: (elapsedMs: Long, bytesSize: Int) -> Unit,
        onError: (String) -> Unit
    ) {
        if (httpTTS.url.isBlank()) {
            onError("接口地址不能为空")
            return
        }
        stopPreview()
        onStart()
        val startMs = System.currentTimeMillis()
        execute {
            val analyzeUrl = AnalyzeUrl(
                httpTTS.url,
                speakText = sampleText,
                speakSpeed = AppConfig.speechRatePlay + 5,
                speakStyle = TtsEmotionTagger.defaultStyle(httpTTS),
                source = httpTTS,
                readTimeout = 30_000L,
                coroutineContext = currentCoroutineContext()
            )
            var response = analyzeUrl.getResponseAwait()
            val checkJs = httpTTS.loginCheckJs
            if (checkJs?.isNotBlank() == true) {
                response = try {
                    analyzeUrl.evalJS(checkJs, response) as Response
                } catch (e: Throwable) {
                    runCatching { response.close() }
                    throw e
                }
            }
            response.use { res ->
                if (!res.isSuccessful) {
                    val errBody = HttpTtsHelper.summarizeErrorBody(
                        runCatching { res.body.string() }.getOrDefault("")
                    )
                    val suffix = if (errBody.isNotEmpty()) "\n$errBody" else ""
                    throw NoStackTraceException("HTTP ${res.code}$suffix")
                }
                val rawCt = res.headers["Content-Type"]
                val ct = rawCt?.substringBefore(";")?.trim()?.lowercase().orEmpty()
                val expectedCt = httpTTS.contentType
                val audioBytes: ByteArray = if (ct == "application/json" || ct.startsWith("text/")) {
                    val bodyStr = res.body.string()
                    when (val payload = HttpTtsHelper.extractAudioPayload(bodyStr)) {
                        is HttpTtsHelper.AudioPayload.Base64Bytes -> payload.bytes
                        is HttpTtsHelper.AudioPayload.AudioUrl -> {
                            val dl = okHttpClient.newCallResponse { url(payload.url) }
                            dl.use { audioRes ->
                                if (!audioRes.isSuccessful) {
                                    throw NoStackTraceException("音频链接下载失败 (HTTP ${audioRes.code})")
                                }
                                audioRes.body.bytes()
                            }
                        }

                        null -> {
                            val snippet = HttpTtsHelper.summarizeErrorBody(bodyStr)
                            throw NoStackTraceException("返回非音频内容 ($ct)\n$snippet")
                        }
                    }
                } else {
                    if (expectedCt?.isNotBlank() == true && ct.isNotEmpty() && !ct.matches(expectedCt.toRegex())) {
                        val errSnippet = HttpTtsHelper.summarizeErrorBody(
                            runCatching { res.body.string() }.getOrDefault("")
                        )
                        val suffix = if (errSnippet.isNotEmpty()) "\n$errSnippet" else ""
                        throw NoStackTraceException("TTS服务器返回类型不匹配 ($ct)$suffix")
                    }
                    res.body.bytes()
                }
                if (audioBytes.isEmpty()) {
                    throw NoStackTraceException("返回音频数据为空")
                }
                val tmpFile = File(context.cacheDir, "tts_test_preview.audio")
                tmpFile.writeBytes(audioBytes)
                tmpFile to audioBytes.size
            }
        }.onSuccess { (file, size) ->
            val elapsed = System.currentTimeMillis() - startMs
            var player: MediaPlayer? = null
            runCatching {
                player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(file.absolutePath)
                    setOnCompletionListener {
                        it.release()
                        if (previewPlayer === it) previewPlayer = null
                    }
                    setOnErrorListener { mp, what, extra ->
                        mp.release()
                        if (previewPlayer === mp) previewPlayer = null
                        onError("音频解码播放失败 ($what/$extra)")
                        true
                    }
                    prepare()
                    start()
                }
                previewPlayer = player
                onPlaying(elapsed, size)
            }.onFailure {
                runCatching { player?.release() }
                if (previewPlayer === player) previewPlayer = null
                onError("音频播放失败：${it.localizedMessage}")
            }
        }.onError {
            onError(it.localizedMessage ?: "试听请求失败")
        }
    }

    fun importFromClip(onSuccess: (httpTTS: HttpTTS) -> Unit) {
        val text = context.getClipText()
        if (text.isNullOrBlank()) {
            context.toastOnUi("剪贴板为空")
        } else {
            importSource(text, onSuccess)
        }
    }

    fun importSource(text: String, onSuccess: (httpTTS: HttpTTS) -> Unit) {
        val text1 = text.trim()
        execute {
            when {
                text1.isJsonObject() -> HttpTTS.fromJson(text1).getOrThrow()
                text1.isJsonArray() -> HttpTTS.fromJsonArray(text1).getOrThrow().first()
                else -> throw NoStackTraceException("格式不对")
            }
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            context.toastOnUi(it.localizedMessage)
        }
    }

    override fun onCleared() {
        stopPreview()
        super.onCleared()
    }
}
