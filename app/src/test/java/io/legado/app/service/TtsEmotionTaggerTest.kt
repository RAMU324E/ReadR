package io.legado.app.service

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.CookieManager
import io.legado.app.help.storage.BackupConfig
import io.legado.app.service.TtsEmotionTagger.MODE_ELEVENLABS
import io.legado.app.service.TtsEmotionTagger.MODE_MIMO
import io.legado.app.service.TtsEmotionTagger.MODE_STYLE_VAR
import io.legado.app.service.TtsEmotionTagger.TaggedChunk
import io.readr.app.translate.model.GlossaryEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.regex.Pattern

class TtsEmotionTaggerTest {
    @After
    fun clearCache() = TtsEmotionTagger.clearCache()

    @Test
    fun normalizesChatUrls() {
        val endpoint = "https://x/v1/chat/completions"
        for (url in listOf("https://x", "https://x/v1/", "$endpoint///")) {
            assertEquals(endpoint, TtsEmotionTagger.normalizeChatCompletionsUrl(url))
        }
        assertEquals("https://x/custom/chat/completions",
            TtsEmotionTagger.normalizeChatCompletionsUrl(" https://x/custom/chat/completions/ "))
        val query = "?api-version=2024-10-21&route=a%2Fb&route=c+d"
        for (base in listOf("proxy%2Ftenant/", "proxy%2Ftenant/v1", "proxy%2Ftenant/v1/chat/completions/")) {
            assertEquals("https://x/proxy%2Ftenant/v1/chat/completions$query",
                TtsEmotionTagger.normalizeChatCompletionsUrl("https://x/$base$query"))
        }
    }

    @Test
    fun sessionSkipsClearedOrDisabledConfigurationAfterChapterSplit() = runBlocking {
        val prefs = mutableMapOf<String, Any>(
            PreferKey.ttsEmotionLlmUrl to "https://llm.test",
            PreferKey.ttsEmotionLlmModel to "test"
        )
        fun start(snapshot: TtsEmotionTagger.LlmSnapshot) = TtsEmotionTagger.SessionTagger(
            listOf("正文"), "Chapter", MODE_ELEVENLABS, "", this, params = snapshot
        )
        val initial = TtsEmotionTagger.LlmSnapshot(prefs)
        assertTrue(initial.canTag(MODE_ELEVENLABS))
        for (url in listOf("", "  ", "invalid")) {
            prefs[PreferKey.ttsEmotionLlmUrl] = url
            assertNull(start(TtsEmotionTagger.LlmSnapshot(prefs)))
        }
        prefs[PreferKey.ttsEmotionLlmUrl] = initial.url
        prefs[PreferKey.ttsEmotionLlmModel] = " "
        assertNull(start(TtsEmotionTagger.LlmSnapshot(prefs)))
        prefs[PreferKey.ttsEmotionLlmModel] = initial.model
        prefs[PreferKey.ttsEmotionEnabled] = false
        assertNull(start(TtsEmotionTagger.LlmSnapshot(prefs)))
        assertTrue(start(initial) != null)
    }

    @Test
    fun editedKeyIsOnlyValidForItsLastOrigin() {
        val keyEditOrigin = "https://a.test/v1"
        assertTrue(TtsEmotionTagger.sameLlmOrigin(keyEditOrigin, "https://a.test:443/custom"))
        for (url in listOf("", "https://b.test/v1", "https://a.test:8443", "http://a.test")) {
            assertFalse(TtsEmotionTagger.sameLlmOrigin(keyEditOrigin, url))
        }
    }

    @Test
    fun localSessionTagsWithoutAuthorization() = runBlocking {
        val base = "http://127.0.0.1:8080"
        assertTrue(TtsEmotionTagger.isConfigured(base, "test"))
        val requests = mutableListOf<Request>()
        val tagger = session(endpoint = base) {
            requests += it
            response("""{"items":[{"id":0,"head":"段落","tag":"sad"}]}""")
        }
        assertEquals(TaggedChunk("[sad] 段落1"), tagger.resolveChunk(1))
        assertTrue(requests.isNotEmpty())
        assertTrue(requests.all { it.header("Authorization") == null })
    }

    @Test
    fun sanitizationAndChunkBudget() {
        val original = "(aside) [sad] hello"
        assertEquals("(aside) 【sad】 hello", TtsEmotionTagger.sanitizeChunk(original, MODE_ELEVENLABS))
        assertEquals("【aside】 【sad】 hello", TtsEmotionTagger.sanitizeChunk(original, MODE_MIMO))
        assertEquals("【旁白】你好", TtsEmotionTagger.sanitizeChunk("（旁白）你好", MODE_MIMO))
        assertEquals("《style》危险《/style》文本", TtsEmotionTagger.sanitizeChunk("<style>危险</style>文本", MODE_MIMO))
        assertEquals(original, TtsEmotionTagger.sanitizeChunk(original, MODE_STYLE_VAR))
        assertEquals(original, TtsEmotionTagger.sanitizeChunk(original, "off"))
        val chunks = HttpTtsHelper.splitLongSpeakText("甲".repeat(229) + "。”」』接下来", maxChars = 230)
        for (chunk in chunks) {
            val result = TtsEmotionTagger.assembleTaggedChunk(chunk, MODE_ELEVENLABS, "", "laughs softly, sarcastic")
            assertTrue(result.speakText.startsWith("[laughs softly, sarcastic] "))
            assertTrue(result.speakText.length <= 260)
        }
    }

