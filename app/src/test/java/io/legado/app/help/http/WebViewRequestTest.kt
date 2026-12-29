package io.legado.app.help.http

import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.CacheManager
import io.legado.app.lib.cronet.forEachCronetHeader
import io.legado.app.lib.cronet.remainingReadNanos
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.ui.browser.verificationRequest
import io.legado.app.ui.rss.read.RssPageLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

class WebViewRequestTest {
    private val source = "https://reader.example.org/start"
    private val api = "https://api.example.net/data"
    private val inherited = mapOf(
        "cOokie" to "private", "AUTHORIZATION" to "private", "Api-Key" to "private", "Accept" to "text/html"
    )

    @Test
    fun lowercaseContentTypeOverridesCanonicalHeaderAndPreservesPlainBody() {
        val options = source + """,{"method":"POST","body":"a=b & c=d","headers":{"content-type":"text/plain"}}"""
        val analyze = AnalyzeUrl(options, headerMapF = mapOf("Content-Type" to "application/json"))
        val request = Request.Builder().also(analyze::applyPost).build()
        val body = requireNotNull(request.body)
        assertEquals("plain", body.contentType()?.subtype)
        val buffer = Buffer()
        body.writeTo(buffer)
        assertEquals("a=b & c=d", buffer.readUtf8())
    }

    @Test
    fun emptyPostFallbackAppliesDestinationCookiesOnIoBeforeReadingClearance() = runBlocking {
        val caller = Thread.currentThread()
        val actions = mutableListOf<String>()
        for (html in listOf("", null, "<p>page</p>")) {
            actions.clear()
            BackstageWebView(url = api, html = html).prepareCookies(
                applyCookies = {
                    assertNotSame(caller, Thread.currentThread())
                    actions.add("apply:$it")
                },
                readCookies = {
                    actions.add("read:$it")
                    emptyList()
                }
            )
            val expected = if (html.isNullOrEmpty()) listOf("apply:$api", "read:$api") else listOf("read:$api")
            assertEquals(expected, actions)
        }
    }

    @Test
    fun ttsCredentialsBelongToTheConfiguredEndpointNotTheOpaqueKey() {
        val endpoint = "https://tts.example.com/v1/audio"
        val tts = HttpTTS(
            url = endpoint + """,{"method":"POST"}""",
            header = """{"Authorization":"Bearer secret","api-key":"k123","User-Agent":"reader"}"""
        )
        for (url in listOf(endpoint, tts.url)) {
            val headers = AnalyzeUrl(url, source = tts, hasLoginHeader = false).headerMap
            assertEquals("Bearer secret", headers["Authorization"])
            assertEquals("k123", headers["api-key"])
        }
        val external = AnalyzeUrl("https://other.example.net/audio", source = tts, hasLoginHeader = false)
        assertEquals(mapOf("User-Agent" to "reader"), external.headerMap)
        assertEquals("", CookieManager.requestCookies(tts.getKey()))
    }

    @Test
    fun emptyPostFallbackResolvesDefaultsOnlyOnTheOriginalOrigin() {
        val book = BookSource(
            bookSourceUrl = source, enabledCookieJar = true,
            header = """{"User-Agent":"reader","Cookie":"access=abc; sid=old; lang=en","Authorization":"private"}"""
        )
        val options = source + """,{"method":"POST","webView":true,"headers":{"cookie":"lang=fr"}}"""
        val headers = AnalyzeUrl(options, source = book, hasLoginHeader = false).requestHeaders()
        val key = "${CookieManager.cookieDomain(source)}_cookie"
        CookieStore.deletions = CookieDeletions(read = { null })
        try {
            CacheManager.putMemory(key, "sid=fresh; lang=de")
            val same = CookieManager.webViewRedirectHeaders(source, "$source/next", headers, emptyBody = true)
            assertEquals("access=abc; sid=fresh; lang=fr", same["Cookie"])
            assertEquals("private", same["Authorization"])
            assertEquals(emptySet<String>(), same.keys.filter(CookieManager::isInternalHeader).toSet())
            for (target in listOf(api, "https://reader.example.org:444/next")) {
                val other = CookieManager.webViewRedirectHeaders(source, target, headers, emptyBody = true)
                assertEquals(mapOf("User-Agent" to "reader"), other)
            }
        } finally {
            CacheManager.deleteMemory(key)
            CookieStore.deletions = CookieDeletions()
        }
    }

