package io.legado.app.ui.browser

import android.app.Application
import android.content.Intent
import android.util.Base64
import android.webkit.URLUtil
import android.webkit.WebView
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppConst.imagePathKey
import io.legado.app.constant.SourceType
import io.legado.app.data.entities.BaseSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.http.CookieManager
import io.legado.app.help.http.InitialWebPage
import io.legado.app.help.http.VerificationPageState
import io.legado.app.help.http.WebViewVerificationHelper
import io.legado.app.help.http.WebViewVerificationHelper.REFETCH_TIMEOUT_MS
import io.legado.app.help.http.newCallResponseBody
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.source.SourceHelp
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.ACache
import io.legado.app.utils.FileDoc
import io.legado.app.utils.GSON
import io.legado.app.utils.createFileIfNotExist
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.openOutputStream
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

internal suspend fun WebView.evaluatePage(script: String): String? = withTimeoutOrNull(5000L) {
    suspendCancellableCoroutine { continuation ->
        evaluateJavascript(script) { value ->
            if (continuation.isActive) continuation.resume(value)
        }
    }
}

internal fun verificationRequest(
    url: String, headers: Map<String, String>, source: BaseSource?, context: CoroutineContext,
    baseUrl: String
): AnalyzeUrl = AnalyzeUrl(
    url,
    headerMapF = WebViewVerificationHelper.requestHeaders(headers),
    headerOrigin = baseUrl,
    source = source,
    readTimeout = REFETCH_TIMEOUT_MS,
    callTimeout = REFETCH_TIMEOUT_MS,
    coroutineContext = context
).apply {
    // URL options can add headers after AnalyzeUrl copies headerMapF.
    headerMap.keys.removeAll(WebViewVerificationHelper::isCookieHeader)
}

class WebViewModel(application: Application) : BaseViewModel(application) {
    var intent: Intent? = null
    var baseUrl: String = ""
    internal var initialPage: InitialWebPage? = null
        private set
    val headerMap = LinkedHashMap<String, String>()
    var sourceVerificationEnable: Boolean = false
    var refetchAfterSuccess: Boolean = true
    var sourceName: String = ""
    var sourceOrigin: String = ""
    var sourceType = SourceType.book
    var initialClearance = emptySet<String>()
    var isSavingVerification = false
        private set

    fun initData(
        intent: Intent,
        success: () -> Unit
    ) {
        execute {
            this@WebViewModel.intent = intent
            val url = intent.getStringExtra("url")
                ?: throw NoStackTraceException("url不能为空")
            sourceName = intent.getStringExtra("sourceName") ?: ""
            sourceOrigin = intent.getStringExtra("sourceOrigin") ?: ""
            sourceType = intent.getIntExtra("sourceType", SourceType.book)
            sourceVerificationEnable = intent.getBooleanExtra("sourceVerificationEnable", false)
            refetchAfterSuccess = intent.getBooleanExtra("refetchAfterSuccess", true)
            val source = SourceHelp.getSource(sourceOrigin, sourceType)
            val analyzeUrl = AnalyzeUrl(url, source = source, coroutineContext = coroutineContext)
            baseUrl = analyzeUrl.url
            headerMap.clear()
            headerMap.putAll(analyzeUrl.headerMap)
            initialPage = if (analyzeUrl.isPost()) {
                InitialWebPage.fromPost(baseUrl, analyzeUrl.getStrResponseAwait(useWebView = false))
            } else null
        }.onSuccess {
            success.invoke()
        }.onError {
            context.toastOnUi("error\n${it.localizedMessage}")
            it.printOnDebug()
        }
    }