    @Test
    fun productionRegexCompilesWithoutIcuBraceHazards() {
        // JVM Pattern tolerates some unmatched braces that Android ICU rejects.
        val regex = TtsEmotionTagger.thinkBlock
        assertFalse('}' in regex.pattern)
        assertTrue(Pattern.compile(regex.pattern, regex.toPattern().flags()).matcher("<THINK>\nx</think>").matches())
        val content = "<THINK>\n{\"items\":[1]}</think>" + "```json\n{\"items\":[]}\n```"
        assertEquals("""{"items":[]}""", TtsEmotionTagger.extractJsonObject(content))
    }

    @Test
    fun verifiesLocalIntegerIdsAndAnchors() {
        val batch = listOf("你好世界", "再见世界", "你好朋友", "独", "结束")
        val parsed = TtsEmotionTagger.parseBatchContent(
            """
            {"items":[
              {"id":-1,"head":"你好","tag":"sad"},
              {"id":5,"head":"结束","tag":"sad"},
              {"id":1,"head":"你好","tag":"angry"},
              {"id":0,"head":"你","tag":"sad"},
              {"id":"0","head":"你好","tag":"sad"},
              {"id":0.5,"head":"你好","tag":"sad"},
              {"id":4294967296,"head":"你好","tag":"sad"},
              {"id":2,"head":"你好","tag":"sad"},
              {"id":2,"head":"你好","tag":"angry"},
              {"id":3,"head":"独","tag":"quietly"},
              {"id":4,"head":"结， 束","tag":"sad"}
            ]}
            """.trimIndent(), batch, MODE_ELEVENLABS, ""
        )
        assertEquals(mapOf(3 to TaggedChunk("[quietly] 独"), 4 to TaggedChunk("[sad] 结束")), parsed)
        assertTrue(TtsEmotionTagger.anchorMatches("他说：你好世界", "你好世"))
        assertFalse(TtsEmotionTagger.anchorMatches("他说：你好世界", "你好"))
        assertFalse(TtsEmotionTagger.anchorMatches("。", "。"))
    }

    @Test
    fun validatesModeTagsAndExactStyleChoices() {
        fun tag(mode: String, value: String, options: String = "") =
            TtsEmotionTagger.assembleTaggedChunk("hello", mode, options, value)
        assertEquals(TaggedChunk("[sad, invalid] hello"), tag(MODE_ELEVENLABS, " Sad, invalid, angry, softly"))
        assertEquals(TaggedChunk("[unknown] hello"), tag(MODE_ELEVENLABS, "unknown"))
        assertEquals(TaggedChunk("hello"), tag(MODE_ELEVENLABS, "轻声"))
        assertEquals(TaggedChunk("[whispers, trembling] hello"), tag(MODE_ELEVENLABS, "whispers, trembling"))
        assertEquals(TaggedChunk("[whispers] hello"), tag(MODE_ELEVENLABS, "[whispers]"))
        assertEquals(TaggedChunk("[panting] hello"), tag(MODE_ELEVENLABS, "panting"))
        assertEquals(TaggedChunk("[clears throat] hello"), tag(MODE_ELEVENLABS, "clears throat"))
        assertEquals(TaggedChunk("[shyly, breathless] hello"), tag(MODE_ELEVENLABS, "shyly, breathless"))
        assertEquals(TaggedChunk("[restrained, drained] hello"), tag(MODE_ELEVENLABS, "restrained, drained"))
        assertEquals(TaggedChunk("hello"), tag(MODE_ELEVENLABS, "a".repeat(33)))
        assertEquals(TaggedChunk("hello"), tag(MODE_ELEVENLABS, "sad\nangry"))
        assertEquals(TaggedChunk("hello"), tag(MODE_ELEVENLABS, "sad[angry]"))
        assertEquals(TaggedChunk("hello"), tag(MODE_ELEVENLABS, "door slams"))
        assertEquals(TaggedChunk("hello"), tag(MODE_ELEVENLABS, "applause"))
        fun mimo(value: String) = TtsEmotionTagger.assembleTaggedChunk("你好", MODE_MIMO, "", value)
        assertEquals(TaggedChunk("hello"), tag(MODE_MIMO, "轻声"))
        assertEquals(TaggedChunk("<style>轻声</style>你好"), mimo("[轻\n声]"))
        assertEquals(TaggedChunk("<style>轻声、紧张旁白</style>你好"), mimo("<style>轻声、紧张</style>[旁白]"))
        assertEquals(TaggedChunk("<style>耳语、极轻声、紧张害怕</style>你好"), mimo("耳语、极轻声、紧张害怕"))
        assertEquals(TaggedChunk("你好"), mimo("whispers"))
        assertEquals(TaggedChunk("你好"), mimo("whispers、轻声"))
        assertEquals(TaggedChunk("你好"), mimo("甲".repeat(25)))
        val options = "开心, calm，Alice's voice;冷静\n小声"
        assertEquals(TaggedChunk("hello", "Alice's voice"), tag(MODE_STYLE_VAR, "Alice's voice", options))
        for (invalid in listOf("sad", "Calm", "\"calm\"", "ca\nlm")) {
            assertEquals(TaggedChunk("hello", "开心"), tag(MODE_STYLE_VAR, invalid, options))
        }
        assertEquals(TaggedChunk("hello", "轻声耳语"), tag(MODE_STYLE_VAR, "\"轻声\n耳语\""))
        assertEquals(TaggedChunk("hello"), tag(MODE_STYLE_VAR, "甲".repeat(41)))
    }

