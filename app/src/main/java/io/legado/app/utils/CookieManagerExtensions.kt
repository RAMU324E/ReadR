package io.legado.app.utils

import android.webkit.CookieManager
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

fun CookieManager.removeCookie(url: String) {
    runCatching {
        cookieExpirations(url, readCookie = ::getCookie).forEach { (target, header) ->
            setCookie(target, header)
        }
        flush()
    }
}

internal fun cookieExpirations(
    url: String,
    subDomain: String? = NetworkUtils.getSubDomainOrNull(url),
    readCookie: (String) -> String?
): List<Pair<String, String>> = buildList {
    val parsed = url.toHttpUrlOrNull() ?: return@buildList
    val host = parsed.host
    val isIp = ':' in host || host.all { it == '.' || it in '0'..'9' }
    val site = subDomain?.lowercase()?.takeIf { !isIp && (host == it || host.endsWith(".$it")) } ?: host
    val paths = linkedSetOf("/")
    parsed.encodedPath.forEachIndexed { i, c ->
        if (i > 0 && c == '/') {
            paths.add(parsed.encodedPath.substring(0, i))
            paths.add(parsed.encodedPath.substring(0, i + 1))
        }
    }
    paths.add(parsed.encodedPath)
    // A literal semicolon would start another Set-Cookie attribute.
    val cookiePaths = paths.filterNot { ';' in it }
    for (domain in setOf(host, site)) {
        val scopes = mutableListOf("")
        if (!isIp && '.' in site) {
            var suffix = domain
            while (suffix != site) {
                scopes.add("Domain=.$suffix; ")
                suffix = suffix.substringAfter('.')
            }
            scopes.add("Domain=.$site; ")
        }
        for (scheme in listOf("https", "http")) {
            val origin = "$scheme://" + if (':' in domain) "[$domain]" else domain
            val queries = paths.mapTo(mutableSetOf()) { origin + it }
            if (domain == host && scheme == parsed.scheme) queries.add(url)
            val names = queries.flatMap { readCookie(it).orEmpty().split(';') }
                .map { it.substringBefore('=').trim() }.filter { it.isNotBlank() }.toSet()
            val secure = if (scheme == "https") "; Secure" else ""
            val expiry = "Max-Age=0; Expires=Wed, 31 Dec 2000 23:59:59 GMT$secure"
            for (name in names) {
                if (name.startsWith("__Host-")) {
                    if (scheme == "https") add("$origin/" to "$name=; Path=/; $expiry")
                    continue
                }
                if (scheme != "https" && name.startsWith("__Secure-")) continue
                for (scope in scopes) for (path in cookiePaths) {
                    add("$origin/" to "$name=; ${scope}Path=$path; $expiry")
                }
            }
        }
    }
}
