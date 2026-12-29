package io.legado.app.help.http

import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.BookSource
import io.legado.app.help.CacheManager
import io.legado.app.lib.cronet.NewCallBack
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.model.analyzeRule.AnalyzeUrl.Companion.getMediaItem
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.cookieExpirations
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class CookieStoreTest {
    private val url = "https://reader.example.org/chapter"
    // Match AnalyzeUrl's storage key even when Android's public suffix asset is unavailable.
    private val domain = NetworkUtils.getSubDomain(url)
    private val session = "${domain}_session_cookie"
    private val stored = "${domain}_cookie"
    private val backing = mutableMapOf<String, String>()
    private val markerKey = "${domain}_deleted_cookies"

    private fun reloadDeletions() {
        CookieStore.deletions = CookieDeletions(backing::get) { key, value ->
            if (value == null) backing.remove(key) else backing[key] = value
        }
    }

    @Before
    fun seed() {
        reloadDeletions()
        CacheManager.putMemory(stored, "language=en; id=old")
        CacheManager.putMemory(session, "cf_clearance=old; __cf_bm=old; id=active")
    }

    @After
    fun clear() {
        CacheManager.deleteMemory(stored)
        CacheManager.deleteMemory(session)
        CookieStore.deletions = CookieDeletions()
    }

    private fun loginSource(jar: Boolean, sid: String = "abc") = object : BaseSource {
        override var enabledCookieJar: Boolean? = jar
        override var header: String? = """{"User-Agent":"reader","cookie":"language=en; sid=default"}"""
        override var concurrentRate: String? = null
        override var loginUrl: String? = null
        override var loginUi: String? = null
        override var jsLib: String? = null
        override fun getKey() = url
        override fun getTag() = "reader"
        override fun getLoginHeader() = """{"Cookie":"sid=$sid; cf_clearance=old"}"""
    }

    private fun outgoing(analyze: AnalyzeUrl): Map<String, String> {
        val request = Request.Builder().url(analyze.url).apply { addHeaders(analyze.requestHeaders()) }.build()
        val wire = if (request.header("CookieJar") != null) CookieManager.loadRequest(request) else request
        assertNull(wire.header(CookieManager.inheritedCookieHeader))
        return CookieStore.cookieToMap(wire.header("Cookie").orEmpty())
    }

    @Test
    fun removeCookieCoversSecureHostAndDomainScopesOnlyUpToTheSite() {
        val target = "https://reader.books.example.org/read/1"
        val queries = mutableSetOf<String>()
        val writes = cookieExpirations(target, "example.org") {
            queries.add(it)
            if (it == target) "  cf_clearance=live; =ignored" else null
        }
        for (scheme in listOf("https", "http")) {
            for (host in listOf("reader.books.example.org", "example.org")) {
                assertTrue("$scheme://$host/read/1" in queries)
            }
        }
        val root = "Path=/; Max-Age=0; Expires=Wed, 31 Dec 2000 23:59:59 GMT; Secure"
        assertTrue(writes.all { it.first == "https://reader.books.example.org/" })
        val headers = writes.map { it.second }
        assertTrue("cf_clearance=; $root" in headers)
        assertEquals(listOf("/", "/read", "/read/", "/read/1"),
            headers.filterNot { "Domain=" in it }.map { it.substringAfter("Path=").substringBefore(';') })
        for (scope in listOf("reader.books.example.org", "books.example.org", "example.org")) {
            assertTrue("cf_clearance=; Domain=.$scope; $root" in headers)
        }
        assertTrue(headers.all { it.startsWith("cf_clearance=; ") && "Domain=.org;" !in it })
        for (ip in listOf("127.0.0.1", "0.0.0.0", "[::1]")) {
            val local = cookieExpirations("https://$ip/") { "sid=active" }
            assertTrue(local.isNotEmpty())
            assertTrue(local.none { "Domain=" in it.second })
        }
    }

    @Test
    fun syncFromWebViewPersistsExistingClearanceWithoutAutoConfirming() {
        CacheManager.putMemory(stored, "")
        CacheManager.deleteMemory(session)
        val initial = setOf("live")
        val writes = mutableListOf<String>()
        val cookies = CookieManager.syncFromWebView(url, url, initial, { "cf_clearance=live" }) {
            writes.add(it.cookie)
        }
        assertEquals(listOf("cf_clearance=live"), writes)
        assertEquals(writes, cookies)
        assertEquals("cf_clearance=live", CookieStore.getCookie(url))
        assertFalse(VerificationPageState().completed(initial, cookies))
    }

    @Test
    fun staleWebViewSnapshotCannotRestoreDeletedCookieButRenewalCan() {
        CacheManager.putMemory(stored, "sid=persistent; language=en")
        CacheManager.putMemory(session, "sid=old")
        val deleted = headersOf("Set-Cookie", "sid=; Max-Age=0; Path=/")
        repeat(2) { CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), deleted) {} }
        val writes = mutableListOf<String>()
        CookieStore.replaceWebViewCookie(url, "sid=old") { writes.add(it.cookie) }
        assertEquals(emptyList<String>(), writes)
        CookieStore.replaceWebViewCookie(url, "sid=old; language=fr") { writes.add(it.cookie) }
        assertEquals("language=fr", CookieStore.getCookie(url))
        assertEquals(setOf("old"), CookieStore.deletions[domain]["sid"])
        CookieStore.replaceWebViewCookie(url, "sid=new") { writes.add(it.cookie) }
        assertEquals("new", CookieStore.getKey(url, "sid"))
        assertEquals(listOf("language=fr", "language=fr; sid=new"), writes)
        assertNull(backing[markerKey])
    }

    @Test
    fun deletedClearanceCannotTriggerConfirmationOrMaskRenewedValue() {
        CacheManager.putMemory(session, "cf_clearance=old==")
        CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headersOf("Set-Cookie", "cf_clearance=; Max-Age=0")) {}
        assertNull(CookieStore.filterWebViewSnapshot(url, "cf_clearance=old=="))
        val snapshot = "cf_clearance=new==; cf_clearance=old=="
        assertEquals("cf_clearance=new==", CookieStore.filterWebViewSnapshot(url, snapshot))
        CookieStore.replaceWebViewCookie(url, snapshot) {}
        assertEquals("new==", CookieStore.getKey(url, "cf_clearance"))
    }

    @Test
    fun deletedLoginCookieStaysDeletedAfterRestartUntilExplicitLogin() {
        val source = loginSource(true)
        CacheManager.deleteMemory(session)
        CookieStore.updateCookieCache(url, "sid=abc; cf_clearance=fresh", merge = false)
        var persisted = ""
        CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headersOf("Set-Cookie", "sid=; Max-Age=0")) {
            persisted = it.cookie
        }
        assertEquals(setOf(markerKey), backing.keys)
        CacheManager.deleteMemory(stored)
        reloadDeletions()
        CacheManager.putMemory(stored, persisted)
        CookieStore.replaceWebViewCookie(url, "sid=abc") { error("Stale snapshot was persisted") }
        assertEquals(mapOf("language" to "en", "cf_clearance" to "fresh"), outgoing(AnalyzeUrl(url, source = source)))
        // Explicit login writes use the normal merge path, even if the server reuses the value.
        CookieStore.updateCookieCache(url, "sid=abc", merge = true)
        assertNull(backing[markerKey])
        reloadDeletions()
        assertEquals("abc", outgoing(AnalyzeUrl(url, source = source))["sid"])
    }

    @Test
    fun scopedDeletesKeepLiveReplacementAndSecurePrefix() {
        val headers = headersOf(
            "Set-Cookie", "sid=live; Path=/other",
            "Set-Cookie", "sid=; Path=/; Max-Age=0",
            "Set-Cookie", "sid=; Domain=reader.example.org; Path=/; Max-Age=0",
            "Set-Cookie", "__Host-session=; Path=/; Max-Age=0; Secure"
        )
        val expired = CookieManager.responseCookies(url.toHttpUrl(), headers).first
        assertEquals(listOf(true, false), expired.filter { it.name == "sid" }.map { it.hostOnly })
        assertEquals("__Host-session=; Path=/; Max-Age=0; Secure", CookieManager.expiryWrite(expired.last()))
        CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headers) {}
        assertEquals("live", CookieStore.getKey(url, "sid"))
    }

    @Test
    fun deletionUsesExactCookieScopeAndCapturesChromiumOnlyValue() {
        val target = "https://reader.books.example.org/read/chapter".toHttpUrl()
        val deletion = "sid=; Domain=books.example.org; Path=/read; Max-Age=0"
        // Parse at the declared domain because Android's public suffix asset is unavailable on the JVM.
        val origin = target.newBuilder().host("books.example.org").build()
        val cookie = requireNotNull(Cookie.parse(origin, deletion))
        assertTrue(cookie.matches(target))
        assertEquals("sid=; Domain=.books.example.org; Path=/read; Max-Age=0", CookieManager.expiryWrite(cookie))
        val hostDeletion = "sid=; Path=/read; Max-Age=0"
        val hostOnly = requireNotNull(Cookie.parse(target, hostDeletion))
        assertEquals("sid=; Path=/read; Max-Age=0", CookieManager.expiryWrite(hostOnly))

        val site = NetworkUtils.getSubDomain(target.toString())
        CacheManager.putMemory("${site}_cookie", "")
        try {
            CookieManager.saveCookiesFromHeaders(
                target, headersOf("Set-Cookie", hostDeletion, "Set-Cookie", "unknown=; Max-Age=0"),
                readWebViewCookie = { if (it == target.toString()) "sid=chromiumOnly" else null }
            ) {}
            assertEquals(setOf("chromiumOnly"), CookieStore.deletions[site]["sid"])
            assertNull(CookieStore.filterWebViewSnapshot(target.toString(), "unknown=stale"))
            assertNull(CookieStore.filterWebViewSnapshot(target.toString(), "sid=chromiumOnly"))
            assertEquals("sid=new", CookieStore.filterWebViewSnapshot(target.toString(), "sid=new"))
        } finally {
            CacheManager.deleteMemory("${site}_cookie")
        }
    }

    @Test
    fun sessionRenewalDoesNotRestoreDeletedLoginAfterRestart() {
        val source = loginSource(jar = true, sid = "old")
        CacheManager.deleteMemory(session)
        CacheManager.putMemory(stored, "sid=appOld")
        var persisted = "sid=appOld"
        CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headersOf("Set-Cookie", "sid=; Max-Age=0"),
            readWebViewCookie = { "sid=browserOld" }) {
            persisted = it.cookie
        }
        CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headersOf("Set-Cookie", "sid=sessionNew")) {
            error("Session-only cookie must not be persisted")
        }
        assertEquals("sessionNew", outgoing(AnalyzeUrl(url, source = source))["sid"])
        CacheManager.deleteMemory(session)
        CacheManager.deleteMemory(stored)
        reloadDeletions()
        CacheManager.putMemory(stored, persisted)
        assertEquals(setOf("appOld", "browserOld"), CookieStore.deletions[domain]["sid"])
        assertNull(CookieStore.filterWebViewSnapshot(url, "sid=appOld; sid=browserOld"))
        assertNull(outgoing(AnalyzeUrl(url, source = source))["sid"])
    }

    @Test
    fun savedLoginNeverOverridesFreshClearanceOrRestoresDeletedSession() {
        CacheManager.deleteMemory(session)
        for (jar in listOf(true, false)) {
            CookieStore.updateCookieCache(url, "sid=abc; cf_clearance=old", merge = false)
            CookieStore.updateCookieCache(url, "cf_clearance=fresh", merge = true)
            val source = loginSource(jar)
            val current = mapOf("language" to "en", "sid" to "abc", "cf_clearance" to "fresh")
            assertEquals(current, outgoing(AnalyzeUrl(url, source = source)))
            CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headersOf("Set-Cookie", "sid=; Max-Age=0")) {}
            assertEquals(current - "sid", outgoing(AnalyzeUrl(url, source = source)))
            CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headersOf("Set-Cookie", "sid=renewed")) {}
            assertEquals("renewed", outgoing(AnalyzeUrl(url, source = source))["sid"])
        }
    }

    @Test
    fun explicitCookieOverridesLiveAndInheritedValuesInBothModes() {
        CacheManager.deleteMemory(session)
        CookieStore.updateCookieCache(url, "sid=old; cf_clearance=fresh", merge = false)
        for (jar in listOf(true, false)) {
            val source = loginSource(jar)
            val options = url + """,{"headers":{"cookie":"sid=explicit"}}"""
            val explicit = AnalyzeUrl(url, source = source, headerMapF = mapOf("Cookie" to "sid=explicit"))
            assertEquals("explicit", outgoing(explicit)["sid"])
            val cookies = outgoing(AnalyzeUrl(options, source = source))
            assertEquals("explicit", cookies["sid"])
            assertEquals("fresh", cookies["cf_clearance"])
            assertEquals("en", cookies["language"])
        }
    }

    @Test
    fun freshWebViewValuesReplaceOnlyConflictingSessions() {
        val row = CookieStore.updateCookieCache(url, "cf_clearance=new==; __cf_bm=fresh", true)!!
        assertEquals(domain, row.url)
        assertEquals("language=en; id=old; cf_clearance=new==; __cf_bm=fresh", row.cookie)
        assertEquals("id=active", CookieManager.getSessionCookie(domain))
        assertEquals("new==", CookieStore.getKey(url, "cf_clearance"))
        assertEquals("fresh", CookieStore.getKey(domain, "__cf_bm"))
        assertEquals("active", CookieStore.getKey(url, "id"))
        assertEquals("en", CookieStore.getKey(domain, "language"))
    }

    @Test
    fun explicitSetReplacesPersistentValuesAndClearsLastConflictingSession() {
        CacheManager.putMemory(session, "cf_clearance=old")
        CookieStore.updateCookieCache(domain, "cf_clearance=fresh", false)
        assertNull(CookieManager.getSessionCookie(domain))
        assertEquals("cf_clearance=fresh", CookieStore.getCookie(domain))
    }

    @Test
    fun laterHttpSessionStillWinsAfterUnrelatedPersistentUpdate() {
        CookieStore.updateCookieCache(domain, "cf_clearance=first", true)
        CacheManager.putMemory(session, "cf_clearance=second")
        CookieStore.updateCookieCache(domain, "theme=dark", true)
        assertEquals("second", CookieStore.getKey(url, "cf_clearance"))
        assertEquals("dark", CookieStore.getKey(url, "theme"))
    }

    @Test
    fun emptyWebViewResultsNeverReplaceStoredCookies() {
        val before = CookieStore.getCookie(domain)
        for (empty in listOf(null, "", "  ", ";;", "invalid")) {
            assertNull(CookieStore.updateCookieCache(domain, empty, true))
            assertEquals(before, CookieStore.getCookie(domain))
        }
        assertNull(CookieManager.mergeCookies(null, null))
    }

    @Test
    fun removingLastSessionKeyDoesNotLeaveStaleCache() {
        CacheManager.putMemory(session, "sid=old")
        CookieManager.removeCookie(domain, "sid")
        assertNull(CookieManager.getSessionCookie(domain))
        assertEquals("language=en; id=old", CookieStore.getCookie(domain))
    }

    @Test
    fun passiveExternalRedirectKeepsBothSitesIsolated() {
        val current = "https://accounts.google.com/signin"
        val base = "https://reader.example.com"
        val external = "sid=private; cf_clearance=external"
        val site = "sid=reader; lang=en"
        val updates = CookieManager.webViewUpdates(
            current, base, site, external
        )
        assertEquals(external, updates[NetworkUtils.getSubDomain(current)])
        assertEquals(site, updates[NetworkUtils.getSubDomain(base)])
        assertNull(updates[domain])
        val emptyBase = CookieManager.webViewUpdates(current, url, null, external)
        assertEquals(mapOf(NetworkUtils.getSubDomain(current) to external), emptyBase)
    }

    @Test
    fun currentSiteMatchingSourceNeverReceivesOtherBaseCookies() {
        val base = "https://login.example.com"
        val updates = CookieManager.webViewUpdates(url, base, "auth=private", "id=reader")
        assertEquals(mapOf(NetworkUtils.getSubDomain(base) to "auth=private", domain to "id=reader"), updates)
    }

    @Test
    fun sameSiteRedirectRefreshesClearanceOnlyUnderTheDestination() {
        val base = "https://reader.example.org/"
        val updates = CookieManager.webViewUpdates(
            url, base, "lang=en; cf_clearance=old", "cf_clearance=new"
        )
        assertEquals("lang=en; cf_clearance=new", updates[domain])
        assertEquals(setOf(domain), updates.keys)
    }

    @Test
    fun manualConfirmationNeverImportsExternalClearance() {
        val mirror = "https://mirror.example.net/read"
        val mirrorCookies = "cf_clearance=fresh; auth=private"
        val updates = CookieManager.webViewUpdates(
            mirror, url, "sid=reader; cf_clearance=old", mirrorCookies
        )
        assertEquals(mirrorCookies, updates[NetworkUtils.getSubDomain(mirror)])
        assertEquals("sid=reader; cf_clearance=old", updates[domain])
        val noClearance = CookieManager.webViewUpdates(mirror, url, null, mirrorCookies)
        assertNull(noClearance[domain])
    }

    @Test
    fun externalInitialLoginDoesNotAliasItsCookiesToTheReader() {
        val login = "https://accounts.example.com/auth"
        val updates = CookieManager.webViewUpdates(login, login, "auth=secret", "auth=secret")
        assertEquals(mapOf(NetworkUtils.getSubDomain(login) to "auth=secret"), updates)
    }

    @Test
    fun emptyDestinationNeverFallsBackToOpaqueKeys() {
        val mirror = "https://reader.example.net/read"
        val key = NetworkUtils.getSubDomain(mirror) + "_cookie"
        try {
            CacheManager.putMemory("legacy_cookie", "id=legacy")
            CacheManager.putMemory(key, "")
            assertEquals("", CookieManager.requestCookies(mirror))
            assertEquals("", CookieManager.requestCookies("legacy"))
            CacheManager.putMemory(key, "id=mirror")
            assertEquals("id=mirror", CookieManager.requestCookies(mirror))
        } finally {
            CacheManager.deleteMemory(key)
            CacheManager.deleteMemory("legacy_cookie")
        }
    }

    @Test
    fun redirectedRequestDropsEveryInheritedCookieBeforeDestinationLookup() {
        val original = Request.Builder().url("https://other.example.net/start")
            .addHeader("cookie", "auth=private").addHeader("COOKIE", "id=other")
            .header("Referer", "https://other.example.net").build()
        val same = original.newBuilder().url("https://other.example.net/next").build()
        assertEquals(2, CookieManager.redirectHeaders(same, original.url).headers("Cookie").size)
        val next = CookieManager.redirectHeaders(same.newBuilder().url(url).build(), same.url)
        assertNull(next.header("Cookie"))
        assertEquals(original.header("Referer"), next.header("Referer"))
        assertEquals(CookieStore.getCookie(url), CookieManager.loadRequest(next).header("Cookie"))
    }

    @Test
    fun skipsEmptySnapshotsAndNonTargetPages() {
        assertEquals(emptyMap<String, String>(), CookieManager.webViewUpdates(url, url, null, " "))
        for (current in listOf("about:blank", "https://challenges.cloudflare.com/")) {
            val updates = CookieManager.webViewUpdates(current, url, "id=a", "sid=x")
            assertEquals(emptyMap<String, String>(), updates)
        }
    }

    @Test
    fun redirectAndRetryReadCurrentStoreWithoutReplayingDeletedCookies() = runBlocking {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val endpoint = "http://127.0.0.1:${server.localPort}/read"
        val key = "${NetworkUtils.getSubDomain(endpoint)}_cookie"
        val attempts = CopyOnWriteArrayList<String>()
        val serve = FutureTask {
            repeat(4) {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    check(input.readLine().startsWith("GET "))
                    var cookie = ""
                    while (true) {
                        val line = input.readLine() ?: error("Unexpected end of headers")
                        if (line.isEmpty()) break
                        val name = line.substringBefore(':')
                        check(!CookieManager.isInternalHeader(name))
                        if (name.equals("Cookie", true)) cookie = line.substringAfter(':').trim()
                    }
                    attempts.add(cookie)
                    val status = when (attempts.size) {
                        1 -> "302 Found\r\nLocation: /next\r\nSet-Cookie: sid=; Max-Age=0; Path=/"
                        2 -> "503 Service Unavailable"
                        else -> "200 OK"
                    }
                    val reply = "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(reply.toByteArray(Charsets.US_ASCII))
                }
            }
        }
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .addNetworkInterceptor(cookieInterceptor { response ->
                CookieManager.saveCookiesFromHeaders(response.request.url, response.headers) {}
            }).build()
        try {
            thread(isDaemon = true, name = "cookie-loopback") { serve.run() }
            CacheManager.putMemory(key, "sid=old; lang=en")
            val book = BookSource(
                bookSourceUrl = endpoint, enabledCookieJar = true,
                header = """{"User-Agent":"reader","Cookie":"sid=baseline"}"""
            )
            val options = endpoint + """,{"headers":{"Cookie":"lang=fr"}}"""
            val analyze = AnalyzeUrl(options, source = book, hasLoginHeader = false)
            client.newCallResponse(retry = 1) {
                url(endpoint)
                addHeaders(analyze.requestHeaders())
            }.use { assertEquals(200, it.code) }
            assertEquals(listOf("sid=old; lang=fr", "lang=fr", "lang=fr"), attempts)
            CacheManager.putMemory(key, "sid=old")
            val explicit = AnalyzeUrl(endpoint, source = book, headerMapF = mapOf("Cookie" to "sid=fresh"))
            client.newCallResponse {
                url(endpoint)
                addHeaders(explicit.requestHeaders())
            }.close()
            serve.get(5, TimeUnit.SECONDS)
            assertEquals("sid=fresh", attempts.last())
        } finally {
            server.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            CacheManager.deleteMemory(key)
        }
    }

    @Test
    fun sameSiteCronetRedirectReloadsStoreAndKeepsOnlyExplicitOverrides() {
        CacheManager.putMemory(stored, "sid=old; lang=en")
        CacheManager.deleteMemory(session)
        val analyze = AnalyzeUrl(
            url, source = BookSource(bookSourceUrl = url), headerMapF = mapOf("Cookie" to "lang=fr")
        )
        val template = Request.Builder().url(url).apply { addHeaders(analyze.requestHeaders()) }.build()
        val callback = NewCallBack(template, OkHttpClient().newCall(template), 1000)
        assertEquals("sid=old; lang=fr", callback.networkRequest().header("Cookie"))
        assertEquals("lang=fr", callback.originalRequest.header("Cookie"))
        CookieManager.saveCookiesFromHeaders(template.url, headersOf("Set-Cookie", "sid=; Max-Age=0")) {}
        callback.originalRequest = CookieManager.redirectHeaders(
            callback.originalRequest.newBuilder().url("$url/next").build(), template.url
        )
        assertEquals("lang=fr", callback.networkRequest().header("Cookie"))
    }

    @Test
    fun glideAndMediaKeepLiveCookieJarAndOnlySnapshotWhenDisabled() {
        CacheManager.putMemory(stored, "sid=old; lang=en")
        CacheManager.deleteMemory(session)
        val book = BookSource(bookSourceUrl = url, enabledCookieJar = true)
        val input = mapOf("cookie" to "sid=fresh")
        val analyze = AnalyzeUrl(url, source = book, headerMapF = input)
        val snapshot = analyze.requestHeaders(useNetworkJar = false)
        assertEquals("sid=fresh; lang=en", snapshot["Cookie"])
        assertNull(snapshot["CookieJar"])
        assertEquals(input + ("CookieJar" to "1"), analyze.requestHeaders())
        assertEquals(input + ("CookieJar" to "1"), analyze.getGlideUrl().headers)
        assertEquals(input + ("CookieJar" to "1"), analyze.getMediaItem { _, headers -> headers })
        book.enabledCookieJar = false
        val disabled = AnalyzeUrl(url, source = book, headerMapF = input)
        assertEquals(snapshot, disabled.getGlideUrl().headers)
        assertEquals(snapshot, disabled.getMediaItem { _, headers -> headers })
    }

    @Test
    fun expiredCookiesAreDeletedFromBothStoresInOneWrite() {
        CacheManager.putMemory(stored, "language=en; id=old; token=old; sid=old")
        CacheManager.putMemory(session, "id=active; token=temp; sid=temp; unrelated=keep")
        val writes = mutableListOf<String>()
        CookieManager.saveCookiesFromHeaders(url.toHttpUrl(), headersOf(
            "Set-Cookie", "id=; Max-Age=0; Path=/",
            "Set-Cookie", "token=obsolete; Expires=Wed, 01 Jan 2020 00:00:00 GMT",
            "Set-Cookie", "sid=",
            "Set-Cookie", "theme=dark; Max-Age=3600",
            "Set-Cookie", "live=active"
        )) { writes.add(it.cookie) }
        assertEquals(listOf("language=en; theme=dark"), writes)
        assertEquals("unrelated=keep; live=active", CookieManager.getSessionCookie(domain))
        assertEquals("language=en; theme=dark; unrelated=keep; live=active", CookieStore.getCookie(url))
    }

    @Test
    fun ambiguousDuplicateDoesNotOverwriteStoredClearance() {
        CacheManager.putMemory(stored, "cf_clearance=valid")
        CacheManager.deleteMemory(session)
        val raw = "cf_clearance=old; cf_clearance=valid; sid=active"
        val clean = WebViewVerificationHelper.normalizeClearance(raw, setOf("valid", "old"))
        CookieStore.updateCookieCache(url, clean, merge = true)
        assertEquals("cf_clearance=valid; sid=active", CookieStore.getCookie(url))
        assertEquals("cf_clearance=; Path=/; Max-Age=0", CookieManager.duplicateClearanceExpiry(raw))
        assertNull(CookieManager.duplicateClearanceExpiry("cf_clearance=valid"))
    }

    @Test
    fun expiredClearanceIsNeverReinjectedOnSuccessiveDefaultLoads() {
        for (old in listOf("expired1", "expired2")) {
            val writes = CookieManager.webViewCookieWrites(
                "reader.example.org", "example.org", mapOf("cf_clearance" to old, "id" to "1"), emptyMap()
            )
            assertEquals(listOf("id=1; Path=/"), writes)
        }
    }

    @Test
    fun matchingCookiesAndSkippedClearanceDoNotModifyLiveSession() {
        val stored = mapOf("id" to "same", "cf_clearance" to "stale")
        val live = mapOf("id" to "same", "cf_clearance" to "current")
        val writes = CookieManager.webViewCookieWrites(
            "reader.example.org", "example.org", stored, live, setOf("CF_CLEARANCE")
        )
        assertEquals(emptyList<String>(), writes)
        assertEquals(emptyList<String>(), CookieManager.webViewCookieWrites(
            "reader.example.org", "example.org", live, live, emptySet()
        ))
    }

    @Test
    fun conflictingCopiesExpireBeforeReplacement() {
        val writes = CookieManager.webViewCookieWrites(
            "reader.example.org", "example.org", mapOf("sid" to "a=="), mapOf("sid" to "old"), emptySet()
        )
        assertEquals(listOf(
            "sid=; Path=/; Max-Age=0",
            "sid=; Domain=.example.org; Path=/; Max-Age=0",
            "sid=a==; Path=/"
        ), writes)
    }

    @Test
    fun localHostsAndAddressesNeverGetDomainWrites() {
        for (host in listOf("127.0.0.1", "localhost", "::1")) {
            val writes = CookieManager.webViewCookieWrites(
                host, host, mapOf("sid" to "new"), mapOf("sid" to "old"), emptySet()
            )
            assertEquals(listOf("sid=; Path=/; Max-Age=0", "sid=new; Path=/"), writes)
        }
    }
}
