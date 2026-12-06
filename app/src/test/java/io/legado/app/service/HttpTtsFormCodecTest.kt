package io.legado.app.service

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpTtsFormCodecTest {

    @Test
    fun parseAndBuild_xAiPostJson_roundTripsCleanly() {
        val rawUrl = """https://api.x.ai/v1/tts,{"method":"POST","body":{"text":"{{speakText}}","voice_id":"eve","language":"zh"}}"""
        val rawHeader = """{"Authorization":"Bearer sk-test-123","Content-Type":"application/json"}"""

        val form = HttpTtsFormCodec.parse(rawUrl, rawHeader, "audio/mpeg")
        assertFalse(form.isComplexRaw)
        assertEquals("https://api.x.ai/v1/tts", form.endpoint)
        assertEquals(HttpTtsFormCodec.HttpMethod.POST, form.method)
        assertEquals(HttpTtsFormCodec.AuthMode.BEARER, form.authMode)
        assertEquals("sk-test-123", form.apiKey)
        assertEquals("", form.extraHeadersJson)
        assertTrue(form.body.contains("\n"))
        assertTrue(form.body.contains("{{speakText}}"))

        val (builtUrl, builtHeader) = HttpTtsFormCodec.build(form)
        assertTrue(builtUrl.startsWith("https://api.x.ai/v1/tts,{"))
        val opt = JsonParser.parseString(builtUrl.substringAfter(",")).asJsonObject
        assertEquals("POST", opt.get("method").asString)
        assertEquals("eve", opt.getAsJsonObject("body").get("voice_id").asString)
        assertEquals("{{speakText}}", opt.getAsJsonObject("body").get("text").asString)

        val hdr = JsonParser.parseString(builtHeader).asJsonObject
        assertEquals("Bearer sk-test-123", hdr.get("Authorization").asString)
        assertEquals("application/json", hdr.get("Content-Type").asString)
    }

    @Test
    fun parseAndBuild_apiKeyHeader_preservesCustomHeaders() {
        val rawUrl = """https://example.com/v1/chat/completions,{"method":"POST","body":{"model":"mimo-v2-tts","messages":[{"role":"assistant","content":"{{speakText}}"}]}}"""
        val rawHeader = """{"api-key":"my-mimo-key","Content-Type":"application/json","X-Trace":"abc"}"""

        val form = HttpTtsFormCodec.parse(rawUrl, rawHeader, "audio/wav")
        assertEquals(HttpTtsFormCodec.AuthMode.API_KEY, form.authMode)
        assertEquals("my-mimo-key", form.apiKey)
        assertTrue(form.extraHeadersJson.contains("X-Trace"))

        val (_, builtHeader) = HttpTtsFormCodec.build(form)
        val hdr = JsonParser.parseString(builtHeader).asJsonObject
        assertEquals("my-mimo-key", hdr.get("api-key").asString)
        assertEquals("abc", hdr.get("X-Trace").asString)
        assertEquals("application/json", hdr.get("Content-Type").asString)
    }

    @Test
    fun parseAndBuild_simpleGetUrl_omitsOptionJson() {
        val rawUrl = "https://example.com/tts?text={{java.encodeURI(speakText)}}&speed={{speakSpeed}}"
        val form = HttpTtsFormCodec.parse(rawUrl, null, "audio/mpeg")
        assertEquals(HttpTtsFormCodec.HttpMethod.GET, form.method)
        assertEquals(rawUrl, form.endpoint)
        assertEquals("", form.body)
        assertEquals(HttpTtsFormCodec.AuthMode.NONE, form.authMode)

        val (builtUrl, builtHeader) = HttpTtsFormCodec.build(form)
        assertEquals(rawUrl, builtUrl)
        assertNull(builtHeader)
    }

    @Test
    fun parse_jsScriptUrl_fallsBackToComplexRawMode() {
        val rawUrl = "@js:'https://example.com/tts?t=' + speakText"
        val form = HttpTtsFormCodec.parse(rawUrl, null, "audio/wav")
        assertTrue(form.isComplexRaw)
    }

    @Test
    fun parseAndBuild_unquotedJsonStringifyExpression_roundTripsCleanly() {
        val rawUrl = """https://api.x.ai/v1/tts,{"method":"POST","body":{"text":{{JSON.stringify(speakText)}},"voice_id":"eve","language":"auto"}}"""
        val rawHeader = """{"Authorization":"Bearer sk-xyz","Content-Type":"application/json"}"""

        val form = HttpTtsFormCodec.parse(rawUrl, rawHeader, "audio/mpeg")
        assertFalse(form.isComplexRaw)
        assertEquals("https://api.x.ai/v1/tts", form.endpoint)
        assertEquals(HttpTtsFormCodec.AuthMode.BEARER, form.authMode)
        assertEquals("sk-xyz", form.apiKey)
        assertTrue(form.body.contains(""""text": {{JSON.stringify(speakText)}}"""))

        val (builtUrl, builtHeader) = HttpTtsFormCodec.build(form)
        assertEquals(rawUrl, builtUrl)
        val hdr = JsonParser.parseString(builtHeader).asJsonObject
        assertEquals("Bearer sk-xyz", hdr.get("Authorization").asString)
        assertEquals("application/json", hdr.get("Content-Type").asString)

        val pretty = HttpTtsFormCodec.formatJsonPretty("""{"text":{{JSON.stringify(speakText)}},"voice":"a"}""")
        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("{{JSON.stringify(speakText)}}"))
    }

    @Test
    fun parse_stringifiedJsonBody_prettyPrintsBody() {
        val rawUrl = """http://192.168.1.2:8000/v1/tts,{"method":"POST","body":"{\"text\":\"{{speakText}}\",\"voice_id\":\"ryza\"}"}"""
        val form = HttpTtsFormCodec.parse(rawUrl, """{"Content-Type":"application/json"}""", "audio/wav")
        assertFalse(form.isComplexRaw)
        assertTrue(form.body.contains("\"voice_id\": \"ryza\""))
    }
}
