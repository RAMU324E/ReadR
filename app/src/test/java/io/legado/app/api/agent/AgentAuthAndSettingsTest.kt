package io.legado.app.api.agent

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fi.iki.elonen.NanoHTTPD.Response.Status
import io.legado.app.api.agent.AgentAuth.AuthResult
import io.legado.app.constant.PreferKey
import io.legado.app.help.storage.BackupConfig
import io.legado.app.service.TtsEmotionTagger
import io.readr.app.llm.StylePreset
import io.readr.app.llm.TranslateLlmConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentAuthAndSettingsTest {
    private val token = "valid-local-token"
    private val headers = mapOf("AuThOrIzAtIoN" to "bEaReR $token")

    private fun status(
        ip: String? = "127.0.0.1",
        request: Map<String, String> = headers,
        enabled: Boolean = true,
        local: Boolean = false
    ): Status = when (val auth = AgentAuth.authorize(ip, request, enabled, local, token)) {
        AuthResult.Allowed -> Status.OK
        is AuthResult.Denied -> auth.httpStatus
    }

    @Test
    fun disabledAndLoopbackGuardsPrecedeTokenChecks() {
        assertEquals(Status.FORBIDDEN, status(enabled = false))
        for (ip in listOf(null, "localhost", "127.0.0.1.example", "192.168.0.3")) {
            assertEquals(Status.FORBIDDEN, status(ip, local = true))
        }
        for (ip in listOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "::FFFF:127.0.0.1")) {
            assertEquals(Status.OK, status(ip, local = true))
            assertEquals(Status.UNAUTHORIZED, status(ip, emptyMap(), local = true))
        }
    }

    @Test
    fun bothTokenHeadersWorkButBlankOrInvalidCredentialsNeverDo() {
        assertEquals(Status.OK, status("192.168.0.3"))
        assertEquals(Status.OK, status(request = mapOf("X-ReadR-ToKeN" to " $token ")))
        for (value in listOf("", "Basic $token", "Bearer wrong", "Bearer $token extra")) {
            assertEquals(Status.UNAUTHORIZED, status(request = mapOf("authorization" to value)))
        }
        assertFalse(AgentAuth.verifyToken("", ""))
        assertFalse(AgentAuth.verifyToken(" ", " "))
        assertFalse(AgentAuth.verifyToken(token, null))
    }

    @Test
    fun tokensAreUrlSafeAndSummariesRevealOnlyTheEnds() {
        val generated = AgentAuth.generateToken()
        assertTrue(generated.matches(Regex("[a-zA-Z0-9_-]{24}")))
        assertNotEquals(generated, AgentAuth.generateToken())
        assertNull(AgentAuth.maskSecret(null))
        assertEquals("", AgentAuth.maskSecret(""))
        assertEquals("****", AgentAuth.maskSecret("12345678"))
        assertEquals("1234****89", AgentAuth.maskSecret("123456789"))
    }

    @Test
    fun redactionPreservesOrdinaryTextAndJsonBoundaries() {
        val raw = """{"password":"a\"b c","Cookie":"id=1; key=2","Authorization":"Basic abc","token":123,"name":"read"}"""
        val obj = JsonParser.parseString(AgentAuth.redactSecrets(raw)).asJsonObject
        for (key in listOf("password", "Cookie", "Authorization", "token")) {
            assertEquals("****", obj[key].asString)
        }
        assertEquals("read", obj["name"].asString)
        val url = "https://example.org/?token=secret&apikey=secret&q=novel"
        assertEquals(url.replace("secret", "****"), AgentAuth.redactSecrets(url))
        val log = "X-API-Key: secret\napi-key: secret\nX-ReadR-Token: secret\n" +
            "Authorization: Bearer secret\nCookie: session=secret; id=secret\nBearer secret"
        assertFalse(AgentAuth.redactSecrets(log).contains("secret"))
        val ordinary = "A token of thanks. tokenCount=3, passwordHint: book, cookie jar."
        assertEquals(ordinary, AgentAuth.redactSecrets(ordinary))
    }

    @Test
    fun redactsPrefixedSecretsAndQueryKeys() {
        val log = "web_dav_password=hidden\nX-Session-Id: session123\nX-Auth-User: user123"
        assertEquals("web_dav_password=****\nX-Session-Id: ****\nX-Auth-User: ****", AgentAuth.redactSecrets(log))
        assertEquals(
            "https://example.org/?key=****&q=book&KEY=****",
            AgentAuth.redactSecrets("https://example.org/?key=sk-123456&q=book&KEY=another")
        )
        assertEquals("key=normal", AgentAuth.redactSecrets("key=normal"))
    }

    @Test
    fun agentPreferencesAreAlwaysExcludedFromBackupAndRestore() {
        for (key in listOf(PreferKey.agentApiToken, PreferKey.agentApiEnable, PreferKey.agentLoopbackOnly)) {
            assertTrue(key, key in BackupConfig.ignoreKeys)
            assertFalse(key, BackupConfig.keyIsNotIgnore(key))
        }
    }

    @Test
    fun onlyPublicSettingsAreSearchableAndDefaultsValidate() {
        val allowed = """
            quoteHighlightEnable quoteColorPreset quoteCustomColorLight quoteCustomColorDark quoteBoldEnable quoteInnerDistinct panguSpacingEnable
            titleDecorStyle sceneDividerStyle rubyFontScale rubySoftColor textFullJustify textBottomJustify
            themeMode bookshelfLayout bookshelfSort showUnread showDiscovery showRss hideStatusBar
            hideNavigationBar keepLight screenOrientation textSelectAble volumeKeyPage volumeKeyPageOnPlay doublePageHorizontal
            chineseConverterType useZhLayout autoReadSpeed shareLayout ttsFollowSys ttsSpeechRate
            readAloudUseRuby streamReadAloudAudio ignoreAudioFocus readAloudWakeLock ttsEmotionEnabled
            ttsEmotionLlmUrl ttsEmotionLlmApiKey ttsEmotionLlmModel ttsEmotionLlmReasoningEffort
            ttsEmotionLlmMaxTokens ttsEmotionLlmTemperature ttsEmotionLlmTimeoutSec
            ttsEmotionContextBefore ttsEmotionContextAfter ttsEmotionBatchSize ttsSynthesisConcurrency
            readr_translate_enabled readr_translate_use_shared_endpoint readr_translate_api_url readr_translate_api_key
            readr_translate_main_model readr_translate_sub_model readr_translate_reasoning_effort
            readr_translate_temperature readr_translate_max_tokens readr_translate_timeout_sec
            readr_translate_enable_native_web_search readr_translate_auto_continue_buffer
            readr_translate_auto_continue_threshold readr_translate_auto_continue_count
            readr_translate_split_long_bilingual readr_translate_target_lang
            readr_translate_custom_prompt readr_translate_style_presets readr_translate_active_preset_name
            pauseReadAloudWhilePhoneCalls readAloudByMediaButton preDownloadNum threadCount autoRefresh
            autoChangeSource replaceEnableDefault precisionSearch syncBookProgress enableReadRecord
            recordLog webServiceWakeLock Cronet optimizeRender
        """.trim().split(Regex("\\s+")).toSet()
        val registry = AgentSettingsRegistry.settings
        assertEquals(allowed, registry.keys)
        val schema = AgentSettingsRegistry.searchSettings("", 100)
        assertEquals(allowed, schema.map { it["key"] }.toSet())
        assertEquals(
            setOf("typography", "appearance", "reading", "tts", "translation", "behavior"),
            schema.map { it["category"] }.toSet()
        )
        assertTrue(schema.none { entry -> entry.values.any { it is Function<*> } })
        for (setting in registry.values) {
            val value = when (val default = setting.defaultValue) {
                is Boolean -> JsonPrimitive(default)
                is Int -> JsonPrimitive(default)
                is String -> JsonPrimitive(default)
                else -> error(setting.key)
            }
            assertEquals(setting.key, setting.defaultValue, setting.validate(value))
        }
    }

    @Test
    fun searchMatchesChineseAndEnglishAndHonorsLimit() {
        val registry = AgentSettingsRegistry
        assertEquals("rubyFontScale", registry.searchSettings("注音字号").single()["key"])
        assertEquals(2, registry.searchSettings("QUOTE", 2).size)
        assertTrue(registry.searchSettings("agentApiToken").isEmpty())
        assertTrue(registry.searchSettings("web_dav").isEmpty())
    }

    @Test
    fun invalidUpdatesAreRejectedWithoutAccessingAndroid() {
        val registry = AgentSettingsRegistry
        val scale = registry.settings.getValue("rubyFontScale")
        for (bound in listOf(30, 70)) assertEquals(bound, scale.validate(JsonPrimitive(bound)))
        assertEquals("pine", registry.settings.getValue("quoteColorPreset").validate(JsonPrimitive("pine")))
        val result = registry.updateSettings(
            """{"updates":{"rubyFontScale":71,"themeMode":1,"quoteColorPreset":"unknown",
                "showUnread":"true","autoReadSpeed":2.5,"web_dav_password":"x","agentApiToken":"x",
                "threadCount":2147483648,"clearCache":true,"ttsSpeechRate":null}}"""
        )
        val data = result.data as Map<*, *>
        assertTrue((data["applied"] as List<*>).isEmpty())
        assertEquals(10, (data["errors"] as List<*>).size)
        assertFalse(registry.updateSettings("""{"updates":[]}""").isSuccess)
    }

    @Test
    fun emotionSettingsHaveStrictTypesAndBounds() {
        val registry = AgentSettingsRegistry.settings
        val emotion = registry.filterKeys { it.startsWith("ttsEmotion") }
        assertEquals(11, emotion.size)
        assertTrue(emotion.values.all { it.category == "tts" })
        assertEquals(false, registry.getValue(PreferKey.volumeKeyPageOnPlay).defaultValue)
        val enabled = emotion.getValue(PreferKey.ttsEmotionEnabled)
        assertEquals(true, enabled.defaultValue)
        assertEquals(false, enabled.validate(JsonPrimitive(false)))
        assertNull(enabled.validate(JsonPrimitive("true")))
        val model = emotion.getValue(PreferKey.ttsEmotionLlmModel)
        assertEquals("model-x", model.validate(JsonPrimitive(" model-x ")))
        assertEquals("", model.validate(JsonPrimitive("")))
        assertNull(model.validate(JsonPrimitive(" ")))
        assertNull(model.validate(JsonPrimitive(42)))
        val url = emotion.getValue(PreferKey.ttsEmotionLlmUrl)
        assertEquals("", url.validate(JsonPrimitive("")))
        for (address in listOf("http://localhost:8000", "https://llm.example/v1")) {
            assertEquals(address, url.validate(JsonPrimitive(" $address ")))
        }
        for (bad in listOf("ftp://llm.example", "http:abc", "https://", "https:///bad", "http://bad host")) {
            assertNull(bad, url.validate(JsonPrimitive(bad)))
        }
        val maxTokens = emotion.getValue(PreferKey.ttsEmotionLlmMaxTokens)
        assertEquals(TtsEmotionTagger.DEFAULT_MAX_TOKENS, maxTokens.defaultValue)
        for (n in listOf(0, 256, 65536)) assertEquals(n, maxTokens.validate(JsonPrimitive(n)))
        for (n in listOf(-1, 1, 255, 65537, 256.5)) assertNull(maxTokens.validate(JsonPrimitive(n)))
        assertNull(maxTokens.validate(JsonPrimitive("256")))
        val temperature = emotion.getValue(PreferKey.ttsEmotionLlmTemperature)
        for (t in listOf("", "0", "0.75", "2.0")) assertEquals(t, temperature.validate(JsonPrimitive(" $t ")))
        for (t in listOf("bad", "NaN", "Infinity", "-0.1", "2.01")) assertNull(temperature.validate(JsonPrimitive(t)))
        assertEquals("0.3", temperature.validate(JsonPrimitive(0.3)))
        assertEquals("0.3", temperature.validate(JsonPrimitive(" 0.3 ")))
        assertEquals("1", temperature.validate(JsonPrimitive(1)))
        for (t in listOf(Double.NaN, Double.POSITIVE_INFINITY, -0.1, 2.01)) {
            assertNull(temperature.validate(JsonPrimitive(t)))
        }
        val timeout = emotion.getValue(PreferKey.ttsEmotionLlmTimeoutSec)
        assertEquals(TtsEmotionTagger.DEFAULT_TIMEOUT_SEC, timeout.defaultValue)
        for (n in listOf(10, 120)) assertEquals(n, timeout.validate(JsonPrimitive(n)))
        for (n in listOf(9, 121)) assertNull(timeout.validate(JsonPrimitive(n)))
        val contextBefore = emotion.getValue(PreferKey.ttsEmotionContextBefore)
        assertEquals(TtsEmotionTagger.DEFAULT_CONTEXT_BEFORE, contextBefore.defaultValue)
        for (n in listOf(10, 60, 200)) assertEquals(n, contextBefore.validate(JsonPrimitive(n)))
        for (n in listOf(9, 201, 60.5)) assertNull(contextBefore.validate(JsonPrimitive(n)))
        assertNull(contextBefore.validate(JsonPrimitive("60")))
        val contextAfter = emotion.getValue(PreferKey.ttsEmotionContextAfter)
        assertEquals(TtsEmotionTagger.DEFAULT_CONTEXT_AFTER, contextAfter.defaultValue)
        for (n in listOf(5, 25, 100)) assertEquals(n, contextAfter.validate(JsonPrimitive(n)))
        for (n in listOf(4, 101, 25.5)) assertNull(contextAfter.validate(JsonPrimitive(n)))
        assertNull(contextAfter.validate(JsonPrimitive("25")))
        val batchSize = emotion.getValue(PreferKey.ttsEmotionBatchSize)
        assertEquals(TtsEmotionTagger.DEFAULT_BATCH_SIZE, batchSize.defaultValue)
        for (n in listOf(10, 30, 60)) assertEquals(n, batchSize.validate(JsonPrimitive(n)))
        for (n in listOf(9, 61, 30.5)) assertNull(batchSize.validate(JsonPrimitive(n)))
        assertNull(batchSize.validate(JsonPrimitive("30")))
        val concurrency = registry.getValue(PreferKey.ttsSynthesisConcurrency)
        assertEquals("tts", concurrency.category)
        assertEquals(3, concurrency.defaultValue)
        for (n in listOf(1, 3, 8)) assertEquals(n, concurrency.validate(JsonPrimitive(n)))
        for (n in listOf(0, 9, 3.5)) assertNull(concurrency.validate(JsonPrimitive(n)))
        assertNull(concurrency.validate(JsonPrimitive("3")))
        val reasoning = emotion.getValue(PreferKey.ttsEmotionLlmReasoningEffort)
        assertEquals(TtsEmotionTagger.DEFAULT_REASONING_EFFORT, reasoning.defaultValue)
        for (level in listOf("", "none", "minimal", "low", "medium", "high")) {
            assertEquals(level, reasoning.validate(JsonPrimitive(level)))
        }
        val rejected = AgentSettingsRegistry.updateSettings(
            """{"updates":{"ttsEmotionLlmReasoningEffort":"invalid","ttsEmotionLlmTimeoutSec":121,
                "ttsEmotionLlmMaxTokens":255,"ttsEmotionLlmTemperature":"bad","ttsEmotionLlmUrl":"x",
                "ttsEmotionLlmApiKey":123,"ttsEmotionLlmModel":false,"ttsEmotionEnabled":null,
                "ttsEmotionContextBefore":9,"ttsEmotionContextAfter":101,
                "ttsEmotionBatchSize":61,"ttsSynthesisConcurrency":9}}"""
        ).data as Map<*, *>
        assertTrue((rejected["applied"] as List<*>).isEmpty())
        assertEquals(12, (rejected["errors"] as List<*>).size)
        assertTrue(rejected["errors"].toString().contains("256"))
    }

    @Test
    fun emotionKeyNeverAppearsInSettingsOrLogs() {
        var stored = "old-secret"
        val key = AgentSettingsRegistry.emotionApiKey({ stored }, { stored = it })
        assertEquals("***", key.listed()["value"])
        assertFalse(key.listed().toString().contains(stored))
        val changed = key.update(requireNotNull(key.validate(JsonPrimitive(" new-secret "))))
        assertEquals("new-secret", stored)
        assertEquals("***", changed["before"])
        assertEquals("***", changed["after"])
        assertFalse(changed.toString().contains("secret"))
        for (mask in listOf("***", " **** ")) {
            val skipped = AgentSettingsRegistry.updateSettings(
                """{"updates":{"ttsEmotionLlmApiKey":"$mask"}}"""
            ).data as Map<*, *>
            assertTrue((skipped["applied"] as List<*>).isEmpty())
            assertTrue((skipped["errors"] as List<*>).isEmpty())
        }
        assertEquals("failed: ****", AgentAuth.redactSecrets("failed: $stored", stored))
        assertFalse(AgentAuth.redactSecrets("""{"ttsEmotionLlmApiKey":"$stored"}""").contains(stored))
        val cleared = key.update(requireNotNull(key.validate(JsonPrimitive(""))))
        assertEquals("***", cleared["before"])
        assertEquals("", cleared["after"])
        assertEquals("", key.listed()["value"])
        assertEquals("", stored)
    }

    @Test
    fun emotionEndpointAndKeyChangeTogetherAndOnlyRefreshOnce() {
        val url = PreferKey.ttsEmotionLlmUrl
        val key = PreferKey.ttsEmotionLlmApiKey
        var endpoint = "https://A.test:443/v1" to "old-secret"
        val writes = mutableListOf<Pair<String, String>>()
        var refreshes = 0
        fun update(vararg changes: Pair<String, String>) = AgentSettingsRegistry.applyValidated(
            mapOf(*changes), mutableListOf(), endpoint.first, endpoint.second,
            writeEndpoint = { address, credential ->
                endpoint = address to credential
                writes += endpoint
            },
            refresh = { refreshes++ }
        )
        update(url to "https://a.test/other")
        assertEquals("old-secret", endpoint.second)
        val cleared = update(url to "https://a.test:8443/v1")
        assertEquals("", endpoint.second)
        val change = cleared.single { it["key"] == key }
        assertEquals("***", change["before"])
        assertEquals("", change["after"])
        assertTrue("note" in change)
        update(key to "old-secret")
        val rotated = update(key to "new-secret", url to "https://b.test/old-secret/new-secret")
        assertEquals("https://b.test/old-secret/new-secret" to "new-secret", endpoint)
        assertEquals("https://b.test/****/****", rotated.single { it["key"] == url }["after"])
        assertFalse(rotated.toString().contains("secret"))
        update(key to "new-secret")
        assertEquals(4, writes.size)
        assertEquals(4, refreshes)
    }

    @Test
    fun listedAndUpdatedStringsMaskEmbeddedCredentials() {
        var url = "https://llm.test/v1/old-secret"
        val setting = AgentSettingsRegistry.Setting(
            PreferKey.ttsEmotionLlmUrl, "tts", "", "", "string", "",
            getter = { url }, setter = { url = it as String }, apply = {}
        )
        assertEquals("https://llm.test/v1/****", setting.listed("old-secret")["value"])
        val result = setting.update("https://llm.test/new-secret", "old-secret", "new-secret")
        assertEquals("https://llm.test/v1/****", result["before"])
        assertEquals("https://llm.test/****", result["after"])
    }

    @Test
    fun styleBoundsRejectInvalidPresetsAndNonColorBackgrounds() {
        fun valid(key: String, json: String) =
            AgentReaderStyleController.valid(key, JsonParser.parseString(json), 5)
        assertTrue(valid("styleSelect", "4"))
        assertFalse(valid("styleSelect", "5"))
        assertTrue(valid("letterSpacing", "-0.1"))
        assertFalse(valid("textSize", "51"))
        assertFalse(valid("pageAnim", "1.5"))
        assertFalse(valid("shareLayout", "1"))
        assertTrue(valid("bgStr", "\"#ffEFab\""))
        assertFalse(valid("bgStr", "\"/tmp/file\""))
    }

    @Test
    fun customQuoteColorsValidateAndNormalizeHex() {
        val light = AgentSettingsRegistry.settings.getValue(PreferKey.quoteCustomColorLight)
        val dark = AgentSettingsRegistry.settings.getValue(PreferKey.quoteCustomColorDark)
        assertEquals("typography", light.category)
        assertEquals("typography", dark.category)
        assertEquals("#8C472E", light.defaultValue)
        assertEquals("#DFA67E", dark.defaultValue)
        assertEquals("#A1B2C3", light.validate(JsonPrimitive(" #a1b2c3 ")))
        assertEquals("#00FF09", dark.validate(JsonPrimitive("#00ff09")))
        for (bad in listOf("", "#12345", "#1234567", "8C472E", "#GGGGGG", "red")) {
            assertNull(bad, light.validate(JsonPrimitive(bad)))
            assertNull(bad, dark.validate(JsonPrimitive(bad)))
        }
        assertNull(light.validate(JsonPrimitive(0x8C472E)))
    }

    @Test
    fun translationStylePresetsAndActivePresetValidateStrictly() {
        val presetsSetting = AgentSettingsRegistry.settings.getValue("readr_translate_style_presets")
        val activeSetting = AgentSettingsRegistry.settings.getValue("readr_translate_active_preset_name")
        assertEquals("[]", presetsSetting.defaultValue)
        assertEquals(TranslateLlmConfig.BUILT_IN_STYLE_PRESETS.first().name, activeSetting.defaultValue)

        val validJson = """[{"name":" 古风 ","prompt":" 半文言雅致 "}]"""
        assertEquals(
            """[{"name":"古风","prompt":"半文言雅致"}]""",
            presetsSetting.validate(JsonPrimitive(validJson))
        )
        assertEquals("[]", presetsSetting.validate(JsonPrimitive(" [ ] ")))

        val tooMany = (1..51).joinToString(",", "[", "]") { """{"name":"p$it","prompt":"x"}""" }
        val longName = "a".repeat(65)
        val longPrompt = "b".repeat(2001)
        val builtInName = TranslateLlmConfig.BUILT_IN_STYLE_PRESETS[1].name
        for (bad in listOf(
            "not-json",
            "{}",
            """[{"name":"","prompt":"x"}]""",
            """[{"name":"   ","prompt":"x"}]""",
            """[{"name":"$longName","prompt":"x"}]""",
            """[{"name":"ok","prompt":"$longPrompt"}]""",
            """[{"name":"Foo","prompt":"1"},{"name":"foo","prompt":"2"}]""",
            """[{"name":"$builtInName","prompt":"x"}]""",
            """[{"name":"onlyName"}]""",
            """[{"name":"extra","prompt":"x","id":1}]""",
            """[{"name":123,"prompt":"x"}]""",
            tooMany
        )) {
            assertNull(bad, presetsSetting.validate(JsonPrimitive(bad)))
        }
        assertNull(presetsSetting.validate(JsonPrimitive(123)))

        assertEquals("", activeSetting.validate(JsonPrimitive("")))
        assertEquals(builtInName, activeSetting.validate(JsonPrimitive(" $builtInName ")))
        assertNull(activeSetting.validate(JsonPrimitive("未知预设")))
        assertNull(activeSetting.validate(JsonPrimitive(1)))

        val batchNewPreset = JsonParser.parseString(
            """{"readr_translate_style_presets":"[{\"name\":\"古风\",\"prompt\":\"半文言\"}]","readr_translate_active_preset_name":"古风"}"""
        ).asJsonObject
        val (validNew, errorsNew) = AgentSettingsRegistry.validateUpdates(batchNewPreset) { emptyList() }
        assertTrue(errorsNew.isEmpty())
        assertEquals("古风", validNew["readr_translate_active_preset_name"])

        val batchConflict = JsonParser.parseString(
            """{"readr_translate_custom_prompt":"完全不同","readr_translate_active_preset_name":"$builtInName"}"""
        ).asJsonObject
        val (validConflict, errorsConflict) = AgentSettingsRegistry.validateUpdates(batchConflict) { emptyList() }
        assertEquals("完全不同", validConflict["readr_translate_custom_prompt"])
        assertFalse("readr_translate_active_preset_name" in validConflict)
        assertEquals("readr_translate_active_preset_name", errorsConflict.single()["key"])

        val batchDeleteActive = JsonParser.parseString(
            """{"readr_translate_style_presets":"[]","readr_translate_active_preset_name":"古风"}"""
        ).asJsonObject
        val (validDel, errorsDel) = AgentSettingsRegistry.validateUpdates(batchDeleteActive) {
            listOf(StylePreset("古风", "半文言"))
        }
        assertEquals("[]", validDel["readr_translate_style_presets"])
        assertFalse("readr_translate_active_preset_name" in validDel)
        assertEquals("readr_translate_active_preset_name", errorsDel.single()["key"])
    }
}
