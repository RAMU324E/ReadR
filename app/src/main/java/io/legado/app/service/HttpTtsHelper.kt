package io.legado.app.service

import io.legado.app.utils.MD5Utils
import io.legado.app.utils.jsonPath
import io.legado.app.utils.readString
import okio.ByteString.Companion.decodeBase64

/**
 * Pure helpers for HTTP TTS resilience: status/retry policy, cache key isolation,
 * long-paragraph sentence splitting, and JSON audio/URL payload extraction.
 */
object HttpTtsHelper {

    const val DEFAULT_MAX_CHUNK_CHARS = 260
    const val MAX_RETRIES_PER_REQUEST = 3
    const val DEFAULT_READ_TIMEOUT_MS = 90_000L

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
        maxChars: Int = DEFAULT_MAX_CHUNK_CHARS,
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
            return AudioPayload.Base64Bytes(decoded)
        }
        return null
    }

    private fun decodeBase64Flexible(encoded: String): ByteArray? {
        val normalized = encoded.replace('-', '+').replace('_', '/')
        val padLen = (4 - (normalized.length % 4)) % 4
        val padded = if (padLen > 0) normalized + "=".repeat(padLen) else normalized
        return padded.decodeBase64()?.toByteArray()
    }
}
