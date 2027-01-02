package io.legado.app.service

import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.http.newCallResponse
import io.legado.app.help.http.okHttpClient
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.jsonPath
import io.legado.app.utils.readString
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.decodeBase64
import java.io.IOException

object HttpTtsHelper {

    const val MAX_SPEAK_TEXT_LENGTH = 260
    const val DEFAULT_MAX_CHUNK_CHARS = MAX_SPEAK_TEXT_LENGTH
    const val MAX_RETRIES_PER_REQUEST = 3
    const val DEFAULT_READ_TIMEOUT_MS = 90_000L

    private const val MAX_AUDIO_BYTES = 15L * 1024 * 1024
    private val retryableStatusCodes = setOf(408, 429, 500, 502, 503, 504)

    private val base64JsonPaths = listOf(
        "$.choices[0].message.audio.data",
        "$.choices[0].audio.data",
        "$.choices[0].delta.audio.data",
        "$.message.audio.data",
        "$.audio.data",
        "$.audioContent",
        "$.audio_base64",
        "$.data.audio",
        "$.audio",
        "$.data",
    )

    private val urlJsonPaths = listOf(
        "$.output.audio.url",
        "$.audio_url",
        "$.audioUrl",
        "$.data.audio_url",
        "$.data.url",
        "$.url",
    )

    private val strongBreakChars = setOf('。', '！', '？', '!', '?', '\n', '；', ';')
    private val weakBreakChars = setOf('，', ',', '、', '：', ':', '…', '—', ' ')
    private val closingQuotes = setOf('”', '」', '』', '’', '"', '\'', '）', ')', '】', ']')

    sealed class AudioPayload {
        class Base64Bytes(val bytes: ByteArray) : AudioPayload()
        data class AudioUrl(val url: String) : AudioPayload()
    }

    /**
     * The consumer owns the successful body: buffer it here (inside the retry loop)
     * or hand its live stream to the player, which closes it after playback.
     */
    internal suspend fun <T> execute(
        httpTts: HttpTTS,
        speakText: String,
        speechRate: Int,
        speakStyle: String? = null,
        readTimeout: Long = DEFAULT_READ_TIMEOUT_MS,
        maxRetries: Int = MAX_RETRIES_PER_REQUEST,
        onRetry: ((String) -> Unit)? = null,
        consume: (ResponseBody, String) -> T
    ): T {
        val context = currentCoroutineContext()
        var attempt = 0
        while (true) {
            context.ensureActive()
            var response: Response? = null
            var waitMs: Long
            try {
                val request = AnalyzeUrl(
                    httpTts.url,
                    speakText = speakText,
                    speakSpeed = speechRate,
                    speakStyle = speakStyle,
                    source = httpTts,
                    readTimeout = readTimeout,
                    coroutineContext = context
                )
                response = request.getResponseAwait()
                context.ensureActive()
                val checkJs = httpTts.loginCheckJs
                if (!checkJs.isNullOrBlank()) {
                    val checked = request.evalJS(checkJs, response) as Response
                    if (checked !== response && checked.body !== response.body &&
                        checked.body.source() !== response.body.source()
                    ) {
                        response.close()
                    }
                    response = checked
                }
                if (response.isSuccessful) {
                    val audio = consumeResponse(response, httpTts.contentType, consume)
                    response = null
                    return audio
                }
                val code = response.code
                val snippet = response.errorSnippet()
                if (!isRetryableStatus(code) || attempt >= maxRetries) {
                    val detail = if (snippet.isNotEmpty()) "：$snippet" else ""
                    throw NoStackTraceException("TTS请求失败 (HTTP $code)$detail")
                }
                waitMs = computeRetryDelayMs(attempt, response.header("Retry-After"))
                onRetry?.invoke(
                    "TTS请求返回 HTTP $code，${waitMs}ms 后重试(${attempt + 1}/$maxRetries)" +
                        if (snippet.isNotEmpty()) "\n$snippet" else ""
                )
            } catch (e: IOException) {
                context.ensureActive()
                if (attempt >= maxRetries) throw e
                waitMs = computeRetryDelayMs(attempt)
                onRetry?.invoke(
                    "TTS网络异常(${e.javaClass.simpleName})，${waitMs}ms 后重试" +
                        "(${attempt + 1}/$maxRetries)\n${e.localizedMessage}"
                )
            } finally {
                response?.close()
            }
            attempt++
            delay(waitMs)
        }
    }

    private fun Response.errorSnippet(): String =
        runCatching { summarizeErrorBody(peekBody(1024).string()) }.getOrDefault("")

    private fun Response.mimeType() =
        header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()

