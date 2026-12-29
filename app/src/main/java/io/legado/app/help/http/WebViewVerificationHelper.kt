package io.legado.app.help.http

import io.legado.app.constant.AppConst
import io.legado.app.utils.NetworkUtils
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal data class InitialWebPage(
    val url: String,
    val status: Int,
    val html: String?,
    val challenge: Boolean
) {
    companion object {
        fun fromPost(baseUrl: String, response: StrResponse): InitialWebPage {
            val finalUrl = response.url
            val html = response.body?.takeIf {
                WebViewVerificationHelper.isVerificationPage(finalUrl, baseUrl)
            }
            return InitialWebPage(
                finalUrl, response.code(), html, html?.let(WebViewVerificationHelper::isChallengeHtml) == true
            )
        }
    }
}

internal class VerificationPageState {
    var transportFailed = false
    var httpError = false
    var sawChallenge = false
        private set
    var challengeOnPage = false
        private set

    val failed get() = transportFailed || httpError
    val canPoll get() = !transportFailed && (!httpError || challengeOnPage)

    fun start(synthetic: InitialWebPage? = null) {
        transportFailed = false
        httpError = synthetic != null && synthetic.status >= 400
        challengeOnPage = false
        if (synthetic?.challenge == true) markChallenge()
    }

    fun markChallenge() {
        sawChallenge = true
        challengeOnPage = true
    }

    // Called only after both the DOM and page title have cleared.
    fun completed(initial: Set<String>, cookies: List<String>): Boolean {
        if (!canPoll) return false
        val confirmed = WebViewVerificationHelper.shouldConfirm(
            sawChallenge, challengeOnPage, initial, cookies
        )
        if (confirmed) httpError = false
        return confirmed
    }
}

internal object WebViewVerificationHelper {
    const val REFETCH_TIMEOUT_MS = 15_000L
    const val challengeScript = """
        !!(window._cf_chl_opt ||
           document.querySelector('#challenge-form, #cf-challenge-running, ' +
               'script[src*="/cdn-cgi/challenge-platform/"]:not([src*="/scripts/jsd/"]), ' +
               'iframe[src*="/cdn-cgi/challenge-platform/"]:not([src*="/turnstile/"])') ||
           location.pathname.startsWith('/cdn-cgi/challenge-platform/'))
    """
    const val autoChallengeScript = "($challengeScript) || !!document.querySelector('.cf-turnstile')"

    private val challengeTitle = Regex(
        """^(?:just a moment[.…\s]*$|attention required!\s*\|\s*cloudflare\b|checking your browser\b|[请請]稍候[.。…\s]*$)""",
        RegexOption.IGNORE_CASE
    )
    private val challengeScriptUrl = Regex(
        """/cdn-cgi/challenge-platform/(?!(?:h/./)?(?:scripts/jsd|turnstile)/)""",
        RegexOption.IGNORE_CASE
    )

    fun isTargetUrl(url: String?): Boolean {
        val host = url?.toHttpUrlOrNull()?.host?.trimEnd('.') ?: return false
        return host != "challenges.cloudflare.com" && !host.endsWith(".challenges.cloudflare.com")
    }

    fun isVerificationPage(currentUrl: String?, baseUrl: String): Boolean =
        currentUrl != null && isTargetUrl(currentUrl) && isTargetUrl(baseUrl) &&
            NetworkUtils.getSubDomain(currentUrl) == NetworkUtils.getSubDomain(baseUrl)

    fun canUseRenderedPage(url: String?, baseUrl: String, mainFrameFailed: Boolean) =
        !mainFrameFailed && isVerificationPage(url, baseUrl)

    fun resultOrigin(sourceOrigin: String, intentOrigin: String?): String =
        sourceOrigin.ifEmpty { intentOrigin.orEmpty() }

    fun loginConfirmationUrl(currentUrl: String?, loginUrl: String?): String? {
        if (currentUrl == null) return null
        return currentUrl.takeIf(::isTargetUrl) ?: loginUrl?.takeIf(::isTargetUrl)
    }

    fun isChallenge(title: String?, domChallenge: Boolean): Boolean =
        domChallenge || challengeTitle.containsMatchIn(title.orEmpty().trim())

    fun isChallengeHtml(html: String): Boolean {
        if ('<' !in html) return isChallenge(html, false)
        val document = Jsoup.parse(html)
        if (isChallenge(document.title(), false) || document.getElementById("challenge-form") != null ||
            document.getElementById("cf-challenge-running") != null
        ) return true
        return document.getElementsByTag("script").any {
            it.data().contains("window._cf_chl_opt") || challengeScriptUrl.containsMatchIn(it.attr("src"))
        } || document.getElementsByTag("meta").any {
            it.attr("http-equiv").equals("refresh", true) && it.attr("content").contains("/cdn-cgi/", true)
        }
    }

    fun validContent(content: String?): String? =
        content?.takeUnless { it.isBlank() || it == "null" || isChallengeHtml(it) }

    fun clearances(cookie: String?): List<String> =
        cookie.orEmpty().split(';').mapNotNull { pair ->
            if (pair.substringBefore('=').trim() != "cf_clearance") return@mapNotNull null
            pair.substringAfter('=', "").trim().takeUnless { it.isEmpty() || it == "null" }
        }

    fun clearance(cookie: String?): String? = clearances(cookie).firstOrNull()

    // Older WebViews can return both a domain and a host cookie in either order.
    fun normalizeClearance(cookie: String?, initial: Set<String>): String? {
        val values = clearances(cookie).distinct()
        if (values.size < 2) return cookie
        val refreshed = values.filterNot(initial::contains).singleOrNull()
        val snapshot = CookieStore.cookieToMap(cookie.orEmpty())
        // Omitting an ambiguous value preserves the existing store entry during merge.
        if (refreshed == null) snapshot.remove("cf_clearance") else snapshot["cf_clearance"] = refreshed
        return CookieStore.mapToCookie(snapshot)
    }

    fun hasNewClearance(initial: Set<String>, cookies: Collection<String?>): Boolean =
        cookies.any { cookie -> clearances(cookie).any { it !in initial } }

    fun shouldConfirm(
        sawChallenge: Boolean,
        inPlace: Boolean,
        initial: Set<String>,
        cookies: List<String>
    ): Boolean {
        if (inPlace) return sawChallenge && hasNewClearance(initial, cookies)
        return sawChallenge || hasNewClearance(initial, cookies)
    }

    fun isCookieHeader(name: String): Boolean =
        name.equals("Cookie", true) || CookieManager.isInternalHeader(name)

    fun requestHeaders(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { !isCookieHeader(it) }

    fun webViewHeaders(headers: Map<String, String>, keepCookie: Boolean = false): Map<String, String> =
        headers.filterKeys { name ->
            !name.equals(AppConst.UA_NAME, true) && !CookieManager.isInternalHeader(name) &&
                (keepCookie || !name.equals("Cookie", true))
        }

    fun userAgent(headers: Map<String, String>, default: String): String? {
        val value = headers.entries.lastOrNull { it.key.equals(AppConst.UA_NAME, true) }?.value
        // HttpHelper treats the literal "null" as an explicit request to omit the override.
        return if (value == "null") null else value?.takeIf { it.isNotBlank() } ?: default
    }
}
