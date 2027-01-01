package io.legado.app.help.update

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName
import io.legado.app.exception.NoStackTraceException
import java.time.Instant

data class AppReleaseInfo(
    val versionName: String,
    val createdAt: Long,
    val note: String,
    val name: String,
    val downloadUrl: String
)

@Keep
data class GithubRelease(
    @SerializedName("tag_name") val tagName: String?,
    val assets: List<Asset>?,
    val body: String?
) {
    private val version: String
        get() = tagName.orEmpty().withoutVersionPrefix()

    fun gitReleaseToAppReleaseInfo(): List<AppReleaseInfo> =
        assets.orEmpty().filter { it.isValid && it.matchesVersion(version) }.map {
            AppReleaseInfo(version, it.timestamp, body.orEmpty(), it.name, it.apkUrl)
        }

    internal fun selectUpdate(currentVersion: String, packageName: String): AppReleaseInfo {
        if (compareVersion(version, currentVersion) <= 0) {
            throw NoStackTraceException("已是最新版本")
        }
        val prefix = if (packageName == "io.legado.app.debug") "ReadR_app_" else "ReadR_release_"
        return gitReleaseToAppReleaseInfo()
            .filter { it.name.startsWith(prefix, ignoreCase = true) && it.name.length > prefix.length + 4 }
            .maxByOrNull { it.createdAt }
            ?: throw NoStackTraceException("未找到适用安装包")
    }
}

@Keep
data class Asset(
    @SerializedName("browser_download_url") val apkUrl: String,
    @SerializedName("content_type") val contentType: String,
    @SerializedName("created_at") val createdAt: String?,
    val name: String,
    val state: String
) {
    val isValid: Boolean
        get() = state == "uploaded" && name.endsWith(".apk", ignoreCase = true) &&
            (contentType == "application/vnd.android.package-archive" ||
                contentType == "application/octet-stream") && apkUrl.isNotBlank()

    internal fun matchesVersion(version: String): Boolean {
        val embedded = apkVersion.find(name.substringBeforeLast('.')) ?: return true
        return embedded.groupValues[1] == version
    }

    val timestamp: Long
        get() = createdAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
}

private val apkVersion = Regex("""(?:^|[_-])[vV]?(\d+(?:[.+-][^_]+)?)(?=_|$)""")

private fun String.withoutVersionPrefix() = trim().removePrefix("v").removePrefix("V")

/** Compare numeric components, then prerelease identifiers. Build metadata has no precedence. */
internal fun compareVersion(left: String, right: String): Int {
    val a = left.withoutVersionPrefix().substringBefore('+')
    val b = right.withoutVersionPrefix().substringBefore('+')
    fun core(version: String): List<Long> {
        // Ignore a trailing nonnumeric filename fragment from older update checks (e.g. 1.0.16.a).
        val numbers = version.substringBefore('-').split('.').takeWhile { it.toLongOrNull() != null }
        if (numbers.isEmpty()) throw NoStackTraceException("无法识别版本号：$version")
        return numbers.map { it.toLong() }
    }
    val first = core(a)
    val second = core(b)
    for (i in 0 until maxOf(first.size, second.size)) {
        val order = first.getOrElse(i) { 0L }.compareTo(second.getOrElse(i) { 0L })
        if (order != 0) return order
    }
    val preA = a.substringAfter('-', "")
    val preB = b.substringAfter('-', "")
    if (preA.isEmpty() || preB.isEmpty()) return preA.isEmpty().compareTo(preB.isEmpty())

    val idsA = preA.split('.')
    val idsB = preB.split('.')
    for (i in 0 until minOf(idsA.size, idsB.size)) {
        val x = idsA[i].toLongOrNull()
        val y = idsB[i].toLongOrNull()
        val order = when {
            x != null && y != null -> x.compareTo(y)
            x != null -> -1
            y != null -> 1
            else -> idsA[i].compareTo(idsB[i])
        }
        if (order != 0) return order
    }
    return idsA.size.compareTo(idsB.size)
}
