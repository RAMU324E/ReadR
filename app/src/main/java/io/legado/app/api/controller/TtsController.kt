package io.legado.app.api.controller

import com.google.gson.JsonParser
import io.legado.app.api.ReturnData
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.http.okHttpClient
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.service.HttpTtsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WebAudioData(
    val bytes: ByteArray,
    val contentType: String
)

object TtsController {

    private const val MAX_TEXT_CHARS = 2000
    private const val WEB_MAX_RETRIES = 2
    private const val MAX_AUDIO_BYTES = 15 * 1024 * 1024
    private val synthSemaphore = Semaphore(2)

    /**
     * Returns all configured HttpTTS engines along with the active default engine ID and speech rate.
     */
    fun getHttpTTSList(): ReturnData {
        val returnData = ReturnData()
        val engines = appDb.httpTTSDao.all
        val configuredId = AppConfig.ttsEngine?.toLongOrNull()
        val defaultId = when {
            configuredId != null && engines.any { it.id == configuredId } -> configuredId.toString()
            engines.isNotEmpty() -> engines.first().id.toString()
            else -> null
        }
        val payload = mapOf(
            "defaultId" to defaultId,
            "speechRate" to (AppConfig.speechRatePlay + 5),
            "engines" to engines.map {
                mapOf(
                    "id" to it.id.toString(),
                    "name" to it.name
                )
            }
        )
        return returnData.setData(payload)
    }

    /**
     * Synthesizes speech using a configured HttpTTS engine and returns raw audio bytes + MIME type.
     */
    suspend fun synthesize(postData: String?): ReturnData {
        val returnData = ReturnData()
        if (postData.isNullOrBlank()) {
            return returnData.setErrorMsg("请求体不能为空")
        }
        val json = kotlin.runCatching { JsonParser.parseString(postData).asJsonObject }.getOrNull()
            ?: return returnData.setErrorMsg("请求格式无效")

        val engineId = json.get("id")?.let { el ->
            if (el.isJsonPrimitive) el.asString.trim().toLongOrNull() else null
        } ?: return returnData.setErrorMsg("缺少有效的朗读引擎 id")

        val rawText = json.get("text")?.let { el ->
            if (el.isJsonPrimitive) el.asString else ""
        }?.trim().orEmpty()
        if (rawText.isEmpty()) {
            return returnData.setErrorMsg("朗读文本不能为空")
        }
        val text = if (rawText.length > MAX_TEXT_CHARS) {
            rawText.substring(0, MAX_TEXT_CHARS)
        } else {
            rawText
        }

        val rate = json.get("rate")?.let { el ->
            if (el.isJsonPrimitive) el.asString.trim().toIntOrNull() else null
        }?.coerceIn(5, 50) ?: (AppConfig.speechRatePlay + 5)

        val httpTts = appDb.httpTTSDao.get(engineId)
            ?: return returnData.setErrorMsg("未找到对应的在线朗读引擎")

        return try {
            val audio = synthSemaphore.withPermit {
                withContext(Dispatchers.IO) {
                    fetchSpeakAudio(httpTts, text, rate)
                }
            }
            returnData.setData(audio)
        } catch (e: Exception) {
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            returnData.setErrorMsg(msg)
        }
    }