    @Test
    fun codecRoundTripsElevenLabsPost() {
        val preset = HttpTtsFormCodec.presets.single { it.label == "ElevenLabs v4 Turbo" }.state
        assertEquals(HttpTtsFormCodec.AuthMode.XI_API_KEY, preset.authMode)
        assertEquals("audio/mpeg", preset.contentType)
        val (url, header) = HttpTtsFormCodec.build(preset.copy(apiKey = "fixture"))
        assertTrue(url.startsWith(preset.endpoint + """,{"method":"POST","body":{"""))
        assertTrue(url.contains("{{JSON.stringify(speakText)}}"))
        assertTrue(url.contains("eleven_v4_turbo"))
        val headers = requireNotNull(header)
        assertEquals("fixture", JsonParser.parseString(headers).asJsonObject.get("xi-api-key").asString)
        val parsed = HttpTtsFormCodec.parse(url, headers.replace("xi-api-key", "Xi-Api-Key"), preset.contentType)
        assertEquals(preset.authMode, parsed.authMode)
        assertEquals("fixture", parsed.apiKey)
    }

    @Test
    fun credentialsStayOnTheirOriginAndOutOfBackups() {
        val credentials = mapOf("Xi-Api-Key" to "fixture")
        assertEquals(credentials, CookieManager.sourceHeaders(credentials, "https://x", "https://x/path"))
        assertTrue(CookieManager.sourceHeaders(credentials, "https://x", "https://x:8443").isEmpty())
        assertFalse(BackupConfig.keyIsNotIgnore(PreferKey.ttsEmotionLlmApiKey))
    }

    @Test
    fun promptsIncludeOutputSchemaModeRulesAndCandidates() {
        val eleven = TtsEmotionTagger.buildSystemPrompt(MODE_ELEVENLABS, "")
        assertTrue(eleven.contains("open-ended concise English Audio Tags"))
        assertTrue(eleven.contains("clears throat") && eleven.contains("<= 27"))
        assertTrue(eleven.contains("door slams") && eleven.contains("applause"))
        assertTrue(eleven.contains("""{"items":[{"id":0,"head":"开头","tag":"..."}]}"""))
        assertFalse(eleven.contains("\\n") || eleven.contains("\\\""))
        val mimo = TtsEmotionTagger.buildSystemPrompt(MODE_MIMO, "")
        assertTrue(mimo.contains("轻声、紧张") && mimo.contains("惊恐、颤抖") && mimo.contains("<= 20"))
        val choices = TtsEmotionTagger.buildSystemPrompt(MODE_STYLE_VAR, "开心, 冷静，low;warm\nsoft")
        assertTrue(choices.contains("""["开心","冷静","low","warm","soft"]"""))
        assertTrue(choices.contains("ONLY one exact"))
        val free = TtsEmotionTagger.buildSystemPrompt(MODE_STYLE_VAR, "")
        assertTrue(free.contains("Chinese") && free.contains("<= 30"))
    }

    @Test
    fun defaultStyleDependsOnlyOnStyleVarCandidates() {
        assertEquals("zh_succubus_qwen_vivid", TtsEmotionTagger.defaultStyle(
            MODE_STYLE_VAR, "zh_succubus_qwen_vivid, zh_succubus_qwen_gentle"
        ))
        assertEquals("", TtsEmotionTagger.defaultStyle(MODE_STYLE_VAR, ""))
        assertEquals("", TtsEmotionTagger.defaultStyle(MODE_MIMO, "voice_a, voice_b"))
        assertEquals("", TtsEmotionTagger.defaultStyle(MODE_ELEVENLABS, "voice_a"))
        assertEquals("", TtsEmotionTagger.defaultStyle("off", "voice_a"))
    }

    @Test
    fun modeShortLabelsStayJvmPure() {
        assertEquals("11Labs", TtsEmotionTagger.modeShortLabel(MODE_ELEVENLABS))
        assertEquals("MiMo", TtsEmotionTagger.modeShortLabel(MODE_MIMO))
        assertEquals("风格", TtsEmotionTagger.modeShortLabel(MODE_STYLE_VAR))
        assertEquals("", TtsEmotionTagger.modeShortLabel("off"))
    }

