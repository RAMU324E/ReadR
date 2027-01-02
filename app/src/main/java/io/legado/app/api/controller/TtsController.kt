package io.legado.app.api.controller

import com.google.gson.JsonParser
import io.legado.app.api.ReturnData
import io.legado.app.data.appDb
import io.legado.app.help.config.AppConfig
import io.legado.app.service.HttpTtsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class WebAudioData(
    val bytes: ByteArray,
    val contentType: String
)

object TtsController {

    private const val MAX_TEXT_CHARS = 2000
    private const val WEB_MAX_RETRIES = 2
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
                    HttpTtsHelper.execute(httpTts, text, rate, maxRetries = WEB_MAX_RETRIES) { body, headerMime ->
                        val bytes = HttpTtsHelper.readBoundedBytes(body)
                        WebAudioData(bytes, HttpTtsHelper.audioMime(bytes, headerMime))
                    }
                }
            }
            returnData.setData(audio)
        } catch (e: Exception) {
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            returnData.setErrorMsg(msg)
        }
    }
}