    private suspend fun fetchSpeakAudio(
        httpTts: HttpTTS,
        speakText: String,
        speechRate: Int
    ): WebAudioData {
        var lastError: Exception? = null
        for (attempt in 0..WEB_MAX_RETRIES) {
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
                    if (HttpTtsHelper.isRetryableStatus(statusCode) && attempt < WEB_MAX_RETRIES) {
                        delay(HttpTtsHelper.computeRetryDelayMs(attempt, retryAfter))
                        continue
                    }
                    val detail = if (errSnippet.isNotEmpty()) "：$errSnippet" else ""
                    throw NoStackTraceException("TTS请求失败 (HTTP $statusCode)$detail")
                }

                val rawContentType = response.headers["Content-Type"]
                val contentType = rawContentType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
                val configuredCt = httpTts.contentType

                if (contentType == "application/json" || contentType.startsWith("text/")) {
                    val bodyString = String(readBoundedBytes(response.body), Charsets.UTF_8)
                    response.close()
                    response = null
                    return when (val payload = HttpTtsHelper.extractAudioPayload(bodyString)) {
                        is HttpTtsHelper.AudioPayload.Base64Bytes -> {
                            if (payload.bytes.size > MAX_AUDIO_BYTES) {
                                throw NoStackTraceException("TTS返回音频过大（超过 ${MAX_AUDIO_BYTES / (1024 * 1024)}MB）")
                            }
                            val mime = sniffAudioMime(payload.bytes, null)
                            WebAudioData(payload.bytes, mime)
                        }

                        is HttpTtsHelper.AudioPayload.AudioUrl -> {
                            downloadAudioUrl(payload.url)
                        }

                        null -> {
                            val snippet = HttpTtsHelper.summarizeErrorBody(bodyString)
                            throw NoStackTraceException("TTS返回非音频内容 ($contentType)：$snippet")
                        }
                    }
                }

                if (configuredCt?.isNotBlank() == true && contentType.isNotEmpty()) {
                    if (!contentType.matches(configuredCt.toRegex())) {
                        val errSnippet = HttpTtsHelper.summarizeErrorBody(
                            kotlin.runCatching { response.body.string() }.getOrDefault("")
                        )
                        response.close()
                        response = null
                        throw NoStackTraceException("TTS返回类型不匹配 ($contentType)：$errSnippet")
                    }
                }

                val bytes = readBoundedBytes(response.body)
                response.close()
                response = null
                if (bytes.isEmpty()) {
                    throw NoStackTraceException("TTS返回空音频")
                }
                val mime = sniffAudioMime(bytes, contentType)
                return WebAudioData(bytes, mime)
            } catch (e: Exception) {
                kotlin.runCatching { response?.close() }
                lastError = e
                val retryableNet = e is SocketTimeoutException || e is ConnectException || e is IOException
                if (retryableNet && attempt < WEB_MAX_RETRIES) {
                    delay(HttpTtsHelper.computeRetryDelayMs(attempt))
                    continue
                }
                throw e
            }
        }
        throw lastError ?: NoStackTraceException("TTS合成失败")
    }

    private suspend fun downloadAudioUrl(audioUrl: String): WebAudioData {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(audioUrl).get().build()
        val resp = suspendCancellableCoroutine { cont ->
            val call = okHttpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }
        resp.use { r ->
            if (!r.isSuccessful) {
                val snippet = HttpTtsHelper.summarizeErrorBody(
                    kotlin.runCatching { r.body.string() }.getOrDefault("")
                )
                throw NoStackTraceException("TTS音频链接下载失败 (HTTP ${r.code})：$snippet")
            }
            val headerMime = r.header("Content-Type")?.substringBefore(";")?.trim()?.lowercase()
            val bytes = readBoundedBytes(r.body)
            if (bytes.isEmpty()) {
                throw NoStackTraceException("TTS音频链接返回空数据")
            }
            return WebAudioData(bytes, sniffAudioMime(bytes, headerMime))
        }
    }

    private fun readBoundedBytes(body: ResponseBody, maxBytes: Int = MAX_AUDIO_BYTES): ByteArray {
        val declaredLength = body.contentLength()
        if (declaredLength > maxBytes) {
            throw NoStackTraceException("TTS返回音频过大（超过 ${maxBytes / (1024 * 1024)}MB）")
        }
        val out = ByteArrayOutputStream(
            if (declaredLength in 1..maxBytes) declaredLength.toInt() else 16 * 1024
        )
        val buffer = ByteArray(16 * 1024)
        var total = 0
        body.byteStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw NoStackTraceException("TTS返回音频过大（超过 ${maxBytes / (1024 * 1024)}MB）")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun sniffAudioMime(bytes: ByteArray, headerMime: String?): String {
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()
        ) {
            return "audio/wav"
        }
        if (bytes.size >= 4 &&
            bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() &&
            bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()
        ) {
            return "audio/ogg"
        }
        if (bytes.size >= 4 &&
            bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
            bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte()
        ) {
            return "audio/flac"
        }
        if (bytes.size >= 8 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            return "audio/mp4"
        }
        if (bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
        ) {
            return "audio/webm"
        }
        if (bytes.size >= 3 &&
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() &&
            bytes[2] == '3'.code.toByte()
        ) {
            return "audio/mpeg"
        }
        if (bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() &&
            (bytes[1].toInt() and 0xF6) == 0xF0
        ) {
            return "audio/aac"
        }
        if (bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() &&
            (bytes[1].toInt() and 0xE0) == 0xE0 &&
            (bytes[1].toInt() and 0x06) != 0
        ) {
            return "audio/mpeg"
        }
        if (!headerMime.isNullOrBlank() && headerMime.startsWith("audio/")) {
            return headerMime
        }
        return "audio/mpeg"
    }
}