    @Test
    fun emptyPostResponseFallbackDoesNotForwardCredentialsAcrossOrigins() {
        val headers = inherited + ("CookieJar" to "1")
        for (target in listOf(api, "https://reader.example.org:444/after")) {
            val scoped = CookieManager.webViewRedirectHeaders(source, target, headers)
            assertEquals(mapOf("Accept" to "text/html"), WebViewVerificationHelper.webViewHeaders(scoped, true))
        }
        assertEquals(inherited, CookieManager.webViewRedirectHeaders(source, source, headers))
    }

    @Test
    fun verificationRescopesCopiedHeadersAfterUrlScriptButKeepsNewOverrides() {
        val dynamic = source + """,{"js":"'https://api.example.net/data'"}"""
        val request = verificationRequest(dynamic, inherited, null, EmptyCoroutineContext, source)
        assertEquals(api, request.url)
        assertEquals(mapOf("Accept" to "text/html"), request.headerMap)
        val options = source + """,{"headers":{"api-key":"new","Authorization":"new","Cookie":"stale"},"js":"'$api'"}"""
        val explicit = verificationRequest(options, inherited, null, EmptyCoroutineContext, source)
        assertEquals(mapOf("Accept" to "text/html", "api-key" to "new", "Authorization" to "new"), explicit.headerMap)
    }

    @Test
    fun optionScriptSeesOptionUserAgentAndItsHeaderChangesSurvive() {
        val options = source + """,{"headers":{"User-Agent":"option","X-Test":"before"},"js":"java.getHeaderMap().put('X-Test','after'); result + '/' + java.getUserAgent()"}"""
        val request = AnalyzeUrl(options, headerMapF = mapOf("user-agent" to "original"))
        assertEquals("$source/option", request.url)
        assertEquals("after", request.headerMap["X-Test"])
    }

    @Test
    fun directWebViewHeadersAreScopedBeforeCookiePreservingLoad() {
        val filtered = CookieManager.sourceHeaders(inherited, source, api)
        assertEquals(mapOf("Accept" to "text/html"), WebViewVerificationHelper.webViewHeaders(filtered, true))
        assertEquals(inherited, CookieManager.sourceHeaders(inherited, source, source))
        assertEquals(filtered, CookieManager.sourceHeaders(inherited, "httpTts:123", api))
    }

    @Test
    fun redirectsAndInheritedHeadersStripAuthorizationOnEveryOriginChange() {
        val request = Request.Builder().url(source).apply { addHeaders(inherited) }.build()
        for (url in listOf("http://reader.example.org", "https://reader.example.org:444", "https://sub.reader.example.org", api)) {
            val next = CookieManager.redirectHeaders(request.newBuilder().url(url).build(), request.url)
            assertNull(next.header("Authorization"))
            assertNull(next.header("api-key"))
            assertNull(CookieManager.sourceHeaders(inherited, source, url)["Api-Key"])
            assertNull(CookieManager.sourceHeaders(inherited, source, url)["AUTHORIZATION"])
        }
        val same = request.newBuilder().url("https://reader.example.org:443/next").build()
        assertEquals("private", CookieManager.redirectHeaders(same, request.url).header("Authorization"))
        assertEquals("private", CookieManager.redirectHeaders(same, request.url).header("api-key"))
    }

