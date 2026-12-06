package io.legado.app.service

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class HttpTtsHelperTest {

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
        assertArrayEquals(fakeAudio, (mimoPayload as HttpTtsHelper.AudioPayload.Base64Bytes).bytes)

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
