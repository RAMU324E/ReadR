package io.legado.app.help.http

import android.webkit.CookieManager
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.CacheManager
import io.legado.app.utils.NetworkUtils
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Connection

@Suppress("ConstPropertyName")
object CookieManager {
    /**
     * <domain>_session_cookie 会话期 cookie，应用重启后失效
     * <domain>_cookie cookies 缓存
     */

    const val cookieJarHeader = "CookieJar"
    internal const val inheritedCookieHeader = "X-ReadR-Cookie-Defaults"
    private val DEFAULT_WEBVIEW_SKIP_KEYS = setOf("cf_clearance")

    internal fun cookieDomain(url: String): String? {
        if (NetworkUtils.getBaseUrl(url) == null) return null
        // Keep the destination's own store key even if public suffix data is unavailable.
        return NetworkUtils.getSubDomainOrNull(url) ?: NetworkUtils.getSubDomain(url)
    }

    internal fun requestCookies(url: String, inherited: String? = null, explicit: String? = null): String =
        cookieDomain(url)?.let { CookieStore.forRequest(it, inherited, explicit) } ?: explicit.orEmpty()

    internal fun isInternalHeader(name: String) =
        name.equals(cookieJarHeader, true) || name.equals(inheritedCookieHeader, true)

    internal fun credentialOrigin(source: BaseSource): String? {
        val endpoint = if (source is HttpTTS) {
            source.url.substringBefore(',').substringBefore("{{").trim()
        } else source.getKey()
        return endpoint.toHttpUrlOrNull()?.toString()
    }

    internal fun isOriginCredential(name: String) =
        name.equals("Authorization", true) || name.equals("api-key", true) || name.equals("xi-api-key", true)

    private fun sameOrigin(a: HttpUrl, b: HttpUrl) =
        a.scheme == b.scheme && a.host == b.host && a.port == b.port

    private fun sameSite(a: HttpUrl, b: HttpUrl) =
        a.host == b.host || cookieDomain(a.toString()) == cookieDomain(b.toString())

    internal fun sourceHeaders(
        headers: Map<String, String>, source: String?, destination: String?
    ): Map<String, String> {
        val from = source?.toHttpUrlOrNull()
        val to = destination?.toHttpUrlOrNull()
        return headers.filterKeys { name ->
            when {
                name.equals("Cookie", true) -> from != null && to != null && sameSite(from, to)
                isOriginCredential(name) -> from != null && to != null && sameOrigin(from, to)
                else -> true
            }
        }
    }

    internal fun webViewRedirectHeaders(
        originalUrl: String, finalUrl: String, headers: Map<String, String>, emptyBody: Boolean = false
    ): Map<String, String> {
        val from = originalUrl.toHttpUrlOrNull()
        val to = finalUrl.toHttpUrlOrNull()
        val keepCredentials = from != null && to != null && sameOrigin(from, to)
        val scoped = headers.filterKeys { name ->
            !isInternalHeader(name) &&
                (keepCredentials || (!name.equals("Cookie", true) && !isOriginCredential(name)))
        }.toMutableMap()
        if (emptyBody && keepCredentials && headers.keys.any { it.equals(cookieJarHeader, true) }) {
            val inherited = headers.entries.lastOrNull { it.key.equals(inheritedCookieHeader, true) }?.value
            val explicit = scoped.entries.lastOrNull { it.key.equals("Cookie", true) }?.value
            val cookie = requestCookies(finalUrl, inherited, explicit)
            scoped.keys.removeAll { it.equals("Cookie", true) }
            if (cookie.isNotEmpty()) scoped["Cookie"] = cookie
        }
        return scoped
    }

    internal fun redirectHeaders(request: Request, originalUrl: HttpUrl): Request {
        if (sameOrigin(originalUrl, request.url)) return request
        return request.newBuilder().apply {
            request.headers.names().filter(::isOriginCredential).forEach { removeHeader(it) }
            if (!sameSite(originalUrl, request.url)) {
                removeHeader("Cookie")
                removeHeader(inheritedCookieHeader)
            }
        }.build()
    }

    /**
     * 从响应中保存Cookies
     */
    fun saveResponse(response: Response) {
        val url = response.request.url
        val headers = response.headers
        saveCookiesFromHeaders(url, headers)
    }

    fun saveResponse(response: Connection.Response) {
        val url = response.url().toHttpUrlOrNull() ?: return
        val headers = response.multiHeaders().toHeaders()
        saveCookiesFromHeaders(url, headers)
    }

    private data class CookieScopeKey(val name: String, val domain: String, val hostOnly: Boolean, val path: String)

    internal fun responseCookies(url: HttpUrl, headers: Headers): Pair<List<Cookie>, List<Cookie>> {
        val now = System.currentTimeMillis()
        return Cookie.parseAll(url, headers).asReversed()
            .distinctBy { CookieScopeKey(it.name, it.domain, it.hostOnly, it.path) }
            .asReversed().partition { it.expiresAt <= now || it.value.isEmpty() }
    }

