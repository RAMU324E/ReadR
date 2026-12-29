@file:Suppress("unused")

package io.legado.app.help.http

import androidx.annotation.Keep
import androidx.annotation.VisibleForTesting
import androidx.collection.LruCache
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern.equalsRegex
import io.legado.app.constant.AppPattern.semicolonRegex
import io.legado.app.data.appDb
import io.legado.app.data.entities.Cookie
import io.legado.app.help.CacheManager
import io.legado.app.help.http.CookieManager.getCookieNoSession
import io.legado.app.help.http.CookieManager.mergeCookiesToMap
import io.legado.app.help.http.api.CookieManagerInterface
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.removeCookie

// Accessed under the CookieStore monitor. Empty domains are cached too.
internal class CookieDeletions(
    private val read: (String) -> String? = CacheManager::get,
    private val write: (String, String?) -> Unit = { key, value ->
        if (value == null) CacheManager.delete(key) else CacheManager.put(key, value)
    }
) {
    private val memory = LruCache<String, Map<String, Set<String>>>(128)

    operator fun get(domain: String): Map<String, Set<String>> {
        val key = "${domain}_deleted_cookies"
        return memory[key] ?: read(key)?.let {
            GSON.fromJsonObject<Map<String, Set<String>>>(it).getOrNull()
                ?: GSON.fromJsonObject<Map<String, String>>(it).getOrNull()
                    ?.mapValues { (_, value) -> setOf(value) - "" }
        }.orEmpty().also { memory.put(key, it) }
    }

    fun save(domain: String, values: Map<String, Set<String>>) {
        if (values == this[domain]) return
        val key = "${domain}_deleted_cookies"
        write(key, if (values.isEmpty()) null else GSON.toJson(values))
        memory.put(key, values)
    }
}

@Keep
object CookieStore : CookieManagerInterface {

    @set:VisibleForTesting
    @set:Synchronized
    internal var deletions = CookieDeletions()

    @Synchronized
    internal fun isDeleted(domain: String, key: String) = key in deletions[domain]

    private fun recordChanges(domain: String, live: Set<String>, removed: Map<String, String>) {
        val deleted = deletions[domain]
        if (removed.isEmpty() && live.none { it in deleted }) return
        val next = deleted.toMutableMap()
        if (removed.isNotEmpty()) {
            // Capture the effective value before either store is changed. Repeated deletes
            // must not replace a known stale value with an unknown one.
            val previous = mergeCookiesToMap(getCookieNoSession(domain), CookieManager.getSessionCookie(domain))
            for ((key, webViewValue) in removed) {
                next[key] = deleted[key].orEmpty() + listOfNotNull(previous[key], webViewValue) - ""
            }
        }
        next.keys.removeAll(live)
        deletions.save(domain, next)
    }

    @Synchronized
    internal fun forRequest(domain: String, inherited: String?, explicit: String?): String {
        val defaults = cookieToMap(inherited.orEmpty())
        if (defaults.isNotEmpty()) defaults.keys.removeAll(deletions[domain].keys)
        defaults.putAll(cookieToMap(getCookie(domain)))
        defaults.putAll(cookieToMap(explicit.orEmpty()))
        return mapToCookie(defaults).orEmpty()
    }

    /**
     *保存cookie到数据库，会自动识别url的二级域名
     */
    @Synchronized
    override fun setCookie(url: String, cookie: String?) {
        updateCookieCache(url, cookie, merge = false)?.let(::persist)
    }

    @Synchronized
    override fun replaceCookie(url: String, cookie: String) {
        updateCookieCache(url, cookie, merge = true)?.let(::persist)
    }

    @Synchronized
    internal fun filterWebViewSnapshot(url: String, cookie: String?): String? {
        if (cookie.isNullOrBlank()) return null
        val deleted = deletions[NetworkUtils.getSubDomain(url)]
        if (deleted.isEmpty()) return cookie
        // Check each pair before duplicate names are collapsed or used as clearance evidence.
        return cookie.split(';').filterNot { pair ->
            val previous = deleted[pair.substringBefore('=').trim()] ?: return@filterNot false
            // Without a prior value a snapshot alone cannot establish renewal.
            previous.isEmpty() || pair.substringAfter('=', "").trim() in previous
        }.joinToString(";").takeIf { it.isNotBlank() }
    }

