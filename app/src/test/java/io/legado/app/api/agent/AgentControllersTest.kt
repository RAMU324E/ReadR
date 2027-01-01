package io.legado.app.api.agent

import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.service.TtsEmotionTagger.LlmParams
import io.legado.app.utils.GSON
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AgentControllersTest {

    @Test
    fun snippetsKeepCaseAndUseAvailableContextAtBothEnds() {
        assertNull(extractSnippet("abc", ""))
        assertNull(extractSnippet("abc", "z"))
        assertEquals("中文 AbC!", extractSnippet("中文 AbC!", "abc"))
        val filler = "文".repeat(100)
        assertEquals("Ab" + filler.take(78), extractSnippet("Ab$filler", "ab"))
        assertEquals(filler.take(78) + "AB", extractSnippet(filler + "AB", "ab"))
        assertEquals(
            filler.take(39) + "aB" + filler.take(39),
            extractSnippet(filler + "aB" + filler, "AB")
        )
        assertEquals(filler.take(80), extractSnippet(filler, filler))
    }

    @Test
    fun chapterGuardIncludesCurrentAndSkipsFutureBeforeApplyingCap() {
        val request = listOf(12, 2, -1, 4, 2, 0, 8)
        assertEquals(ChapterSelection(listOf(2, 4, 0), true), clampChapterIndices(request, 4, true))
        assertEquals(
            ChapterSelection(listOf(12, 2, 4, 0, 8), false),
            clampChapterIndices(request, 4, false)
        )
        assertEquals(ChapterSelection(listOf(0), false), clampChapterIndices(listOf(0), 0, true))
        assertEquals(ChapterSelection(emptyList(), true), clampChapterIndices(listOf(0), -1, true))
        assertEquals(
            ChapterSelection((0..9).toList(), true),
            clampChapterIndices((0..11).toList(), 10, true)
        )
    }

    @Test
    fun chapterBudgetStopsReadsAndSkipsUnavailableChapters() = runBlocking {
        val loaded = mutableListOf<Int>()
        val (chapters, truncated) = truncateChapters(listOf(0, 1, 2, 3), 5) {
            loaded.add(it)
            if (it == 1) null else ChapterText(it, "title", "abc")
        }
        assertEquals(listOf(0, 1, 2), loaded)
        assertEquals(listOf("abc", "ab"), chapters.map { it.text })
        assertTrue(truncated)
        val (exact, cut) = truncateChapters(listOf(0, 1), 6) { ChapterText(it, "", "abc") }
        assertEquals(2, exact.size)
        assertFalse(cut)
        val (empty, missing) = truncateChapters(listOf(0), 3) { null }
        assertTrue(empty.isEmpty())
        assertFalse(missing)
    }

    @Test
    fun chapterAndSnippetCutsNeverSplitSurrogatePairs() = runBlocking {
        val (chapters, truncated) = truncateChapters(listOf(0, 1), 2) {
            ChapterText(it, "", "A😀B")
        }
        assertTrue(truncated)
        assertEquals("A", chapters.single().text)
        assertEquals("A😀", "A😀B".safePrefix(3))
        val prefix = "A".repeat(79)
        assertEquals(prefix, extractSnippet(prefix + "😀", "a"))
        val text = "😀" + "x".repeat(38) + "ab" + "y".repeat(80)
        assertFalse(requireNotNull(extractSnippet(text, "ab")).first().isLowSurrogate())
    }

    @Test
    fun globalBookmarkGuardChecksAuthorAndExcludesMissingBooks() {
        val progress = mapOf(("Novel" to "A") to 5, ("Novel" to "B") to 1)
        assertTrue(bookmarkVisible(progress, "Novel", "A", 5))
        assertFalse(bookmarkVisible(progress, "Novel", "A", 6))
        assertFalse(bookmarkVisible(progress, "Novel", "B", 5))
        assertFalse(bookmarkVisible(progress, "Novel", "Unknown", 0))
        assertFalse(bookmarkVisible(progress, "Missing", "A", 0))
        assertTrue(bookmarkVisible(null, "Missing", "A", 20))
    }

    @Test
    fun responseIdsAreDecimalStringsEvenBeyondJavaScriptPrecision() {
        val id = 9_007_199_254_740_993L
        val rule = agentEntity(TxtTocRule(id = id, serialNumber = 5))
        val serialized = agentBody(rule.toString())
        assertTrue(serialized["id"].asJsonPrimitive.isString)
        assertEquals("9007199254740993", serialized.field("id"))
        assertTrue(serialized["serialNumber"].asJsonPrimitive.isNumber)
        val mark = agentEntity(mapOf("time" to Long.MAX_VALUE), "time")
        assertTrue(mark["time"].asJsonPrimitive.isString)
        assertEquals("9223372036854775807", mark.field("time"))
        assertEquals("-9223372036854775808", agentEntity(TxtTocRule(id = Long.MIN_VALUE)).field("id"))
    }

    @Test
    fun readOnlyCleaningSkipsScriptsAndInvalidRulesButAppliesRemainingRules() = runBlocking {
        val rules = listOf(
            ReplaceRule(pattern = "a", replacement = "@js:result"),
            ReplaceRule(pattern = "[", replacement = "error"),
            ReplaceRule(pattern = "a", replacement = "no", isEnabled = false),
            ReplaceRule(pattern = "b", replacement = "B", isRegex = false),
            ReplaceRule(pattern = "([0-9]+)", replacement = "[$1]")
        )
        assertEquals("aB[12]", cleanAgentText("ab12", rules))
        assertTrue(rules[1].isEnabled)
    }

    @Test
    fun sourceSearchPlaceholdersSurviveCredentialRedaction() {
        val search = "https://books.test/search?key={{key}}&page={{page}}"
        assertEquals(search, redactSourceField(search))
        assertEquals("$search&token=****", redactSourceField("$search&token=secret"))
    }

    @Test
    fun engineFieldsMaskHeaderAndQuerySecrets() {
        val url = "https://speech.test?key=private&format=mp3&token=abcd"
        assertEquals("https://speech.test?key=****&format=mp3&token=****", redactEngineField(url))
        val header = """{"Ocp-Apim-Subscription-Key":"private","Authorization":"Bearer abcd"}"""
        val redacted = agentBody(redactEngineField(header))
        assertEquals("****", redacted.field("Authorization"))
        assertEquals("****", redacted.field("Ocp-Apim-Subscription-Key"))
    }

    @Test
    fun ttsUpdatesPreserveOmittedAndMaskedValuesWithoutMutatingInput() {
        val old = agentBody("""{"id":7,"url":"https://tts?token=abc","header":"Bearer xyz","name":"old"}""")
        val edit = agentBody("""{"url":"https://tts?token=****","name":"new"}""")
        val merged = mergeRedactedTtsUpdate(old, edit)
        assertEquals(old["header"], merged["header"])
        assertEquals(old["url"], merged["url"])
        assertEquals("new", merged.field("name"))
        assertEquals("old", old.field("name"))
        val masked = agentBody("""{"header":"Bearer ****","url":"https://TTS:443/path?q={{text}}"}""")
        val result = mergeRedactedTtsUpdate(old, masked)
        assertEquals("Bearer xyz", result.field("header"))
        assertEquals("https://TTS:443/path?q={{text}}", result.field("url"))
        val newHeader = mergeRedactedTtsUpdate(old, agentBody("""{"header":"Bearer new"}"""))
        assertEquals("Bearer new", newHeader.field("header"))
        assertEquals(old["url"], newHeader["url"])
    }

    @Test
    fun engineLoginCachesAreClearedOnDeleteRecreationAndOriginChange() {
        val previous = HttpTTS(id = 12, url = "https://old.test/tts")
        val recreated = previous.copy(url = "https://new.test/tts")
        val cleared = mutableSetOf<String>()
        val source = object : BaseSource by previous {
            override fun removeLoginInfo() { cleared += "info" }
            override fun removeLoginHeader() { cleared += "header" }
        }
        source.clearTtsLoginIfNeeded(previous.url, "https://old.test/v2")
        assertTrue(cleared.isEmpty())
        for ((before, after) in listOf(previous to null, null to recreated, previous to recreated)) {
            cleared.clear()
            source.clearTtsLoginIfNeeded(before?.url, after?.url)
            assertEquals(setOf("info", "header"), cleared)
        }
    }

    @Test
    fun ttsOriginChangesAllowMissingOrBlankOriginalHeaders() {
        val update = agentBody("""{"url":"http://localhost:8080/speech"}""")
        for (header in listOf(null, "", "  ")) {
            val old = agentBody("""{"url":"https://voice.test/a"}""")
            if (header != null) old.addProperty("header", header)
            val result = mergeRedactedTtsUpdate(old, update)
            assertEquals(update.field("url"), result.field("url"))
            assertTrue(result.field("header").isNullOrBlank())
        }
    }

    @Test
    fun ttsOriginChangesRequireFreshHeadersWhenConfigured() {
        val old = agentBody("""{"url":"https://voice.test/a","header":"Bearer private"}""")
        for (url in listOf("http://voice.test/a", "https://other.test/a", "https://voice.test:444/a")) {
            for (header in listOf(null, "Bearer ****")) {
                val update = agentBody("""{"url":"$url"}""")
                if (header != null) update.addProperty("header", header)
                val error = assertThrows(IllegalArgumentException::class.java) {
                    mergeRedactedTtsUpdate(old, update)
                }
                assertEquals("修改 TTS 接口域名时请重新提供完整请求头，不可自动复用旧域名的认证凭据", error.message)
            }
        }
        val update = agentBody("""{"url":"https://other.test/b","header":"Bearer new"}""")
        val result = mergeRedactedTtsUpdate(old, update)
        assertEquals("Bearer new", result.field("header"))
        assertEquals("https://other.test/b", result.field("url"))
    }

    @Test
    fun engineSaveValidatesBeforeAccessingDatabaseAndKeepsOptions() {
        for (bad in listOf("\"unknown\"", "\"\"", "false", "null", "[]", "\"****\"")) {
            val result = AgentRulesController.saveTtsEngine("""{"engine":{"id":"1","emotionTagMode":$bad}}""")
            assertFalse(result.isSuccess)
            assertTrue(result.errorMsg.contains("emotionTagMode"))
        }
        assertFalse(AgentRulesController.saveTtsEngine("""{"emotionStyleOptions":42}""").isSuccess)
        val old = agentBody("""{"url":"https://tts.test","emotionStyleOptions":"平静,轻声"}""")
        for (mode in listOf("off", "mimo", "elevenlabs", "style_var")) {
            val edit = agentBody("""{"emotionTagMode":" ${mode.uppercase()} "}""")
            edit.normalizeEmotionFields()
            val merged = mergeRedactedTtsUpdate(old, edit)
            assertEquals(mode, merged.field("emotionTagMode"))
            assertEquals("平静,轻声", merged.field("emotionStyleOptions"))
        }
        val clear = agentBody("""{"emotionStyleOptions":null}""")
        clear.normalizeEmotionFields()
        assertEquals("", mergeRedactedTtsUpdate(old, clear).field("emotionStyleOptions"))
    }

    @Test
    fun engineStyleOptionsRoundTripLiteralStarsWhileCredentialsStayMasked() {
        val engine = HttpTTS(url = "https://tts.test/?key=private", emotionStyleOptions = "*,****,key=soft****")
        val listed = listedTtsEngine(engine)
        assertEquals(engine.emotionStyleOptions, listed.field("emotionStyleOptions"))
        assertEquals("https://tts.test/?key=****", listed.field("url"))
        val old = GSON.toJsonTree(engine.copy(emotionStyleOptions = "old")).asJsonObject
        listed.normalizeEmotionFields()
        val merged = mergeRedactedTtsUpdate(old, listed)
        assertEquals(engine.emotionStyleOptions, merged.field("emotionStyleOptions"))
        assertEquals(engine.url, merged.field("url"))
    }

    @Test
    fun emotionValidationPrecedesConfigurationAndRejectsBlankOrOversizedBatches() = runBlocking {
        val fifteen = List(15) { "\"你好\"" }.joinToString()
        for (bad in listOf(
            """{"mode":"off"}""", """{"mode":"bad"}""", """{"mode":null}""", """{"styleOptions":2}""",
            """{"paragraphs":null}""", """{"paragraphs":[]}""", """{"paragraphs":"abc"}""",
            """{"paragraphs":["a",1]}""", """{"paragraphs":["  "]}""", """{"paragraphs":[$fifteen,"16"]}""",
            """{"paragraphs":["${"x".repeat(8193)}"]}"""
        )) {
            val result = AgentRulesController.testTtsEmotion(bad)
            assertFalse(bad, result.isSuccess)
            assertTrue(bad, result.errorMsg.contains(bad.substringAfter('"').substringBefore('"')))
        }
        assertEquals(15, EmotionTestInput.parse("""{"paragraphs":[$fifteen]}""").paragraphs.size)
    }

    @Test
    fun invalidEmotionEndpointReturnsDefaultsWithoutSending() = runBlocking {
        val input = EmotionTestInput.parse("{}")
        for (engine in listOf(null, HttpTTS(), HttpTTS(emotionTagMode = " MiMo "))) {
            val result = input.runTest(engine, "", "", "model", LlmParams(), "") {
                error("unexpected network request")
            }
            assertEquals(false, result["ok"])
            assertEquals(if (engine?.emotionTagMode == " MiMo ") "mimo" else "elevenlabs", result["mode"])
            assertEquals(3, result["totalCount"])
            assertEquals("请先设置有效的 ttsEmotionLlmUrl 和 ttsEmotionLlmModel", result["error"])
        }
    }

    @Test
    fun keylessEmotionTestOmitsAuthorization() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val content = """{"items":[{"id":0,"head":"你好","tag":"sad"}]}"""
            val response = """{"choices":[{"message":{"content":${GSON.toJson(content)}}}]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(response.toResponseBody()).build()
        }.build()
        val input = EmotionTestInput.parse("""{"paragraphs":["你好"]}""")
        val result = input.runTest(null, "http://localhost:8080/v1?route=a", "  ", "local",
            LlmParams(), "") { client }
        assertEquals(true, result["ok"])
        assertEquals(1, result["taggedCount"])
        assertEquals("http://localhost:8080/v1/chat/completions?route=a", requests.single().url.toString())
        assertNull(requests.single().header("Authorization"))
    }

    @Test
    fun emotionCancellationReachesCallDuringBodyRead() = runBlocking {
        val reading = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val source = object : ForwardingSource(Buffer()) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    reading.complete(chain.call())
                    release.await(5, TimeUnit.SECONDS)
                    return -1L
                }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("test").body(source.buffer().asResponseBody()).build()
        }.build()
        val job = launch {
            EmotionTestInput.parse("{}").runTest(null, "https://llm.test", "key", "model",
                LlmParams(), "") { client }
        }
        try {
            val call = withTimeout(5000) { reading.await() }
            job.cancelAndJoin()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun emotionDryRunRejectsOversizedUnknownLengthBody() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val body = Buffer().write(ByteArray(1024 * 1024 + 1)).asResponseBody()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("test").body(body).build()
        }.build()
        val result = EmotionTestInput.parse("{}").runTest(null, "https://llm.test", "key", "model",
            LlmParams(), "") { client }
        assertEquals("LLM 响应过大", result["error"])
    }

    @Test
    fun emotionDryRunRetriesWithoutReasoningValidatesTagsAndRedactsOutput() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val content = """{"items":[{"id":0,"head":"你好","tag":"轻声"},{"id":1,"head":"窗外","tag":"无效"}]}"""
            val response = """{"choices":[{"message":{"content":${GSON.toJson(content)}}}]}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
                .code(if (requests.size == 1) 400 else 200)
                .body((if (requests.size > 2) "bad response" else response).toResponseBody()).build()
        }.build()
        val input = EmotionTestInput.parse(
            """{"mode":"style_var","paragraphs":["你好 llm-secret","窗外 agent-secret"]}"""
        )
        val engine = input.defaultEngine { HttpTTS(emotionTagMode = "off", emotionStyleOptions = "平静,轻声") }
        suspend fun run() = input.runTest(engine, "https://llm.test/v1", "llm-secret", "model",
            LlmParams("low", 256, 0.5), "agent-secret") { client }
        val result = run()
        assertEquals(true, result["ok"])
        assertEquals(2, requests.size)
        assertEquals("https://llm.test/v1/chat/completions", requests.first().url.toString())
        assertEquals("Bearer llm-secret", requests.first().header("Authorization"))
        val payloads = requests.map { request ->
            agentBody(Buffer().apply { request.body!!.writeTo(this) }.readUtf8())
        }
        assertEquals("low", payloads.first().field("reasoning_effort"))
        assertTrue(payloads.first().toString().contains("轻声"))
        assertFalse(payloads.last().has("reasoning_effort"))
        assertEquals("256", payloads.last().field("max_tokens"))
        assertEquals(1, result["taggedCount"])
        assertFalse(result.toString().contains("secret"))
        val items = result["items"] as List<*>
        assertEquals("轻声", (items.first() as Map<*, *>)["tag"])
        assertEquals("", (items.last() as Map<*, *>)["tag"])
        val failure = run()
        assertEquals(3, requests.size)
        assertEquals(false, failure["ok"])
        assertEquals("Invalid LLM response JSON", failure["error"])
    }

    @Test
    fun modifiedMaskedTtsFieldsAreRejectedInsteadOfSilentlyDiscarded() {
        val old = agentBody("""{"url":"https://voice.test/a?token=secret","header":"Bearer private"}""")
        for (edit in listOf(
            """{"url":"https://voice.test/b?token=****"}""",
            """{"header":"Bearer ****changed"}"""
        )) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                mergeRedactedTtsUpdate(old, agentBody(edit))
            }
            assertEquals("检测到包含脱敏占位符 **** 的改动，请提供完整的 URL/Header 或留空以保留原值", error.message)
        }
    }

    @Test
    fun previewCountsNonOverlappingMatchesAndExpandsOnlyRegexGroups() = runBlocking {
        val regex = previewReplacement("X21 X42", "X([0-9]+)", "[$1]", true)
        assertEquals("[21] [42]", regex["afterSample"])
        assertEquals(2, regex["matchCount"])
        assertEquals(true, regex["changed"])
        val literal = previewReplacement("....!", "..", "$1", false)
        assertEquals("$1$1!", literal["afterSample"])
        assertEquals(2, literal["matchCount"])
        val same = previewReplacement("ab", "ab", "ab", true)
        assertEquals(false, same["changed"])
        assertEquals(1, same["matchCount"])
        val late = previewReplacement("a".repeat(2200) + "b", "b", "c", false)
        assertEquals(true, late["changed"])
        assertEquals("a".repeat(2000), late["afterSample"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun previewRejectsScripts() {
        runBlocking { previewReplacement("a", "a", "@js:result", true) }
    }

    @Test
    fun deadlineCancelsSlowWorkAndAllowsFollowingRequests() = runBlocking {
        assertNull(withAgentDeadline<String>(50) { awaitCancellation() })
        assertEquals("ok", withAgentDeadline(2000) { "ok" })
    }

    @Test
    fun debugLogRedactsSecretsAndStillSignalsCompletionAfterLineCap() = runBlocking {
        val log = AgentDebugLog()
        log.printLog(10, "raw page")
        log.printLog(1, "Authorization: Bearer secret123\nCookie: a=hide; b=hide")
        log.printLog(1, "row\n".repeat(250))
        log.printLog(1000, "end")
        val result = log.result(log.done.await())
        assertEquals(true, result["ok"])
        assertEquals(true, result["truncated"])
        val lines = result["logs"] as List<*>
        assertEquals(200, lines.size)
        assertFalse(lines.toString().contains("raw page"))
        assertFalse(lines.toString().contains("secret123"))
        assertFalse(lines.toString().contains("hide"))
    }

    @Test
    fun debugLogBoundsUtf8BytesAndHandlesFailureOrTimeout() = runBlocking {
        val log = AgentDebugLog()
        log.printLog(-1, "文".repeat(12_000))
        val result = log.result(log.done.await())
        val line = (result["logs"] as List<*>).single() as String
        assertTrue(line.toByteArray().size <= 32 * 1024)
        assertFalse(line.endsWith('�'))
        assertEquals(false, result["ok"])
        assertEquals(-1, result["state"])
        assertEquals(true, AgentDebugLog().result(null)["timedOut"])
    }

    @Test
    fun cookieDomainsExcludeCredentialsPathsAndLegacySuffixes() {
        assertEquals("example.org", cookieDomain(".Example.org|session|/"))
        assertEquals("example.org", cookieDomain("https://user:pwd@Example.org:443/path?q=key"))
        assertEquals("localhost", cookieDomain("localhost:1234"))
        assertNull(cookieDomain("token=do-not-return"))
        assertNull(cookieDomain(""))
    }
}