    @Test
    fun styleVarCandidatesSurviveNeutralInvalidImmediateAndFailureFallbacks() = runBlocking {
        val options = "voice_default, voice_gentle"
        assertEquals(
            TaggedChunk("hello", "voice_default"),
            TtsEmotionTagger.assembleTaggedChunk("hello", MODE_STYLE_VAR, options, null)
        )
        assertEquals(
            TaggedChunk("hello", "voice_default"),
            TtsEmotionTagger.assembleTaggedChunk("hello", MODE_STYLE_VAR, options, "invalid")
        )

        val immediate = TtsEmotionTagger.SessionTagger(
            chunks = listOf("hello", "world"), chapterTitle = "Style", mode = MODE_STYLE_VAR,
            styleOptions = options, scope = this, model = "test", baseUrl = "https://style.test",
            apiKey = "",
            params = TtsEmotionTagger.LlmParams(),
            send = { response("{\"items\":[]}") }
        )
        assertEquals(TaggedChunk("hello", "voice_default"), immediate.resolveChunk(0))

        val omitted = TtsEmotionTagger.SessionTagger(
            chunks = listOf("hello", "world"), chapterTitle = "Style", mode = MODE_STYLE_VAR,
            styleOptions = options, scope = this, model = "test", baseUrl = "https://style.test/2",
            apiKey = "",
            params = TtsEmotionTagger.LlmParams(),
            send = { response("{\"items\":[]}") }
        )
        assertEquals(TaggedChunk("world", "voice_default"), omitted.resolveChunk(1))

        val failed = TtsEmotionTagger.SessionTagger(
            chunks = listOf("hello", "world"), chapterTitle = "Style", mode = MODE_STYLE_VAR,
            styleOptions = options, scope = this, model = "test", baseUrl = "https://style.test/3",
            apiKey = "",
            params = TtsEmotionTagger.LlmParams(),
            send = { throw IOException("offline") }
        )
        assertEquals(TaggedChunk("world", "voice_default"), failed.resolveChunk(1))

        val freeform = TtsEmotionTagger.SessionTagger(
            chunks = listOf("hello"), chapterTitle = "Style", mode = MODE_STYLE_VAR,
            styleOptions = "", scope = this, model = "test", baseUrl = "https://style.test/4",
            apiKey = "",
            params = TtsEmotionTagger.LlmParams(),
            send = { throw IOException("offline") }
        )
        assertEquals(TaggedChunk("hello", ""), freeform.resolveChunk(0))
    }

    private fun response(content: String): String {
        val message = mapOf("content" to content, "reasoning_content" to """{"items":[]}""")
        return Gson().toJson(mapOf("choices" to listOf(mapOf("message" to message))))
    }

    private fun CoroutineScope.session(
        chapter: String = "Chapter",
        endpoint: String = "https://relay.test",
        predownload: Boolean = false,
        mode: String = MODE_ELEVENLABS,
        styleOptions: String = "",
        send: suspend (Request) -> String
    ) = TtsEmotionTagger.SessionTagger(
        chunks = List(101) { "段落$it" }, chapterTitle = chapter, mode = mode,
        styleOptions = styleOptions, scope = this, model = "test", baseUrl = endpoint,
        apiKey = "", params = TtsEmotionTagger.LlmParams(), predownload = predownload, send = send
    )

    @Test
    fun firstAudioDoesNotAwaitBatchAndReopensStayFrozen() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val session = session {
            calls++
            release.await()
            response("""{"items":[{"id":0,"head":"段落","tag":"sad"},{"id":1,"head":"段落","tag":"angry"}]}""")
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { session.resolveChunk(0) }
        assertTrue(first.isCompleted)
        val original = first.await()
        assertEquals(TaggedChunk("段落0"), original)
        val early = session.resolveChunk(2, isFirstParagraph = true)
        assertEquals(TaggedChunk("段落2"), early)
        val a = async(start = CoroutineStart.UNDISPATCHED) { session.resolveChunk(1) }
        val b = async(start = CoroutineStart.UNDISPATCHED) { session.resolveChunk(1) }
        yield()
        assertEquals(1, calls)
        release.complete(Unit)
        assertEquals(TaggedChunk("[sad] 段落1"), a.await())
        assertSame(a.await(), b.await())
        assertSame(original, session.resolveChunk(0))
        assertSame(early, session.resolveChunk(2))
    }

    @Test
    fun prefetchUsesLocalIdsAndReadOnlyContextAcrossBoundaries() = runBlocking {
        val requests = mutableListOf<String>()
        val session = session { request ->
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            requests.add(buffer.readUtf8())
            response("""{"items":[{"id":0,"head":"段落","tag":"warmly"}]}""")
        }
        assertEquals("[warmly] 段落1", session.resolveChunk(1).speakText)
        session.resolveChunk(19)
        yield()
        assertEquals(1, requests.size)
        session.resolveChunk(20)
        yield()
        assertEquals(2, requests.size)
        val payload = JsonParser.parseString(requests.last()).asJsonObject
        assertEquals(setOf("model", "messages"), payload.keySet())
        val prompt = payload.getAsJsonArray("messages")[1].asJsonObject.get("content").asString
        val input = JsonParser.parseString(prompt).asJsonObject
        assertEquals("Chapter", input.get("chapterTitle").asString)
        assertEquals((0..30).map { "段落$it" }, input.getAsJsonArray("contextBefore").map { it.asString })
        assertEquals((61..85).map { "段落$it" }, input.getAsJsonArray("contextAfter").map { it.asString })
        val recentTags = input.getAsJsonArray("recentTags")
        assertEquals(1, recentTags.size())
        assertEquals(-30, recentTags[0].asJsonObject.get("offset").asInt)
        assertEquals("warmly", recentTags[0].asJsonObject.get("tag").asString)
        val items = input.getAsJsonArray("items")
        assertEquals((0..29).toList(), items.map { it.asJsonObject.get("id").asInt })
        assertEquals("段落31", items[0].asJsonObject.get("text").asString)
        assertEquals("[warmly] 段落31", session.resolveChunk(31).speakText)
        assertEquals(2, requests.size)
    }

