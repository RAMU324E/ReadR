package io.legado.app.api.agent

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fi.iki.elonen.NanoHTTPD.Response.Status
import io.legado.app.api.agent.AgentAuth.AuthResult
import io.legado.app.constant.PreferKey
import io.legado.app.help.storage.BackupConfig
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
            quoteHighlightEnable quoteColorPreset quoteBoldEnable quoteInnerDistinct panguSpacingEnable
            titleDecorStyle sceneDividerStyle rubyFontScale rubySoftColor textFullJustify textBottomJustify
            themeMode bookshelfLayout bookshelfSort showUnread showDiscovery showRss hideStatusBar
            hideNavigationBar keepLight screenOrientation textSelectAble volumeKeyPage doublePageHorizontal
            chineseConverterType useZhLayout autoReadSpeed shareLayout ttsFollowSys ttsSpeechRate
            readAloudUseRuby streamReadAloudAudio ignoreAudioFocus readAloudWakeLock
            pauseReadAloudWhilePhoneCalls readAloudByMediaButton preDownloadNum threadCount autoRefresh
            autoChangeSource replaceEnableDefault precisionSearch syncBookProgress enableReadRecord
            recordLog webServiceWakeLock optimizeRender
        """.trim().split(Regex("\\s+")).toSet()
        val registry = AgentSettingsRegistry.settings
        assertEquals(allowed, registry.keys)
        val schema = AgentSettingsRegistry.searchSettings("", 100)
        assertEquals(allowed, schema.map { it["key"] }.toSet())
        assertEquals(
            setOf("typography", "appearance", "reading", "tts", "behavior"),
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
}