    @Synchronized
    internal fun replaceWebViewCookie(
        url: String, cookie: String, save: (Cookie) -> Unit = ::persist
    ) {
        val accepted = filterWebViewSnapshot(url, cookie) ?: return
        updateCookieCache(url, accepted, merge = true)?.let(save)
    }

    @Synchronized
    internal fun updateCookieCache(
        url: String, cookie: String?, merge: Boolean, removed: Map<String, String> = emptyMap()
    ): Cookie? {
        val updates = cookieToMap(cookie.orEmpty())
        if (merge && (url.isBlank() || (updates.isEmpty() && removed.isEmpty()))) return null
        val domain = NetworkUtils.getSubDomain(url)
        val value = if (merge) {
            val stored = cookieToMap(getCookieNoSession(domain))
            stored.keys.removeAll(removed.keys)
            stored.putAll(updates)
            mapToCookie(stored).orEmpty()
        } else cookie.orEmpty()
        // Only newly written keys supersede session values, not every key in the merged store.
        recordChanges(domain, updates.keys, removed)
        CookieManager.removeSessionKeys(domain, updates.keys + removed.keys)
        CacheManager.putMemory("${domain}_cookie", value)
        return Cookie(domain, value)
    }

    internal fun persist(cookie: Cookie) {
        try {
            appDb.cookieDao.insert(cookie)
        } catch (e: Exception) {
            AppLog.put("保存Cookie失败\n$e", e)
        }
    }

    @Synchronized
    internal fun removeCookieKey(url: String, key: String) {
        val domain = NetworkUtils.getSubDomain(url)
        val stored = cookieToMap(getCookieNoSession(domain))
        recordChanges(domain, emptySet(), mapOf(key to ""))
        CookieManager.removeSessionKeys(domain, setOf(key))
        if (stored.remove(key) != null) {
            val value = mapToCookie(stored).orEmpty()
            CacheManager.putMemory("${domain}_cookie", value)
            persist(Cookie(domain, value))
        }
    }

    /**
     *获取url所属的二级域名的cookie
     */
    @Synchronized
    override fun getCookie(url: String): String {
        val domain = NetworkUtils.getSubDomain(url)

        val cookie = getCookieNoSession(url)
        val sessionCookie = CookieManager.getSessionCookie(domain)

        val cookieMap = mergeCookiesToMap(cookie, sessionCookie)

        var ck = mapToCookie(cookieMap) ?: ""
        while (ck.length > 4096) {
            val removeKey = cookieMap.keys.random()
            CookieManager.removeCookie(url, removeKey)
            cookieMap.remove(removeKey)
            ck = mapToCookie(cookieMap) ?: ""
        }
        return ck
    }

    fun getKey(url: String, key: String): String {
        return cookieToMap(getCookie(url))[key].orEmpty()
    }

    @Synchronized
    override fun removeCookie(url: String) {
        val domain = NetworkUtils.getSubDomain(url)
        appDb.cookieDao.delete(domain)
        CacheManager.deleteMemory("${domain}_cookie")
        CacheManager.deleteMemory("${domain}_session_cookie")
        deletions.save(domain, emptyMap())
        android.webkit.CookieManager.getInstance().removeCookie(url)
    }

    override fun cookieToMap(cookie: String): MutableMap<String, String> {
        val cookieMap = mutableMapOf<String, String>()
        if (cookie.isBlank()) {
            return cookieMap
        }
        val pairArray = cookie.split(semicolonRegex).dropLastWhile { it.isEmpty() }.toTypedArray()
        for (pair in pairArray) {
            val pairs = pair.split(equalsRegex, 2).dropLastWhile { it.isEmpty() }.toTypedArray()
            if (pairs.size <= 1) {
                continue
            }
            val key = pairs[0].trim { it <= ' ' }
            val value = pairs[1]
            if (value.isNotBlank() || value.trim { it <= ' ' } == "null") {
                cookieMap[key] = value.trim { it <= ' ' }
            }
        }
        return cookieMap
    }

    override fun mapToCookie(cookieMap: Map<String, String>?): String? {
        if (cookieMap.isNullOrEmpty()) {
            return null
        }
        val builder = StringBuilder()
        cookieMap.keys.forEachIndexed { index, key ->
            if (index > 0) builder.append("; ")
            builder.append(key).append("=").append(cookieMap[key])
        }
        return builder.toString()
    }

    fun clear() {
        appDb.cookieDao.deleteOkHttp()
    }

}