    @Test
    fun malformedBatchesNeverSeedCacheAndBreakerIsSessionLocal() = runBlocking {
        val invalid = listOf("not json", "{items:[]}", "{}", """{"items":null}""", """{"items":{}}""")
        for (content in invalid) {
            assertThrows(IOException::class.java) {
                TtsEmotionTagger.parseBatchContent(content, listOf("段落"), MODE_ELEVENLABS, "")
            }
        }
        var calls = 0
        val failed = session {
            calls++
            when (calls) {
                1 -> response("{}")
                2 -> response("not json")
                else -> throw IOException("timeout")
            }
        }
        for (index in listOf(1, 31, 61, 91)) {
            assertEquals(TaggedChunk("段落$index"), failed.resolveChunk(index))
        }
        assertEquals(3, calls)
        val retry = session {
            response("""{"items":[{"id":0,"head":"段落","tag":"sad"}]}""")
        }
        assertEquals("[sad] 段落1", retry.resolveChunk(1).speakText)
    }

    @Test
    fun predownloadSeedsNeutralAndExpressiveChunksOnlyForMatchingChapterAndEndpoint() = runBlocking {
        var calls = 0
        val send: suspend (Request) -> String = {
            calls++
            response("""{"items":[{"id":0,"head":"段落","tag":"excited"}]}""")
        }
        val next = session(predownload = true, send = send)
        val first = next.resolveChunk(0)
        assertEquals(TaggedChunk("[excited] 段落0"), first)
        val replay = session(endpoint = "https://relay.test/v1/", send = send)
        assertEquals(TaggedChunk("段落1"), replay.resolveChunk(1))
        assertEquals(1, calls)
        assertEquals(first, replay.resolveChunk(0))
        yield()
        // Playback also requests the uncovered last item of its 1..30 window.
        assertEquals(2, calls)
        session(chapter = "Other", send = send).resolveChunk(1)
        session(endpoint = "https://other.test", send = send).resolveChunk(1)
        assertEquals(4, calls)
    }

    @Test
    fun llmParamsNormalizeAndValidate() {
        assertEquals("low", TtsEmotionTagger.normalizeReasoningEffort(" LOW "))
        assertEquals("", TtsEmotionTagger.normalizeReasoningEffort("x"))
        assertEquals(0, TtsEmotionTagger.parseMaxTokens(""))
        assertEquals(4096, TtsEmotionTagger.parseMaxTokens("4096"))
        assertEquals(null, TtsEmotionTagger.parseMaxTokens("255"))
        assertEquals(null, TtsEmotionTagger.parseMaxTokens("oops"))
        assertEquals(true to null, TtsEmotionTagger.parseTemperatureInput(" "))
        assertEquals(true to 0.3, TtsEmotionTagger.parseTemperatureInput("0.3"))
        assertEquals(false to null, TtsEmotionTagger.parseTemperatureInput("NaN"))
        assertEquals(false to null, TtsEmotionTagger.parseTemperatureInput("2.1"))
        assertEquals(45, TtsEmotionTagger.parseTimeoutSec(""))
        assertEquals(60, TtsEmotionTagger.parseTimeoutSec("60"))
        assertEquals(null, TtsEmotionTagger.parseTimeoutSec("9"))
    }

    @Test
    fun requestPayloadOmitsDefaultsAndIncludesConfiguredValues() {
        val messages = listOf(mapOf("role" to "user", "content" to "hello"))
        val defaults = JsonParser.parseString(
            TtsEmotionTagger.buildRequestPayload("m", messages, TtsEmotionTagger.LlmParams())
        ).asJsonObject
        assertEquals(setOf("model", "messages"), defaults.keySet())
        val configured = JsonParser.parseString(
            TtsEmotionTagger.buildRequestPayload(
                "m", messages,
                TtsEmotionTagger.LlmParams("low", 4096, 0.3, 60)
            )
        ).asJsonObject
        assertEquals("low", configured.get("reasoning_effort").asString)
        assertEquals(4096, configured.get("max_tokens").asInt)
        assertEquals(0.3, configured.get("temperature").asDouble, 0.0)
    }

    @Test
    fun completionResponseReportsReasoningAndStripsThinkBlocks() {
        val parsed = TtsEmotionTagger.parseCompletionResponse(
            """{"choices":[{"finish_reason":"stop","message":{"content":"<think>x</think>{\"items\":[]}","reasoning_content":"x"}}],"usage":{"completion_tokens_details":{"reasoning_tokens":12}}}"""
        )
        assertEquals("{\"items\":[]}", parsed.first)
        assertEquals(12, parsed.second)
    }

    @Test
    fun completionLengthAndUnclosedThinkThrowExhaustion() {
        val length = assertThrows(IOException::class.java) {
            TtsEmotionTagger.parseCompletionResponse("""{"choices":[{"finish_reason":"length","message":{"content":""}}]}""")
        }
        assertTrue(length.message!!.contains("思考耗尽输出上限"))
        val truncatedJson = assertThrows(IOException::class.java) {
            TtsEmotionTagger.parseCompletionResponse("""{"choices":[{"finish_reason":"length","message":{"content":"{\"items\":[{\"id\":0},"}}]}""")
        }
        assertTrue(truncatedJson.message!!.contains("思考耗尽输出上限"))
        val unclosed = assertThrows(IOException::class.java) {
            TtsEmotionTagger.parseCompletionResponse("""{"choices":[{"finish_reason":"stop","message":{"content":"<think>still thinking"}}]}""")
        }
        assertTrue(unclosed.message!!.contains("思考耗尽输出上限"))
    }