    fun saveImage(webPic: String?, path: String) {
        webPic ?: return
        execute {
            val fileName = "${AppConst.fileNameFormat.format(Date(System.currentTimeMillis()))}.jpg"
            webData2bitmap(webPic)?.let { byteArray ->
                val fileDoc = FileDoc.fromDir(path)
                val picFile = fileDoc.createFileIfNotExist(fileName)
                picFile.openOutputStream().getOrThrow().use {
                    it.write(byteArray)
                }
            } ?: throw Throwable("NULL")
        }.onError {
            ACache.get().remove(imagePathKey)
            context.toastOnUi("保存图片失败:${it.localizedMessage}")
        }.onSuccess {
            context.toastOnUi("保存成功")
        }
    }

    private suspend fun webData2bitmap(data: String): ByteArray? {
        return if (URLUtil.isValidUrl(data)) {
            okHttpClient.newCallResponseBody {
                url(data)
            }.bytes()
        } else {
            Base64.decode(data.split(",").toTypedArray()[1], Base64.DEFAULT)
        }
    }

    suspend fun syncCookies(currentUrl: String?) = withContext(Dispatchers.IO) {
        CookieManager.syncFromWebView(currentUrl, baseUrl, initialClearance)
    }

    internal suspend fun saveVerificationResult(webView: WebView, pageState: VerificationPageState): Boolean {
        if (isSavingVerification) return false
        isSavingVerification = true
        try {
            val currentUrl = webView.url
            val cookies = syncCookies(currentUrl)
            if (!sourceVerificationEnable) return true

            // A manual confirmation may arrive before the next in-place challenge check.
            if (pageState.httpError && pageState.canPoll && currentUrl == webView.url &&
                WebViewVerificationHelper.isVerificationPage(currentUrl, baseUrl) &&
                webView.evaluatePage(WebViewVerificationHelper.challengeScript) == "false" &&
                currentUrl == webView.url && !WebViewVerificationHelper.isChallenge(webView.title, false)
            ) {
                pageState.completed(initialClearance, cookies)
            }
            val rendered = if (currentUrl == webView.url &&
                WebViewVerificationHelper.canUseRenderedPage(currentUrl, baseUrl, pageState.failed)
            ) {
                webView.evaluatePage(
                    "(${WebViewVerificationHelper.challengeScript}) ? null : document.documentElement.outerHTML"
                ).takeIf { webView.url == currentUrl && !pageState.failed }
            } else null
            val result = withContext(Dispatchers.IO) {
                // The original source request may still hold its concurrency slot.
                val fetched = if (refetchAfterSuccess) withTimeoutOrNull(REFETCH_TIMEOUT_MS) { refetch() } else null
                fetched ?: run {
                    // A failed refetch may itself have returned conflicting Set-Cookie headers.
                    if (refetchAfterSuccess) syncCookies(currentUrl)
                    val page = GSON.fromJsonObject<String>(rendered).getOrNull()
                    WebViewVerificationHelper.validContent(page)
                }
            }
            if (result == null) {
                context.toastOnUi("未获取到有效页面，请完成验证后重试")
                return false
            }
            SourceVerificationHelp.setResult(sourceOrigin, result)
            return true
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            e.printOnDebug()
            context.toastOnUi("保存验证结果失败，请重试")
            return false
        } finally {
            isSavingVerification = false
        }
    }

    private suspend fun refetch(): String? {
        return try {
            val request = verificationRequest(
                intent?.getStringExtra("url") ?: return null,
                headerMap, SourceHelp.getSource(sourceOrigin, sourceType), currentCoroutineContext(), baseUrl
            )
            val response = request.getStrResponseAwait(useWebView = false)
            if (!response.isSuccessful() || !WebViewVerificationHelper.isVerificationPage(response.url, baseUrl)) return null
            WebViewVerificationHelper.validContent(response.body)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            e.printOnDebug()
            null
        }
    }

    fun disableSource(block: () -> Unit) {
        execute {
            SourceHelp.enableSource(sourceOrigin, sourceType, false)
        }.onSuccess {
            block.invoke()
        }
    }

    fun deleteSource(block: () -> Unit) {
        execute {
            SourceHelp.deleteSource(sourceOrigin, sourceType)
        }.onSuccess {
            block.invoke()
        }
    }

}
