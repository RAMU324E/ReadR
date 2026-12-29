package io.legado.app.help.http

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewVerificationHelperTest {
    private val helper = WebViewVerificationHelper
    private val base = "https://reader.example.org/start"

    private fun postPage(url: String, status: Int, html: String): InitialWebPage {
        val response = StrResponse(url, html).raw.newBuilder().code(status).build()
        return InitialWebPage.fromPost(base, StrResponse(response, html))
    }

    @Test
    fun externalPostRedirectIsLoadedDirectlyNeverAsSyntheticSourceHtml() {
        val finalUrl = "https://accounts.example.net/login"
        val page = postPage(finalUrl, 200, "<script>window._cf_chl_opt = {}</script>")
        assertEquals(finalUrl, page.url)
        assertNull(page.html)
        assertFalse(page.challenge)
        val same = postPage("https://reader.example.org/read", 200, "<p>chapter</p>")
        assertEquals("https://reader.example.org/read", same.url)
        assertEquals("<p>chapter</p>", same.html)
    }

    @Test
    fun plainPostErrorCannotBecomeRenderedFallbackUntilNextNavigation() {
        val page = postPage(base, 403, "<h1>Forbidden</h1>")
        assertEquals(403, page.status)
        val state = VerificationPageState()
        state.start(page)
        assertFalse(state.canPoll)
        assertFalse(state.completed(emptySet(), listOf("cf_clearance=new")))
        assertFalse(helper.canUseRenderedPage(base, base, state.failed))
        state.start()
        assertTrue(helper.canUseRenderedPage(base, base, state.failed))
    }

    @Test
    fun challengeHttpErrorPollsUntilClearanceChangesButTransportFailureStops() {
        val state = VerificationPageState()
        state.start(postPage(base, 403, "<title>Just a moment...</title>"))
        assertTrue(state.sawChallenge)
        assertTrue(state.canPoll)
        assertFalse(state.completed(setOf("old"), listOf("cf_clearance=old")))
        assertTrue(state.failed)
        assertTrue(state.completed(setOf("old"), listOf("cf_clearance=new")))
        assertFalse(state.failed)
        state.start()
        state.httpError = true
        assertFalse(state.canPoll)
        state.markChallenge()
        assertTrue(state.canPoll)
        state.transportFailed = true
        assertFalse(state.canPoll)
        assertFalse(state.completed(emptySet(), listOf("cf_clearance=other")))
        state.start()
        assertTrue(state.completed(emptySet(), emptyList()))
    }

    @Test
    fun restartingChecksAfterFailedConfirmationStillRequiresFreshClearance() {
        val state = VerificationPageState()
        val initial = setOf("old")
        state.start()
        state.markChallenge()
        assertFalse(state.completed(initial, listOf("cf_clearance=old")))
        // Restarting the check is not a new main-frame navigation.
        assertTrue(state.challengeOnPage)
        assertFalse(state.completed(initial, listOf("cf_clearance=old")))
        assertTrue(state.completed(initial, listOf("cf_clearance=fresh")))
        state.start()
        assertFalse(state.challengeOnPage)
        assertTrue(state.completed(initial, emptyList()))
    }

    @Test
    fun detectsChallengeWithoutTitleAndWithLocalizedTitles() {
        assertTrue(helper.isChallenge(null, true))
        assertFalse(helper.isChallenge(null, false))
        for (title in listOf(
            "Just a moment...", " Attention Required! | Cloudflare", "Checking your browser before accessing",
            "请稍候…", "請稍候。", "Just a moment …"
        )) {
            assertTrue(title, helper.isChallenge(title, false))
            assertNull(helper.validContent("<html><TITLE>$title</TITLE></html>"))
        }
    }

    @Test
    fun rejectsChallengeMarkupAndEmptyResponsesButAcceptsReadingContent() {
        for (markup in listOf(
            "<script>window._cf_chl_opt = {}</script>",
            "<form id = 'challenge-form'>", "<div id=cf-challenge-running>",
            "<script src='/cdn-cgi/challenge-platform/h/g/orchestrate/chl_page/v1'>",
            null, "  ", "null"
        )) {
            assertNull(markup, helper.validContent(markup))
        }
        val content = "<title>Chapter 1</title><p>Just a moment... Checking your browser</p>"
        assertEquals(content, helper.validContent(content))
        val passiveScript = "<script src='/cdn-cgi/challenge-platform/scripts/jsd/main.js'></script>"
        assertEquals(passiveScript, helper.validContent(passiveScript))
        assertNull(helper.validContent("Just a moment..."))
        assertEquals("{\"data\":1}", helper.validContent("{\"data\":1}"))
    }

    @Test
    fun onlyChallengeElementsBlockContent() {
        for (content in listOf(
            "<form id=\"challenge-form-login\">", "<div id='cf-challenge-running-secondary'>",
            "<p>window._cf_chl_opt</p>", "<code>/cdn-cgi/challenge-platform/test</code>",
            "<div class='cf-turnstile'></div>", "<!-- <form id='challenge-form'> -->"
        )) assertEquals(content, helper.validContent(content))
        for (content in listOf(
            "<script>window._cf_chl_opt = {}</script>", "<form id=\"challenge-form\">",
            "<script src=\"/cdn-cgi/challenge-platform/test\"></script>",
            "<meta content='0;url=/cdn-cgi/check' http-equiv='refresh'>"
        )) assertNull(content, helper.validContent(content))
    }

    @Test
    fun renderedFallbackRequiresSameSiteAndSuccessfulMainFrame() {
        val base = "https://reader.example.org/"
        assertTrue(helper.canUseRenderedPage(base + "read", base, false))
        assertFalse(helper.canUseRenderedPage(base + "403", base, true))
        assertFalse(helper.canUseRenderedPage("https://accounts.example.com/auth", base, false))
        assertFalse(helper.canUseRenderedPage("about:blank", base, false))
    }

    @Test
    fun outgoingUserAgentIsSingleAndMatchesWebView() {
        val headers = linkedMapOf("User-Agent" to "base", "uSeR-aGeNt" to "login", "Cookie" to "old", "cookie" to "fresh")
        val request = Request.Builder().url("https://reader.example.org").apply { addHeaders(headers) }.build()
        assertEquals(listOf("login"), request.headers("User-Agent"))
        assertEquals(helper.userAgent(headers, "default"), request.header("User-Agent"))
        assertEquals(listOf("fresh"), request.headers("Cookie"))
    }

    @Test
    fun normalTitlesAndEmbeddedWidgetsDoNotBlockRenderedOrFetchedContent() {
        val widget = "<footer><form><div class='widget cf-turnstile other'>" +
            "<iframe src='https://challenges.cloudflare.com/cdn-cgi/challenge-platform/h/g/turnstile/if/'>" +
            "</iframe></div></form></footer>"
        for (title in listOf("Just a moment in time", "请稍候，马上回来", "請稍候，馬上回來")) {
            assertFalse(helper.isChallenge(title, false))
            assertEquals(title, helper.validContent(title))
            val html = "<title>$title</title><main>Chapter</main>$widget"
            assertEquals(html, helper.validContent(html))
        }
        assertNull(helper.validContent("<title>請稍候…</title>$widget"))
        assertNull(helper.validContent("<div id='cf-challenge-running'>$widget</div>"))
    }

    @Test
    fun parsesExactCookieNameAndOnlyDetectsNewNonEmptyClearance() {
        assertEquals("new=abc==", helper.clearance("a=1; cf_clearance = new=abc== ; x=3"))
        assertNull(helper.clearance("not_cf_clearance=old; cf_clearance_backup=old"))
        assertNull(helper.clearance(null))
        assertNull(helper.clearance("cf_clearance=; x=1"))
        val initial = setOf("base", "source")
        assertFalse(helper.hasNewClearance(initial, listOf(null, "cf_clearance=source", "cf_clearance=base")))
        assertFalse(helper.hasNewClearance(initial, listOf("cf_clearance=null", "__cf_bm=b")))
        assertTrue(helper.hasNewClearance(emptySet(), listOf("cf_clearance=first")))
        assertTrue(helper.hasNewClearance(initial, listOf("cf_clearance=base", "cf_clearance=new")))
    }

    @Test
    fun duplicateHostAndDomainClearancePreferTheRefreshedValueInEitherOrder() {
        val before = "cf_clearance=old; cf_clearance=older"
        val initial = helper.clearances(before).toSet()
        assertFalse(helper.hasNewClearance(initial, listOf(before)))
        for (cookies in listOf(
            "cf_clearance=new==; sid=123; cf_clearance=old",
            "cf_clearance=older; sid=123; cf_clearance=new=="
        )) {
            assertTrue(helper.hasNewClearance(initial, listOf(cookies)))
            assertEquals("cf_clearance=new==; sid=123", helper.normalizeClearance(cookies, initial))
        }
    }

    @Test
    fun completionRequiresEvidenceAndInPlaceCompletionRequiresClearance() {
        val initial = setOf("old")
        val unchanged = listOf("cf_clearance=old")
        assertFalse(helper.shouldConfirm(false, false, initial, unchanged))
        assertTrue(helper.shouldConfirm(false, false, initial, listOf("cf_clearance=new")))
        assertTrue(helper.shouldConfirm(true, false, initial, emptyList()))
        assertFalse(helper.shouldConfirm(true, true, initial, listOf("sid=123")))
        assertFalse(helper.shouldConfirm(true, true, initial, unchanged))
        assertFalse(helper.shouldConfirm(false, true, initial, listOf("cf_clearance=new")))
        assertTrue(helper.shouldConfirm(true, true, initial, listOf("cf_clearance=new")))
    }

    @Test
    fun unrelatedPagesCannotProvideAutoConfirmationEvidence() {
        val base = "https://reader.example.org/"
        assertTrue(helper.isVerificationPage(base + "chapter", base))
        assertFalse(helper.isVerificationPage("https://accounts.google.com/", base))
        assertFalse(helper.isVerificationPage("https://reader.example.org.other.net/", base))
        assertFalse(helper.isVerificationPage("https://challenges.cloudflare.com", base))
        assertFalse(helper.isVerificationPage(null, base))
    }

    @Test
    fun earlyFinishUsesIntentOriginUntilViewModelIsReady() {
        val origin = "https://source.example.org"
        assertEquals(origin, helper.resultOrigin("", origin))
        assertEquals(origin, helper.resultOrigin(origin, "other"))
        assertEquals("", helper.resultOrigin("", null))
    }

    @Test
    fun loginConfirmWaitsForLoadingOrUsesValidLoginPage() {
        val login = "https://reader.example.org/login"
        val current = "https://reader.example.org/account"
        val challenge = "https://challenges.cloudflare.com/widget"
        assertNull(helper.loginConfirmationUrl(null, login))
        assertEquals(current, helper.loginConfirmationUrl(current, login))
        assertEquals(login, helper.loginConfirmationUrl(challenge, login))
        assertEquals(login, helper.loginConfirmationUrl("about:blank", login))
        assertNull(helper.loginConfirmationUrl(challenge, "file:///login"))
        assertNull(helper.loginConfirmationUrl("about:blank", null))
    }

    @Test
    fun excludesChallengeHostAndNonWebPages() {
        for (url in listOf(
            null, "", "about:blank", "data:text/html,hello", "legado://book", "file:///tmp/page",
            "https://", "https://CHALLENGES.cloudflare.com:443/path",
            "https://reader.org@challenges.cloudflare.com./", "https://a.challenges.cloudflare.com"
        )) {
            assertFalse(url, helper.isTargetUrl(url))
        }
        assertTrue(helper.isTargetUrl("https://mirror.example.org/?next=challenges.cloudflare.com"))
        assertTrue(helper.isTargetUrl("http://localhost:8080/login"))
    }

    @Test
    fun stripsOnlyCookieHeadersFromCopyAndResolvesCaseInsensitiveUserAgent() {
        val keep = mapOf("Referer" to "https://example.org", "user-AGENT" to "reader", "X-Cookie" to "x")
        val headers = keep + mapOf("COokie" to "old", "cookieJAR" to "1", "Cookie" to "older")
        assertEquals(keep, helper.requestHeaders(headers))
        assertEquals(keep - "user-AGENT", helper.webViewHeaders(headers))
        assertEquals("old", headers["COokie"])
        assertEquals("reader", helper.userAgent(headers, "default"))
        assertEquals("default", helper.userAgent(emptyMap(), "default"))
        assertEquals("default", helper.userAgent(mapOf("user-agent" to " "), "default"))
        val omit = mapOf("user-agent" to "null")
        assertNull(helper.userAgent(omit, "default"))
        assertTrue(helper.webViewHeaders(omit).isEmpty())
        assertEquals(omit, helper.requestHeaders(omit))
    }

    @Test
    fun lastUserAgentWinsAndOnlyBackstageKeepsExplicitCookies() {
        val headers = linkedMapOf(
            "User-Agent" to "original", "Referer" to "https://reader.example.org",
            "user-agent" to "login", "cOOkie" to "sid=1", "COOKIEJAR" to "1"
        )
        assertEquals("login", helper.userAgent(headers, "default"))
        val referer = mapOf("Referer" to "https://reader.example.org")
        assertEquals(referer, helper.webViewHeaders(headers))
        headers["UsEr-AgEnT"] = "null"
        assertNull(helper.userAgent(headers, "default"))
        assertEquals(referer, helper.webViewHeaders(headers))
        assertEquals(referer + ("cOOkie" to "sid=1"), helper.webViewHeaders(headers, keepCookie = true))
    }
}