    @Test
    fun reasoningEffortHttp400FallsBackWithoutReasoningField() = runBlocking {
        val payloads = mutableListOf<String>()
        val tagger = TtsEmotionTagger.SessionTagger(
            chunks = listOf("首段", "「别过来！」"),
            chapterTitle = "Ch",
            mode = MODE_ELEVENLABS,
            styleOptions = "",
            scope = this,
            model = "legacy-chat",
            baseUrl = "https://legacy.test",
            apiKey = "",
            params = TtsEmotionTagger.LlmParams("low", 8192, null, 45),
            send = { request ->
                val buffer = Buffer()
                requireNotNull(request.body).writeTo(buffer)
                val body = buffer.readUtf8()
                payloads.add(body)
                if (payloads.size == 1) throw IOException("LLM HTTP 400")
                response("""{"items":[{"id":0,"head":"别过来","tag":"panicked"}]}""")
            }
        )
        assertEquals(TaggedChunk("[panicked] 「别过来！」"), tagger.resolveChunk(1))
        assertEquals(2, payloads.size)
        assertTrue(payloads[0].contains("\"reasoning_effort\":\"low\""))
        assertFalse(payloads[1].contains("reasoning_effort"))
    }

    @Test
    fun detectsChineseDominantText() {
        assertTrue(TtsEmotionTagger.isChineseDominant("她轻声说：你好。"))
        assertFalse(TtsEmotionTagger.isChineseDominant("こんにちは、元気ですか"))
        assertFalse(TtsEmotionTagger.isChineseDominant("This is an English sentence."))
    }

    @Test(expected = IOException::class)
    fun malformedNonEmptyItemsArrayFailsInsteadOfCachingNeutral() {
        TtsEmotionTagger.parseBatchContent(
            """{"items":[null, "bad"]}""",
            listOf("测试段落"),
            TtsEmotionTagger.MODE_ELEVENLABS,
            ""
        )
    }

    @Test
    fun filtersVoiceDriftAndSfxPerCueWithoutNukingGoodCue() {
        fun tag(value: String) = TtsEmotionTagger.assembleTaggedChunk("hello", MODE_ELEVENLABS, "", value)
        assertEquals(TaggedChunk("[excited] hello"), tag("booming, excited"))
        assertEquals(TaggedChunk("[tense] hello"), tag("deep male voice, tense"))
        assertEquals(TaggedChunk("[frantic] hello"), tag("roaring, frantic"))
        assertEquals(TaggedChunk("hello"), tag("booming, screaming"))
        assertEquals(TaggedChunk("hello"), tag("gruff, old man"))
        assertEquals(TaggedChunk("[whispers, trembling] hello"), tag("door slams, whispers, trembling"))
    }

    @Test
    fun projectsSubChunksKeepingSustainedToneAndStrippingTransientCues() {
        val para = "第一段很长的内容。第二段继续说。第三段结尾。"
        val taggedEleven = TtsEmotionTagger.assembleTaggedChunk(para, MODE_ELEVENLABS, "", "sighs, weary")
        assertEquals(
            TaggedChunk("[sighs, weary] 第一段很长的内容。"),
            TtsEmotionTagger.projectSubChunk(para, "第一段很长的内容。", 0, taggedEleven, MODE_ELEVENLABS)
        )
        assertEquals(
            TaggedChunk("[weary] 第二段继续说。"),
            TtsEmotionTagger.projectSubChunk(para, "第二段继续说。", 1, taggedEleven, MODE_ELEVENLABS)
        )
        val transientOnly = TtsEmotionTagger.assembleTaggedChunk(para, MODE_ELEVENLABS, "", "clears throat")
        assertEquals(
            TaggedChunk("[clears throat] 第一段很长的内容。"),
            TtsEmotionTagger.projectSubChunk(para, "第一段很长的内容。", 0, transientOnly, MODE_ELEVENLABS)
        )
        assertEquals(
            TaggedChunk("第二段继续说。"),
            TtsEmotionTagger.projectSubChunk(para, "第二段继续说。", 1, transientOnly, MODE_ELEVENLABS)
        )
        val sustainedOnly = TtsEmotionTagger.assembleTaggedChunk(para, MODE_ELEVENLABS, "", "confident, energetic")
        assertEquals(
            TaggedChunk("[confident, energetic] 第二段继续说。"),
            TtsEmotionTagger.projectSubChunk(para, "第二段继续说。", 1, sustainedOnly, MODE_ELEVENLABS)
        )
        val taggedMimo = TtsEmotionTagger.assembleTaggedChunk(para, MODE_MIMO, "", "温柔、慢速")
        assertEquals(
            TaggedChunk("<style>温柔、慢速</style>第二段继续说。"),
            TtsEmotionTagger.projectSubChunk(para, "第二段继续说。", 1, taggedMimo, MODE_MIMO)
        )
        val taggedStyle = TtsEmotionTagger.assembleTaggedChunk(para, MODE_STYLE_VAR, "平静, 温柔", "温柔")
        assertEquals(
            TaggedChunk("第二段继续说。", "温柔"),
            TtsEmotionTagger.projectSubChunk(para, "第二段继续说。", 1, taggedStyle, MODE_STYLE_VAR)
        )
    }

