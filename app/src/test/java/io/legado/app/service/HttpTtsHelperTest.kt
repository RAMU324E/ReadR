package io.legado.app.service

import io.legado.app.exception.NoStackTraceException
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class HttpTtsHelperTest {

    @Test
    fun boundedReadChecksDeclaredAndChunkedLengths() {
        val bytes = "OggS".toByteArray()
        assertArrayEquals(bytes, HttpTtsHelper.readBoundedBytes(bytes.toResponseBody(), 4))
        assertThrows(NoStackTraceException::class.java) {
            HttpTtsHelper.readBoundedBytes(bytes.toResponseBody(), 3)
        }
        assertThrows(NoStackTraceException::class.java) {
            HttpTtsHelper.readBoundedBytes(Buffer().write(bytes).asResponseBody(), 3)
        }
    }

    @Test
    fun audioSignatureTakesPrecedenceOverMime() {
        assertEquals("audio/ogg", HttpTtsHelper.audioMime("OggS".toByteArray(), "audio/mpeg"))
        assertEquals("audio/aac", HttpTtsHelper.audioMime(byteArrayOf(-1, -15), null))
        assertEquals("audio/amr", HttpTtsHelper.audioMime("#!AMR\n".toByteArray(), null))
        assertEquals("audio/amr-wb", HttpTtsHelper.audioMime("#!AMR-WB\n".toByteArray(), "audio/mpeg"))
    }

    @Test
    fun unknownBinaryAudioUsesHeaderOrMpegFallback() {
        val bytes = byteArrayOf(1, 2, 0, -1)
        assertEquals("audio/pcm", HttpTtsHelper.audioMime(bytes, "audio/pcm"))
        assertEquals("audio/mpeg", HttpTtsHelper.audioMime(bytes, "application/octet-stream"))
    }

    @Test
    fun rejectsEmptyAudioAndTextErrors() {
        assertThrows(NoStackTraceException::class.java) {
            HttpTtsHelper.audioMime(byteArrayOf(), "audio/mpeg")
        }
        for (text in listOf("<html>", "  {\"error\":1}", "<?xml version=\"1.0\"?>", "请求失败".repeat(50))) {
            assertThrows(NoStackTraceException::class.java) {
                HttpTtsHelper.audioMime(text.toByteArray(), "application/octet-stream")
            }
        }
    }

    @Test
    fun retryPolicyClassifiesStatusAndBackoff() {
        assertTrue(HttpTtsHelper.isRetryableStatus(429))
        assertTrue(HttpTtsHelper.isRetryableStatus(502))
        assertTrue(HttpTtsHelper.isRetryableStatus(503))
        assertTrue(HttpTtsHelper.isRetryableStatus(504))
        assertFalse(HttpTtsHelper.isRetryableStatus(400))
        assertFalse(HttpTtsHelper.isRetryableStatus(401))
        assertFalse(HttpTtsHelper.isRetryableStatus(404))

        assertEquals(800L, HttpTtsHelper.computeRetryDelayMs(0))
        assertEquals(1600L, HttpTtsHelper.computeRetryDelayMs(1))
        assertEquals(3200L, HttpTtsHelper.computeRetryDelayMs(2))
        assertEquals(5000L, HttpTtsHelper.computeRetryDelayMs(0, "5"))
        assertEquals(15_000L, HttpTtsHelper.computeRetryDelayMs(0, "60"))
    }

    @Test
    fun cacheKeyIsolatesEngineHeaderAndContentType() {
        val k1 = HttpTtsHelper.buildCacheKey("Ch1", 1L, "https://tts.test/v1", "{\"Voice\":\"A\"}", "audio/wav", 10, "hello")
        val k2 = HttpTtsHelper.buildCacheKey("Ch1", 1L, "https://tts.test/v1", "{\"Voice\":\"B\"}", "audio/wav", 10, "hello")
        val k3 = HttpTtsHelper.buildCacheKey("Ch1", 2L, "https://tts.test/v1", "{\"Voice\":\"A\"}", "audio/wav", 10, "hello")
        assertNotEquals(k1, k2)
        assertNotEquals(k1, k3)
    }

    @Test
    fun splitLongSpeakTextRespectsSentenceBoundaries() {
        val shortText = "这是一段不超过限制的普通段落。"
        assertEquals(listOf(shortText), HttpTtsHelper.splitLongSpeakText(shortText, maxChars = 260))

        val sentence = "「这是一句完整的测试对话，用来检验长段落会自动按句末标点切开。」"
        val longParagraph = sentence.repeat(12)
        val chunks = HttpTtsHelper.splitLongSpeakText(longParagraph, maxChars = 120)
        assertTrue(chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue("Chunk unexpectedly long: ${chunk.length}", chunk.length <= 123)
            assertTrue("Chunk should end cleanly with quote: $chunk", chunk.endsWith("」"))
        }
        assertEquals(longParagraph, chunks.joinToString(""))
    }

    @Test
    fun extractAudioPayloadSupportsBase64AndUrls() {
        val fakeAudio = ByteArray(64) { (it + 1).toByte() }
        val b64 = Base64.getEncoder().encodeToString(fakeAudio)

        val mimoJson = """{"choices":[{"message":{"audio":{"data":"$b64"}}}]}"""
        val mimoPayload = HttpTtsHelper.extractAudioPayload(mimoJson)
        assertTrue(mimoPayload is HttpTtsHelper.AudioPayload.Base64Bytes)
        val decoded = (mimoPayload as HttpTtsHelper.AudioPayload.Base64Bytes).bytes
        assertArrayEquals(fakeAudio, decoded)
        assertEquals("audio/mpeg", HttpTtsHelper.audioMime(decoded, null))

        val googleJson = """{"audioContent":"data:audio/mp3;base64,$b64"}"""
        val googlePayload = HttpTtsHelper.extractAudioPayload(googleJson)
        assertTrue(googlePayload is HttpTtsHelper.AudioPayload.Base64Bytes)
        assertArrayEquals(fakeAudio, (googlePayload as HttpTtsHelper.AudioPayload.Base64Bytes).bytes)

        val urlJson = """{"output":{"audio":{"url":"https://cdn.example.com/audio/123.wav"}}}"""
        val urlPayload = HttpTtsHelper.extractAudioPayload(urlJson)
        assertEquals(
            HttpTtsHelper.AudioPayload.AudioUrl("https://cdn.example.com/audio/123.wav"),
            urlPayload
        )

        val urlSafeB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(fakeAudio)
        val urlSafeJson = """{"audio_base64":"$urlSafeB64"}"""
        val urlSafePayload = HttpTtsHelper.extractAudioPayload(urlSafeJson)
        assertTrue(urlSafePayload is HttpTtsHelper.AudioPayload.Base64Bytes)
        assertArrayEquals(fakeAudio, (urlSafePayload as HttpTtsHelper.AudioPayload.Base64Bytes).bytes)

        val errorJson = """{"error":{"message":"rate limit exceeded"},"data":"ok"}"""
        assertNull(HttpTtsHelper.extractAudioPayload(errorJson))
    }
}
