package io.legado.app.help.update

import androidx.annotation.Keep
import io.legado.app.BuildConfig
import io.legado.app.constant.AppConst
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.http.newCallResponse
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient

@Keep
object AppUpdateGitHub : AppUpdate.AppUpdateInterface {

    internal const val latestReleaseUrl = "https://api.github.com/repos/RAMU324E/ReadR/releases/latest"

    // Use platform TLS verification independently of book-source network settings.
    private val client by lazy { OkHttpClient() }

    private suspend fun getLatestRelease(): GithubRelease {
        val body = client.newCallResponse {
            url(latestReleaseUrl)
        }.use { response ->
            if (!response.isSuccessful) {
                throw NoStackTraceException("获取新版本出错(${response.code})")
            }
            response.body.string()
        }
        return GSON.fromJsonObject<GithubRelease>(body).getOrElse {
            throw NoStackTraceException("获取新版本出错 " + it.localizedMessage)
        }
    }

    override fun check(scope: CoroutineScope): Coroutine<AppUpdate.UpdateInfo> {
        return Coroutine.async(scope) {
            val release = getLatestRelease().selectUpdate(
                AppConst.appInfo.versionName,
                BuildConfig.APPLICATION_ID
            )
            AppUpdate.UpdateInfo(release.versionName, release.note, release.downloadUrl, release.name)
        }.timeout(10000)
    }
}