    private suspend fun <T> consumeResponse(
        response: Response,
        expectedType: String?,
        consume: (ResponseBody, String) -> T
    ): T {
        val type = response.mimeType()
        if (type == "application/json" || type.startsWith("text/")) {
            val charset = response.body.contentType()?.charset() ?: Charsets.UTF_8
            val text = readBoundedBytes(response.body).toString(charset)
            return when (val payload = extractAudioPayload(text)) {
                is AudioPayload.Base64Bytes -> {
                    currentCoroutineContext().ensureActive()
                    consume(payload.bytes.toResponseBody(), "audio/mpeg")
                }

                is AudioPayload.AudioUrl -> {
                    currentCoroutineContext().ensureActive()
                    val download = okHttpClient.newCallResponse { url(payload.url) }
                    try {
                        if (!download.isSuccessful) {
                            throw NoStackTraceException(
                                "TTS音频链接下载失败 (HTTP ${download.code})：${download.errorSnippet()}"
                            )
                        }
                        consumeAudio(download, consume)
                    } catch (e: Throwable) {
                        download.close()
                        throw e
                    }
                }

                null -> throw NoStackTraceException(
                    "TTS返回非音频内容 ($type)：${summarizeErrorBody(text)}"
                )
            }
        }
        if (!expectedType.isNullOrBlank() && type.isNotEmpty() && !type.matches(expectedType.toRegex())) {
            throw NoStackTraceException("TTS服务器返回类型不匹配 ($type)：${response.errorSnippet()}")
        }
        return consumeAudio(response, consume)
    }

    private suspend fun <T> consumeAudio(response: Response, consume: (ResponseBody, String) -> T): T {
        currentCoroutineContext().ensureActive()
        return consume(response.body, response.mimeType())
    }

    internal fun readBoundedBytes(body: ResponseBody, maxBytes: Long = MAX_AUDIO_BYTES): ByteArray {
        body.use {
            if (body.contentLength() > maxBytes || body.source().request(maxBytes + 1)) {
                throw NoStackTraceException("TTS返回音频过大（超过 ${maxBytes / (1024 * 1024)}MB）")
            }
            return body.bytes()
        }
    }

    fun isRetryableStatus(statusCode: Int): Boolean {
        return statusCode in retryableStatusCodes
    }

    /**
     * Computes retry backoff in ms, honoring numeric Retry-After headers (capped at 15s).
     */
    fun computeRetryDelayMs(attempt: Int, retryAfterHeader: String? = null): Long {
        val headerSeconds = retryAfterHeader?.trim()?.toLongOrNull()
        if (headerSeconds != null && headerSeconds > 0) {
            return (headerSeconds * 1000L).coerceAtMost(15_000L)
        }
        val clampedAttempt = attempt.coerceIn(0, 4)
        return (800L shl clampedAttempt).coerceAtMost(8_000L)
    }

    /**
     * Produces a compact single-line summary of an error response body for logs and diagnostics.
     */
    fun summarizeErrorBody(body: String?, maxLen: Int = 220): String {
        if (body.isNullOrBlank()) return ""
        val collapsed = body.replace(Regex("\\s+"), " ").trim()
        return if (collapsed.length <= maxLen) {
            collapsed
        } else {
            collapsed.substring(0, maxLen) + "..."
        }
    }

    /**
     * Builds a cache key isolated by engine identity, URL, header, contentType, speed, and text.
     */
    fun buildCacheKey(
        chapterTitle: String?,
        engineId: Long?,
        url: String?,
        header: String?,
        contentType: String?,
        speechRate: Int,
        content: String,
    ): String {
        val titleHash = MD5Utils.md5Encode16(chapterTitle.orEmpty())
        val payloadHash = MD5Utils.md5Encode16(
            "${engineId ?: 0L}-|-${url.orEmpty()}-|-${header.orEmpty()}-|-${contentType.orEmpty()}-|-$speechRate-|-$content"
        )
        return "${titleHash}_${payloadHash}"
    }

    /**
     * Splits overly long paragraphs along natural sentence boundaries so cloud AI TTS endpoints
     * do not time out or degrade prosody, while keeping normal paragraphs intact.
     */
    fun splitLongSpeakText(
        text: String,
        maxChars: Int = MAX_SPEAK_TEXT_LENGTH,
    ): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (maxChars <= 0 || trimmed.length <= maxChars) return listOf(trimmed)