    internal fun saveCookiesFromHeaders(
        url: HttpUrl,
        headers: Headers,
        readWebViewCookie: (String) -> String? = { CookieManager.getInstance().getCookie(it) },
        persist: (io.legado.app.data.entities.Cookie) -> Unit = CookieStore::persist
    ) {
        val domain = cookieDomain(url.toString()) ?: return
        val (expired, replacements) = responseCookies(url, headers)
        if (expired.isEmpty() && replacements.isEmpty()) return
        val liveByName = replacements.associateBy { it.name }
        val live = liveByName.values
        val removed = expired.filterNot { it.name in liveByName }
        val snapshot = if (removed.isEmpty()) emptyMap() else {
            CookieStore.cookieToMap(runCatching { readWebViewCookie(url.toString()) }.getOrNull().orEmpty())
        }
        synchronized(CookieStore) {
            CookieStore.updateCookieCache(
                domain, live.filter { it.persistent }.getString(), merge = true,
                removed = removed.associate { it.name to snapshot[it.name].orEmpty() }
            )?.let(persist)
            updateSessionCookie(domain, live.filterNot { it.persistent }.getString())
        }
        if (expired.isNotEmpty()) expireWebViewCookies(url, domain, expired, liveByName.keys)
    }

    /**
     * 加载Cookies到请求中
     */
    fun loadRequest(request: Request): Request {
        val url = request.url.toString()
        val domain = NetworkUtils.getSubDomain(url)

        val newCookie = requestCookies(url, request.header(inheritedCookieHeader), request.header("Cookie"))
        val clean = request.newBuilder().removeHeader(inheritedCookieHeader).removeHeader(cookieJarHeader)
        if (newCookie.isEmpty()) return clean.removeHeader("Cookie").build()

        kotlin.runCatching {
            return clean.header("Cookie", newCookie).build()
        }.onFailure {
            CookieStore.removeCookie(url)
            val msg = "设置cookie出错，已清除cookie $domain"
            AppLog.put(msg, it)
        }

        return clean.removeHeader("Cookie").build()
    }

    fun getSessionCookie(domain: String): String? {
        return CacheManager.getFromMemory("${domain}_session_cookie") as? String
    }

    private fun updateSessionCookie(domain: String, cookies: String) {
        if (cookies.isBlank()) return
        // A session value temporarily overrides the deletion but does not replace it on disk.
        val ck = mergeCookies(getSessionCookie(domain), cookies) ?: return
        CacheManager.putMemory("${domain}_session_cookie", ck)
    }

    internal fun removeSessionKeys(domain: String, keys: Set<String>) {
        val session = getSessionCookie(domain)?.let(CookieStore::cookieToMap) ?: return
        if (!session.keys.removeAll(keys)) return
        val key = "${domain}_session_cookie"
        val remaining = CookieStore.mapToCookie(session)
        if (remaining == null) CacheManager.deleteMemory(key)
        else CacheManager.putMemory(key, remaining)
    }

    fun mergeCookies(vararg cookies: String?): String? {
        val cookieMap = mergeCookiesToMap(*cookies)
        return CookieStore.mapToCookie(cookieMap)
    }

    fun mergeCookiesToMap(vararg cookies: String?): MutableMap<String, String> {
        return mutableMapOf<String, String>().apply {
            cookies.forEach { if (!it.isNullOrBlank()) putAll(CookieStore.cookieToMap(it)) }
        }
    }

    /**
     * 删除单个Cookie
     */
    fun removeCookie(url: String, key: String) {
        CookieStore.removeCookieKey(url, key)
    }

    fun getCookieNoSession(url: String): String {
        val domain = NetworkUtils.getSubDomain(url)
        val cacheCookie = CacheManager.getFromMemory("${domain}_cookie") as? String

        return if (cacheCookie != null) {
            cacheCookie
        } else {
            val cookieBean = appDb.cookieDao.get(domain)
            cookieBean?.cookie ?: ""
        }
    }

    @JvmOverloads
    @Synchronized
    fun applyToWebView(url: String, skipKeys: Set<String> = DEFAULT_WEBVIEW_SKIP_KEYS) {
        if (!WebViewVerificationHelper.isTargetUrl(url)) return
        val baseUrl = NetworkUtils.getBaseUrl(url) ?: return
        val cookieManager = CookieManager.getInstance()
        val snapshot = cookieManager.getCookie(url).orEmpty()
        val existing = CookieStore.cookieToMap(snapshot)
        duplicateClearanceExpiry(snapshot)?.let { cookieManager.setCookie(baseUrl, it) }
        val stored = CookieStore.cookieToMap(CookieStore.getCookie(url))
        val host = NetworkUtils.getDomain(url)
        val domain = NetworkUtils.getSubDomain(url)
        // The two-argument overload completes each change before the next one.
        webViewCookieWrites(host, domain, stored, existing, skipKeys).forEach {
            cookieManager.setCookie(baseUrl, it)
        }
        cookieManager.flush()
    }

