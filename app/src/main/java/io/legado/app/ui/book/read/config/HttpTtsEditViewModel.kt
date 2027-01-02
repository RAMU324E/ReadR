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
import io.legado.app.model.ReadAloud
import io.legado.app.service.HttpTtsHelper
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.utils.getClipText
import io.legado.app.utils.isJsonArray
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.toastOnUi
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
            val audioBytes = HttpTtsHelper.execute(
                httpTTS, sampleText, AppConfig.speechRatePlay + 5,
                speakStyle = TtsEmotionTagger.defaultStyle(httpTTS),
                readTimeout = 30_000L,
                maxRetries = 0
            ) { body, headerMime ->
                val bytes = HttpTtsHelper.readBoundedBytes(body)
                HttpTtsHelper.audioMime(bytes, headerMime)
                bytes
            }
            val tmpFile = File(context.cacheDir, "tts_test_preview.audio")
            tmpFile.writeBytes(audioBytes)
            tmpFile to audioBytes.size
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