        val chunks = ArrayList<String>()
        var start = 0
        val n = trimmed.length
        while (start < n) {
            while (start < n && trimmed[start].isWhitespace()) start++
            if (start >= n) break
            if (n - start <= maxChars) {
                val tail = trimmed.substring(start).trim()
                if (tail.isNotEmpty()) chunks.add(tail)
                break
            }
            val limitEnd = start + maxChars
            val splitAt = findBestSplitPoint(trimmed, start, limitEnd)
            val piece = trimmed.substring(start, splitAt).trim()
            if (piece.isNotEmpty()) {
                chunks.add(piece)
            }
            start = splitAt
        }
        return chunks
    }

    private fun findBestSplitPoint(text: String, start: Int, limitEnd: Int): Int {
        val minPreferred = start + ((limitEnd - start) * 0.4).toInt()
        // 1. Prefer strong sentence boundary (。！？!?;；\n) near the end of window
        for (i in limitEnd - 1 downTo minPreferred) {
            if (text[i] in strongBreakChars) {
                return extendClosingQuotes(text, i + 1, limitEnd)
            }
        }
        // 2. Fallback to weak clause boundary (，,、：:…— )
        for (i in limitEnd - 1 downTo minPreferred) {
            if (text[i] in weakBreakChars) {
                return extendClosingQuotes(text, i + 1, limitEnd)
            }
        }
        // 3. Fallback to any strong boundary earlier in window
        for (i in minPreferred - 1 downTo start + 1) {
            if (text[i] in strongBreakChars) {
                return extendClosingQuotes(text, i + 1, limitEnd)
            }
        }
        // 4. Hard cut at limitEnd
        return limitEnd
    }

    private fun extendClosingQuotes(text: String, pos: Int, maxBound: Int): Int {
        var idx = pos
        while (idx < text.length && idx < maxBound + 3 && text[idx] in closingQuotes) {
            idx++
        }
        return idx
    }

    /**
     * Extracts either embedded base64 audio bytes or a downloadable audio URL from a JSON response.
     */
    fun extractAudioPayload(bodyString: String): AudioPayload? {
        val doc = kotlin.runCatching { jsonPath.parse(bodyString) }.getOrNull() ?: return null

        // Check URL fields first (URLs are unmistakable http(s) strings)
        for (path in urlJsonPaths) {
            val candidate = kotlin.runCatching { doc.readString(path) }.getOrNull()?.trim()
            if (!candidate.isNullOrBlank() &&
                (candidate.startsWith("http://", ignoreCase = true) ||
                    candidate.startsWith("https://", ignoreCase = true))
            ) {
                return AudioPayload.AudioUrl(candidate)
            }
        }

        // Check embedded base64 fields
        for (path in base64JsonPaths) {
            val raw = kotlin.runCatching { doc.readString(path) }.getOrNull()?.trim()
            if (raw.isNullOrBlank()) continue
            if (raw.startsWith("http://", ignoreCase = true) ||
                raw.startsWith("https://", ignoreCase = true)
            ) {
                return AudioPayload.AudioUrl(raw)
            }
            val payload = if (raw.startsWith("data:", ignoreCase = true)) {
                raw.substringAfter(',', "")
            } else {
                raw
            }.replace(Regex("\\s+"), "")
            if (payload.length < 32) continue
            val decoded = decodeBase64Flexible(payload) ?: continue
            if (decoded.size < 32) continue
            if (path == "$.data" && !looksLikeAudioBytes(decoded)) continue
            return AudioPayload.Base64Bytes(decoded)
        }
        return null
    }

    internal fun audioMime(bytes: ByteArray, headerMime: String?): String {
        if (bytes.isEmpty()) throw NoStackTraceException("TTS返回空音频")
        sniffAudioMime(bytes)?.let { return it }
        val audioType = headerMime?.takeIf { it.startsWith("audio/") }
        val prefix = bytes.decodeToString(endIndex = minOf(bytes.size, 512))
        // A bounded sample can end in the middle of a UTF-8 character.
        val sample = if (bytes.size > 512) prefix.removeSuffix("\uFFFD") else prefix
        val first = sample.firstOrNull { !it.isWhitespace() && it != '\uFEFF' }
        if ((audioType == null || first == '<' || first == '{' || first == '[') &&
            sample.all { it != '\uFFFD' && (!it.isISOControl() || it.isWhitespace()) }
        ) {
            throw NoStackTraceException("TTS返回非音频内容 (${headerMime.orEmpty()})")
        }
        return audioType ?: "audio/mpeg"
    }

    fun looksLikeAudioBytes(bytes: ByteArray): Boolean = sniffAudioMime(bytes) != null

    private fun sniffAudioMime(bytes: ByteArray): String? {
        val prefix = String(bytes, 0, minOf(bytes.size, 12), Charsets.ISO_8859_1)
        return when {
            prefix.startsWith("RIFF") && prefix.startsWith("WAVE", 8) -> "audio/wav"
            prefix.startsWith("OggS") -> "audio/ogg"
            prefix.startsWith("#!AMR\n") -> "audio/amr"
            prefix.startsWith("#!AMR-WB\n") -> "audio/amr-wb"
            prefix.startsWith("fLaC") -> "audio/flac"
            prefix.startsWith("ftyp", 4) -> "audio/mp4"
            prefix.startsWith("\u001A\u0045\u00DF\u00A3") -> "audio/webm"
            prefix.startsWith("ID3") -> "audio/mpeg"
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() -> {
                val second = bytes[1].toInt()
                when {
                    (second and 0xF6) == 0xF0 -> "audio/aac"
                    (second and 0xE0) == 0xE0 && (second and 0x06) != 0 -> "audio/mpeg"
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun decodeBase64Flexible(encoded: String): ByteArray? {
        val normalized = encoded.replace('-', '+').replace('_', '/')
        val padLen = (4 - (normalized.length % 4)) % 4
        val padded = if (padLen > 0) normalized + "=".repeat(padLen) else normalized
        return padded.decodeBase64()?.toByteArray()
    }
}