    @Test
    fun tracksCrossParagraphOpenQuotesCastAndCharCaps() {
        val chunks = listOf(
            "旁白开始。",
            "『第一句还没说完。",
            "第二句继续在同一段台词里。",
            "第三句结束台词。』",
            "旁白恢复。"
        )
        val flags = TtsEmotionTagger.computeInQuoteFlags(chunks)
        assertEquals(listOf(false, false, true, true, false), flags.toList())
        val cast = TtsEmotionTagger.buildCastFromGlossary(
            listOf(
                GlossaryEntry(src = "アリス", dst = "爱丽丝", type = "person", note = "活泼少女", locked = true),
                GlossaryEntry(src = "王都", dst = "王都", type = "place", note = "忽略地点"),
                GlossaryEntry(src = "ボブ", dst = "鲍勃", type = "person", note = "", locked = false)
            )
        )
        assertEquals(
            listOf(
                mapOf("name" to "アリス (爱丽丝)", "note" to "活泼少女"),
                mapOf("name" to "ボブ (鲍勃)")
            ),
            cast
        )
        val prompt = TtsEmotionTagger.buildUserPrompt(
            chapterTitle = "第一章",
            chunks = chunks,
            start = 2,
            batchSize = 3,
            contextBeforeCount = 10,
            contextAfterCount = 5,
            inQuoteFlags = flags,
            cast = cast
        )
        val obj = JsonParser.parseString(prompt).asJsonObject
        val items = obj.getAsJsonArray("items")
        assertTrue(items[0].asJsonObject.get("inQuote").asBoolean)
        assertTrue(items[1].asJsonObject.get("inQuote").asBoolean)
        assertFalse(items[2].asJsonObject.has("inQuote"))
        assertEquals(2, obj.getAsJsonArray("cast").size())

        val hugeBefore = List(30) { "甲".repeat(1_500) } + listOf("目标段") + List(15) { "乙".repeat(1_500) }
        val capped = JsonParser.parseString(
            TtsEmotionTagger.buildUserPrompt("大章", hugeBefore, start = 30, batchSize = 1, contextBeforeCount = 30, contextAfterCount = 15)
        ).asJsonObject
        val beforeChars = capped.getAsJsonArray("contextBefore").sumOf { it.asString.length }
        val afterChars = capped.getAsJsonArray("contextAfter").sumOf { it.asString.length }
        assertTrue(beforeChars in 1..18_000)
        assertTrue(afterChars in 1..8_000)
    }

    @Test
    fun liveSeedBatchTagsFirstSpokenParagraphAndPreservesPrecedingContext() = runBlocking {
        val prompts = mutableListOf<String>()
        val chunks = List(20) { "段落$it" }
        val tagger = TtsEmotionTagger.SessionTagger(
            chunks = chunks,
            chapterTitle = "中段续播",
            mode = MODE_ELEVENLABS,
            styleOptions = "",
            scope = this,
            model = "test",
            baseUrl = "https://seed.test",
            apiKey = "",
            params = TtsEmotionTagger.LlmParams(contextBefore = 60, contextAfter = 25, batchSize = 10),
            initialIndex = 5,
            awaitFirstMs = 2_500L,
            send = { request ->
                val buffer = Buffer()
                requireNotNull(request.body).writeTo(buffer)
                prompts.add(buffer.readUtf8())
                response("""{"items":[{"id":0,"head":"段落","tag":"confident, energetic"}]}""")
            }
        )
        val first = tagger.resolveChunk(5, isFirstParagraph = true)
        assertEquals(TaggedChunk("[confident, energetic] 段落5"), first)
        val firstPayload = JsonParser.parseString(prompts.first()).asJsonObject
        val userContent = firstPayload.getAsJsonArray("messages")[1].asJsonObject.get("content").asString
        val input = JsonParser.parseString(userContent).asJsonObject
        assertEquals((0..4).map { "段落$it" }, input.getAsJsonArray("contextBefore").map { it.asString })
        assertEquals((5..8).map { "段落$it" }, input.getAsJsonArray("items").map { it.asJsonObject.get("text").asString })
    }

    @Test
    fun snapshotClampsContextBatchAndConcurrencyResolvesAgainstEngineRate() {
        val snapshot = TtsEmotionTagger.LlmSnapshot(
            mapOf(
                PreferKey.ttsEmotionLlmUrl to "https://llm.test",
                PreferKey.ttsEmotionLlmModel to "m",
                PreferKey.ttsEmotionContextBefore to 999,
                PreferKey.ttsEmotionContextAfter to 1,
                PreferKey.ttsEmotionBatchSize to 99
            )
        )
        assertEquals(200, snapshot.params.contextBefore)
        assertEquals(5, snapshot.params.contextAfter)
        assertEquals(60, snapshot.params.batchSize)

        assertEquals(4, HttpReadAloudService.resolveSynthesisConcurrency(HttpTTS(concurrentRate = ""), 4))
        assertEquals(6, HttpReadAloudService.resolveSynthesisConcurrency(HttpTTS(concurrentRate = "0"), 6))
        assertEquals(2, HttpReadAloudService.resolveSynthesisConcurrency(HttpTTS(concurrentRate = "2/1000"), 6))
        assertEquals(1, HttpReadAloudService.resolveSynthesisConcurrency(HttpTTS(concurrentRate = "1/1000"), 4))
        assertEquals(3, HttpReadAloudService.resolveSynthesisConcurrency(HttpTTS(concurrentRate = "5/1000"), 3))
        assertEquals(8, HttpReadAloudService.resolveSynthesisConcurrency(HttpTTS(concurrentRate = ""), 20))
    }