    internal fun duplicateClearanceExpiry(snapshot: String): String? =
        if (WebViewVerificationHelper.clearances(snapshot).size > 1) {
            // No Domain attribute: only expire the host-only cookie at the root path.
            "cf_clearance=; Path=/; Max-Age=0"
        } else null

    @Synchronized
    private fun expireWebViewCookies(url: HttpUrl, domain: String, expired: List<Cookie>, live: Set<String>) {
        runCatching {
            val manager = CookieManager.getInstance()
            for (cookie in expired) {
                if (cookie.name !in live && !CookieStore.isDeleted(domain, cookie.name)) continue
                manager.setCookie(url.toString(), expiryWrite(cookie))
            }
            manager.flush()
        }
    }

    internal fun expiryWrite(cookie: Cookie): String = buildString {
        append(cookie.name).append("=; ")
        if (!cookie.hostOnly) append("Domain=.").append(cookie.domain).append("; ")
        append("Path=").append(cookie.path).append("; Max-Age=0")
        if (cookie.secure) append("; Secure")
    }

    internal fun webViewCookieWrites(
        host: String,
        domain: String,
        stored: Map<String, String>,
        existing: Map<String, String>,
        skipKeys: Set<String> = DEFAULT_WEBVIEW_SKIP_KEYS
    ): List<String> = buildList {
        val canSetDomain = '.' in domain && !NetworkUtils.isIPAddress(host) &&
            (host.equals(domain, true) || host.endsWith(".$domain", true))
        for ((key, value) in stored) {
            if (skipKeys.any { it.equals(key, true) } || existing[key] == value) continue
            if (key in existing) {
                add("$key=; Path=/; Max-Age=0")
                if (canSetDomain) add("$key=; Domain=.$domain; Path=/; Max-Age=0")
            }
            add("$key=$value; Path=/")
        }
    }

    internal fun prepareWebView(url: String): Set<String> {
        applyToWebView(url)
        return webViewCookies(url).flatMap(WebViewVerificationHelper::clearances).toSet()
    }

    internal fun webViewCookies(vararg urls: String): List<String> {
        val manager = CookieManager.getInstance()
        return urls.distinct().filter(WebViewVerificationHelper::isTargetUrl)
            .mapNotNull { CookieStore.filterWebViewSnapshot(it, manager.getCookie(it)) }
    }

    @Synchronized
    internal fun syncFromWebView(
        currentUrl: String?,
        baseUrl: String,
        initialClearance: Set<String> = emptySet(),
        readWebViewCookie: ((String) -> String?)? = null,
        persist: (io.legado.app.data.entities.Cookie) -> Unit = CookieStore::persist
    ): List<String> {
        if (currentUrl == null || !WebViewVerificationHelper.isTargetUrl(currentUrl)) return emptyList()
        val getCookie = readWebViewCookie ?: CookieManager.getInstance().apply { flush() }::getCookie
        fun read(url: String) = WebViewVerificationHelper.normalizeClearance(
            CookieStore.filterWebViewSnapshot(url, getCookie(url)), initialClearance
        )
        val current = read(currentUrl)
        val base = when {
            currentUrl == baseUrl -> current
            WebViewVerificationHelper.isTargetUrl(baseUrl) -> read(baseUrl)
            else -> null
        }
        val updates = webViewUpdates(currentUrl, baseUrl, base, current)
        updates.forEach { (domain, value) -> CookieStore.replaceWebViewCookie(domain, value, persist) }
        return if (WebViewVerificationHelper.isVerificationPage(currentUrl, baseUrl)) {
            listOfNotNull(base, current).distinct()
        } else emptyList()
    }

    internal fun webViewUpdates(
        currentUrl: String,
        baseUrl: String,
        baseCookie: String?,
        currentCookie: String?
    ): Map<String, String> {
        if (!WebViewVerificationHelper.isTargetUrl(currentUrl)) return emptyMap()
        val current = cookieDomain(currentUrl) ?: return emptyMap()
        val base = baseUrl.takeIf(WebViewVerificationHelper::isTargetUrl)?.let(::cookieDomain)
        val updates = mutableMapOf<String, String>()
        if (base != null && !baseCookie.isNullOrBlank()) updates[base] = baseCookie
        if (!currentCookie.isNullOrBlank()) {
            mergeCookies(updates[current], currentCookie)?.let { updates[current] = it }
        }
        return updates
    }

    fun List<Cookie>.getString() = buildString {
        this@getString.forEachIndexed { index, cookie ->
            if (index > 0) append("; ")
            append(cookie.name).append('=').append(cookie.value)
        }
    }

    private fun Map<String, List<String>>.toHeaders(): Headers {
        return Headers.Builder().apply {
            this@toHeaders.forEach { (k, v) ->
                v.forEach {
                    add(k, it)
                }
            }
        }.build()
    }

}
