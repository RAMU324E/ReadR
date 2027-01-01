package io.legado.app

import com.google.gson.Gson
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.update.AppUpdateGitHub
import io.legado.app.help.update.GithubRelease
import io.legado.app.utils.fromJsonObject
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTest {

    @Test
    fun updateApp() {
        val request = Request.Builder().url(AppUpdateGitHub.latestReleaseUrl).build()
        val body = okHttpClient.newCall(request).execute().use {
            assertTrue(it.isSuccessful)
            it.body.string()
        }

        val releaseList = Gson().fromJsonObject<GithubRelease>(body)
            .getOrElse {
                throw NoStackTraceException("获取新版本出错 " + it.localizedMessage)
            }
            .gitReleaseToAppReleaseInfo()

        assertTrue(releaseList.any { it.name.startsWith("ReadR_release_") })
        assertTrue(releaseList.all { it.downloadUrl.isNotBlank() })
        assertTrue(releaseList.all { it.versionName.isNotBlank() })
    }

}