    @Test
    fun systemPromptUsesSpeakerConsistencyWithoutSparseQuota() {
        val prompt = TtsEmotionTagger.buildSystemPrompt(MODE_ELEVENLABS, "")
        assertFalse(prompt.contains("sparsely (20-40%)"))
        assertTrue(prompt.contains("speaker-consistent"))
        assertTrue(prompt.contains("\"inQuote\":true"))
        assertTrue(prompt.contains("recentTags"))
        assertTrue(prompt.contains("male, female"))
    }

    @Test
    fun tracksNestedAndStraightAsciiDoubleQuotesAcrossParagraphs() {
        val nested = listOf(
            "「外层「内层」继续",
            "说完了。」",
            "旁白。"
        )
        assertEquals(listOf(false, true, false), TtsEmotionTagger.computeInQuoteFlags(nested).toList())

        val straight = listOf(
            "Narration.",
            "\"First line of dialogue.",
            "Second line still inside quotes.",
            "Final line closes it.\"",
            "Back to narration."
        )
        assertEquals(listOf(false, false, true, true, false), TtsEmotionTagger.computeInQuoteFlags(straight).toList())

        val repeatedCurlyOpen = listOf(
            "“First paragraph of speech.",
            "“Final paragraph of speech.”",
            "Plain narration after closing quote."
        )
        assertEquals(listOf(false, true, false), TtsEmotionTagger.computeInQuoteFlags(repeatedCurlyOpen).toList())
    }

    @Test
    fun cacheKeyInvalidatesWhenContextAfterChanges() = runBlocking {
        var calls = 0
        suspend fun runSession(afterText: String): TaggedChunk {
            val tagger = TtsEmotionTagger.SessionTagger(
                chunks = listOf("前文", "「没事。」", afterText),
                chapterTitle = "后文敏感",
                mode = MODE_ELEVENLABS,
                styleOptions = "",
                scope = this,
                model = "test",
                baseUrl = "https://afterhash.test",
                apiKey = "",
                tagFirst = true,
                send = {
                    calls++
                    val tag = if (calls == 1) "calm" else "sobbing"
                    response("""{"items":[{"id":1,"head":"没事","tag":"$tag"}]}""")
                }
            )
            return tagger.resolveChunk(1)
        }
        assertEquals(TaggedChunk("[calm] 「没事。」"), runSession("她平静地微笑着。"))
        assertEquals(TaggedChunk("[sobbing] 「没事。」"), runSession("她强忍着泪水哽咽道。"))
        assertEquals(2, calls)
    }

    @Test
    fun seedBatchPropagatesRecentTagsToFirstRegularBatch() = runBlocking {
        val requests = mutableListOf<String>()
        val seedGate = CompletableDeferred<Unit>()
        val chunks = List(20) { "段落$it" }
        val tagger = TtsEmotionTagger.SessionTagger(
            chunks = chunks,
            chapterTitle = "种子接力",
            mode = MODE_ELEVENLABS,
            styleOptions = "",
            scope = this,
            model = "test",
            baseUrl = "https://seed-recent.test",
            apiKey = "",
            params = TtsEmotionTagger.LlmParams(contextBefore = 60, contextAfter = 25, batchSize = 10),
            initialIndex = 5,
            awaitFirstMs = 2_500L,
            send = { request ->
                val buffer = Buffer()
                requireNotNull(request.body).writeTo(buffer)
                val body = buffer.readUtf8()
                val idx = requests.size
                requests.add(body)
                if (idx == 0) {
                    seedGate.await()
                    response("""{"items":[{"id":0,"head":"段落","tag":"confident, energetic"},{"id":3,"head":"段落","tag":"playfully, teasing"}]}""")
                } else {
                    response("""{"items":[{"id":0,"head":"段落","tag":"playfully, teasing"}]}""")
                }
            }
        )
        val firstDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            tagger.resolveChunk(5, isFirstParagraph = true)
        }
        yield()
        // Seed batch has been sent; first regular batch must still be waiting on seedJob.
        assertEquals(1, requests.size)
        seedGate.complete(Unit)
        assertEquals(TaggedChunk("[confident, energetic] 段落5"), firstDeferred.await())
        assertEquals(TaggedChunk("[playfully, teasing] 段落9"), tagger.resolveChunk(9))
        assertEquals(2, requests.size)

        val secondPayload = JsonParser.parseString(requests[1]).asJsonObject
        val userContent = secondPayload.getAsJsonArray("messages")[1].asJsonObject.get("content").asString
        val input = JsonParser.parseString(userContent).asJsonObject
        val recentTags = input.getAsJsonArray("recentTags")
        assertEquals(2, recentTags.size())
        assertEquals(-4, recentTags[0].asJsonObject.get("offset").asInt)
        assertEquals("confident, energetic", recentTags[0].asJsonObject.get("tag").asString)
        assertEquals(-1, recentTags[1].asJsonObject.get("offset").asInt)
        assertEquals("playfully, teasing", recentTags[1].asJsonObject.get("tag").asString)
    }
}
