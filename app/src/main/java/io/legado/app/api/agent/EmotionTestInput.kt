package io.legado.app.api.agent

import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.okHttpClient
import io.legado.app.service.TtsEmotionTagger
import io.legado.app.service.TtsEmotionTagger.LlmParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource

// SessionTagger caches batches and turns errors into neutral speech. A diagnostic must do neither.
internal class EmotionTestInput private constructor(
    val mode: String?, val styleOptions: String?, val paragraphs: List<String>
) {
    companion object {
        private const val MAX_PARAGRAPH_CHARS = 8192
        private const val MAX_RESPONSE_BYTES = 1024L * 1024

        fun parse(postData: String?): EmotionTestInput {
            val body = requireNotNull(parseAgentObject(postData)) { "需要 JSON 对象" }
            val mode = body.emotionMode("mode", allowOff = false)
            val options = body.stringInput("styleOptions")
            val paragraphs = body.get("paragraphs")?.let { array ->
                require(array.isJsonArray && array.asJsonArray.size() in 1..15) {
                    "paragraphs 必须是包含 1 至 15 段文字的数组"
                }
                array.asJsonArray.map {
                    require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.isNotBlank()) {
                        "paragraphs 只能包含非空字符串"
                    }
                    require(it.asString.length <= MAX_PARAGRAPH_CHARS) {
                        "paragraphs 每段不能超过 $MAX_PARAGRAPH_CHARS 个字符"
                    }
                    it.asString
                }
            } ?: listOf("“你终于回来了！”她激动地喊道。", "窗外只剩下细密的雨声。", "“别出声。”他压低了声音。")
            return EmotionTestInput(mode, options, paragraphs)
        }
    }

    fun defaultEngine(load: () -> HttpTTS?): HttpTTS? =
        if (mode == null || (mode == TtsEmotionTagger.MODE_STYLE_VAR && styleOptions == null)) load()
        else null

    suspend fun runTest(
        engine: HttpTTS?, url: String, apiKey: String, model: String, params: LlmParams,
        agentToken: String, client: () -> OkHttpClient = { okHttpClient }
    ): Map<String, Any> {
        val activeMode = mode ?: TtsEmotionTagger.normalizeMode(engine?.emotionTagMode)
            .takeUnless { it == TtsEmotionTagger.MODE_OFF } ?: TtsEmotionTagger.MODE_ELEVENLABS
        val options = if (activeMode == TtsEmotionTagger.MODE_STYLE_VAR)
            styleOptions ?: engine?.emotionStyleOptions?.takeIf { it.isNotBlank() }.orEmpty() else ""
        fun safe(value: String) = AgentAuth.redactSecrets(value, apiKey, agentToken)
        val start = TimeSource.Monotonic.markNow()
        var tagged = 0
        fun result(error: String, items: List<Map<String, Any>> = emptyList()) = mapOf(
            "ok" to error.isEmpty(), "mode" to activeMode, "model" to safe(model),
            "reasoningEffort" to params.reasoningEffort, "latencyMs" to start.elapsedNow().inWholeMilliseconds,
            "taggedCount" to tagged, "totalCount" to paragraphs.size, "items" to items, "error" to error
        )
        if (url.isBlank() || apiKey.isBlank() || model.isBlank()) {
            return result("尚未配置 AI 情感打标 LLM（请先设置 ttsEmotionLlmUrl、ttsEmotionLlmApiKey、ttsEmotionLlmModel）")
        }
        return try {
            val chunks = paragraphs.map { TtsEmotionTagger.sanitizeChunk(it, activeMode) }
            val messages = listOf(
                mapOf("role" to "system", "content" to TtsEmotionTagger.buildSystemPrompt(activeMode, options)),
                mapOf("role" to "user", "content" to TtsEmotionTagger.buildUserPrompt("测试", chunks, 0))
            )
            val http = client().newBuilder().readTimeout(params.timeoutSec.toLong(), TimeUnit.SECONDS).build()
            val endpoint = TtsEmotionTagger.normalizeChatCompletionsUrl(url)
            val timeout = params.timeoutSec * 1000L
            val raw = withTimeoutOrNull(timeout) {
                suspend fun send(active: LlmParams): String {
                    val payload = TtsEmotionTagger.buildRequestPayload(model, messages, active)
                    val request = Request.Builder().url(endpoint).header("Authorization", "Bearer $apiKey")
                        .post(payload.toRequestBody("application/json".toMediaType())).build()
                    val call = http.newCall(request)
                    call.timeout().timeout((timeout - start.elapsedNow().inWholeMilliseconds).coerceAtLeast(1),
                        TimeUnit.MILLISECONDS)
                    return TtsEmotionTagger.awaitCompletion(call, MAX_RESPONSE_BYTES)
                }
                try {
                    send(params)
                } catch (e: IOException) {
                    if (e.message != "LLM HTTP 400" || params.reasoningEffort.isEmpty()) throw e
                    send(params.copy(reasoningEffort = ""))
                }
            } ?: return result("LLM 请求超时")
            val content = TtsEmotionTagger.parseCompletionResponse(raw).content
            val batch = TtsEmotionTagger.parseBatchContent(content, chunks, activeMode, options)
            val neutral = TtsEmotionTagger.defaultStyle(activeMode, options)
            val items = paragraphs.mapIndexed { index, text ->
                val chunk = batch[index]
                val styled = chunk?.speakText ?: chunks[index]
                val prefix = styled.removeSuffix(chunks[index]).trim()
                val tag = when (activeMode) {
                    TtsEmotionTagger.MODE_STYLE_VAR -> chunk?.speakStyle?.takeUnless { it == neutral }.orEmpty()
                    TtsEmotionTagger.MODE_MIMO -> prefix.removeSurrounding("<style>", "</style>")
                    else -> prefix.removeSurrounding("[", "]")
                }
                if (tag.isNotEmpty()) tagged++
                mapOf("index" to index, "text" to safe(text), "tag" to safe(tag), "styledText" to safe(styled))
            }
            result("", items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = if (e is IOException) e.message else null
            result(safe(message?.takeIf { it.isNotBlank() } ?: "LLM 请求失败").safePrefix(512))
        }
    }
}
