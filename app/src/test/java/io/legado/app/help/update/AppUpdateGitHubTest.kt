package io.legado.app.help.update

import com.google.gson.Gson
import io.legado.app.exception.NoStackTraceException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateGitHubTest {
    private val releasePackage = "io.readr.app"
    private val debugPackage = "io.legado.app.debug"
    private val release = Asset(
        "https://example.org/ReadR_release_1.0.16.apk",
        "application/vnd.android.package-archive",
        "2026-01-02T00:00:00Z",
        "ReadR_release_1.0.16.apk",
        "uploaded"
    )
    private val debug = release.copy(
        name = "ReadR_app_1.0.16.APK",
        apkUrl = "https://example.org/ReadR_app_1.0.16.APK",
        contentType = "application/octet-stream",
        createdAt = "2026-01-01T00:00:00Z"
    )

    @Test
    fun comparesNumericComponentsAndIgnoresBuildMetadata() {
        assertTrue(compareVersion("1.0.10", "1.0.9") > 0)
        assertTrue(compareVersion("1.9.99", "1.10.0") < 0)
        assertTrue(compareVersion("1.0.16.1", "1.0.16") > 0)
        assertEquals(0, compareVersion("1.0.16.0", "1.0.16"))
        assertEquals(0, compareVersion("v1.0.16", "1.0.16"))
        assertEquals(0, compareVersion("V1.0.16+build.99", "1.0.16"))
        assertEquals(0, compareVersion("1.0.16.a", "1.0.16"))
    }

    @Test
    fun prereleasesPrecedeTheStableVersion() {
        val order = listOf("1.0.9", "1.0.10-alpha", "1.0.10-beta", "1.0.10-rc",
            "1.0.10-rc.2", "1.0.10-rc.10", "1.0.10")
        order.zipWithNext().forEach { (older, newer) ->
            assertTrue(compareVersion(newer, older) > 0)
            assertTrue(compareVersion(older, newer) < 0)
        }
    }

    @Test
    fun readsVersionFromGithubTagWithoutUsingTheApkExtension() {
        val json = """
            {
              "tag_name":"V1.0.16",
              "body":"Changes",
              "assets":[{
                "name":"ReadR_release_1.0.16.apk",
                "browser_download_url":"${release.apkUrl}",
                "content_type":"application/octet-stream",
                "state":"uploaded"
              }]
            }
        """.trimIndent()
        val github = Gson().fromJson(json, GithubRelease::class.java)
        val info = github.selectUpdate("1.0.9", releasePackage)
        assertEquals("1.0.16", info.versionName)
        assertEquals("Changes", info.note)
        assertEquals(release.apkUrl, info.downloadUrl)
        assertEquals("未找到适用安装包", failure(github.copy(tagName = "v1.0.17"), "1.0.16"))
    }

    @Test
    fun ignoresNewerUploadsWithTheWrongVersion() {
        val wrong = release.copy(name = "ReadR_release_1.0.15.apk", createdAt = "2026-01-03T00:00:00Z")
        val github = GithubRelease(" v1.0.16 ", listOf(wrong, release), null)
        assertEquals(release.name, github.selectUpdate("1.0.15", releasePackage).name)
    }

    @Test
    fun requiresMatchingPackageEvenWhenAnotherBuildIsNewer() {
        val github = GithubRelease("v1.0.16", listOf(release, debug), null)
        assertEquals(release.name, github.selectUpdate("1.0.15", releasePackage).name)
        assertEquals(debug.name, github.selectUpdate("1.0.15", debugPackage).name)
        val releaseOnly = github.copy(assets = listOf(release))
        assertEquals("未找到适用安装包", failure(releaseOnly, "1.0.15", debugPackage))
        assertEquals("未找到适用安装包", failure(github.copy(tagName = "v1.0.17"), "1.0.16", debugPackage))
    }

    @Test
    fun releaseRequiresAnUploadedReadrReleaseApk() {
        val github = GithubRelease("1.0.16", listOf(
            debug,
            release.copy(state = "new"),
            release.copy(name = "ReadR_release_1.0.16.apk.sha256"),
            release.copy(name = "Other_release_1.0.16.apk"),
            release.copy(contentType = "text/plain"),
            release.copy(apkUrl = "")
        ), null)
        assertEquals("未找到适用安装包", failure(github, "1.0.15"))
    }

    @Test
    fun distinguishesNoUpdateFromMissingApk() {
        val github = GithubRelease("v1.0.16", emptyList(), null)
        assertEquals("已是最新版本", failure(github, "1.0.16"))
        assertEquals("已是最新版本", failure(github, "1.0.17"))
        assertEquals("未找到适用安装包", failure(github, "1.0.15"))
        assertEquals("未找到适用安装包", failure(github.copy(assets = null), "1.0.15"))
        assertTrue(failure(github.copy(tagName = null), "1.0.15").startsWith("无法识别版本号"))
    }

    private fun failure(
        github: GithubRelease,
        currentVersion: String,
        packageName: String = releasePackage
    ): String = assertThrows(NoStackTraceException::class.java) {
        github.selectUpdate(currentVersion, packageName)
    }.message.orEmpty()
}