    @Test
    fun explicitApiHeadersSurviveDestinationFilteringAndVerificationStillDropsCookies() {
        val book = BookSource(
            bookSourceUrl = source,
            header = """{"User-Agent":"reader","Cookie":"private","Authorization":"private"}"""
        )
        val explicit = mapOf("Cookie" to "id=api", "Authorization" to "api")
        val options = api + """,{"headers":{"Cookie":"id=api","Authorization":"api"}}"""
        assertEquals(explicit, AnalyzeUrl(api, source = book, headerMapF = explicit).headerMap)
        val defaults = mapOf("User-Agent" to "reader")
        assertEquals(defaults, AnalyzeUrl(api, source = book, hasLoginHeader = false).headerMap)
        assertEquals(defaults + explicit, AnalyzeUrl(options, source = book, hasLoginHeader = false).headerMap)
        val verification = verificationRequest(options, emptyMap(), book, EmptyCoroutineContext, api)
        assertEquals(mapOf("Authorization" to "api"), verification.headerMap)
    }

    @Test
    fun verificationClientBoundsReadsAndTotalCall() {
        val request = verificationRequest(
            "https://reader.example.org/read", mapOf("cookie" to "old", "CookieJar" to "1"),
            null, EmptyCoroutineContext, source
        )
        val client = request.getClient(OkHttpClient())
        assertEquals(15_000, client.readTimeoutMillis)
        assertEquals(15_000, client.callTimeoutMillis)
        assertEquals(emptyMap<String, String>(), request.headerMap)
    }

    @Test
    fun urlOptionsOverrideEarlierUserAgentAndCannotReintroduceVerificationCookies() {
        val request = verificationRequest(
            """https://reader.example.org/read,{"headers":{"User-Agent":"final","cookie":"old","CookieJar":"1"}}""",
            linkedMapOf("User-Agent" to "base", "user-agent" to "login"),
            null, EmptyCoroutineContext, source
        )
        assertEquals("final", request.getUserAgent())
        assertEquals(mapOf("User-Agent" to "final"), request.headerMap)
    }

    @Test
    fun slowCronetStreamCannotRestartTheCallTimeoutWithEachChunk() {
        val second = TimeUnit.SECONDS.toNanos(1)
        assertEquals(second, remainingReadNanos(15_000, 15 * second, 14 * second))
        assertEquals(0L, remainingReadNanos(15_000, 15 * second, 16 * second))
        assertEquals(2 * second, remainingReadNanos(2_000, 15 * second, second))
        assertEquals(2 * second, remainingReadNanos(2_000, 0L, 30 * second))
    }

    @Test
    fun cronetOmitsAllCookieJarMarkersButPreservesCookie() {
        val headers = headersOf("CookieJar", "1", "cOOkieJar", "2", "Cookie", "id=3")
        val sent = mutableListOf<Pair<String, String>>()
        headers.forEachCronetHeader { name, value -> sent.add(name to value) }
        assertEquals(listOf("Cookie" to "id=3"), sent)
    }

    @Test
    fun pendingBackgroundTasksAreInertAfterTeardown() {
        val browser = BackstageWebView()
        var calls = 0
        val task = browser.guardedTask { calls++ }
        task.run()
        browser.destroy()
        task.run()
        browser.destroy()
        assertEquals(1, calls)
    }

    @Test
    fun rssUsesWorkerPreparationAndOnlyShowsLatestTarget() = runBlocking {
        val caller = Thread.currentThread()
        val first = "https://reader.example.org/one"
        val second = "https://reader.example.org/two"
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val shown = mutableListOf<String>()
        val loader = RssPageLoader(this) { url ->
            assertNotSame(caller, Thread.currentThread())
            if (url == first) {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
            }
            setOf(url)
        }
        loader.load(first) { shown.add(first) }
        withTimeout(5000) { started.await() }
        val done = CompletableDeferred<Unit>()
        loader.load(second) {
            assertSame(caller, Thread.currentThread())
            shown.add(second)
            done.complete(Unit)
        }
        release.countDown()
        withTimeout(5000) { done.await() }
        assertEquals(listOf(second), shown)
        assertEquals(setOf(second), loader.targetFor(second)?.initialClearance)
        assertNull(loader.targetFor("https://accounts.example.com/login"))
    }
}
