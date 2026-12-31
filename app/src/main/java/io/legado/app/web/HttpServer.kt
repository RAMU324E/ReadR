package io.legado.app.web

import android.graphics.Bitmap
import fi.iki.elonen.NanoHTTPD
import io.legado.app.api.ReturnData
import io.legado.app.api.agent.AgentAuth
import io.legado.app.api.agent.AgentRouter
import io.legado.app.api.controller.BookController
import io.legado.app.api.controller.BookSourceController
import io.legado.app.api.controller.ReplaceRuleController
import io.legado.app.api.controller.RssSourceController
import io.legado.app.api.controller.TtsController
import io.legado.app.api.controller.WebAudioData
import io.legado.app.api.controller.WebImageData
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.service.WebService
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.stackTraceStr
import io.legado.app.web.utils.AssetsWeb
import kotlinx.coroutines.runBlocking
import okio.Pipe
import okio.buffer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI

class HttpServer(port: Int) : NanoHTTPD(port) {
    private val assetsWeb = AssetsWeb("web")

    override fun serve(session: IHTTPSession): Response {
        WebService.serve()
        var returnData: ReturnData? = null
        val ct = ContentType(session.headers["content-type"]).tryUTF8()
        session.headers["content-type"] = ct.contentTypeHeader
        var uri = session.uri
        val isAgent = uri.startsWith(AgentRouter.PREFIX)
        val query = if (isAgent) "" else session.queryParameterString

        val startAt = System.currentTimeMillis()
        LogUtils.d(TAG) {
            "${session.method.name} - $uri - $query - Start($startAt)"
        }

        val origin = session.headers["origin"]
        val host = session.headers["host"]
        val originAllowed = isAllowedOrigin(origin, host)

        try {
            if (isAgent && session.method != Method.OPTIONS && session.method != Method.POST) {
                return agentResponse(session, emptyMap(), origin.takeIf { originAllowed })
            }
            when (session.method) {
                Method.OPTIONS -> {
                    if (!origin.isNullOrBlank() && !originAllowed) {
                        return jsonErrorResponse(Response.Status.FORBIDDEN, "跨站请求被拒绝")
                    }
                    val response = newFixedLengthResponse("")
                    response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
                    response.addHeader(
                        "Access-Control-Allow-Headers",
                        if (isAgent) "Authorization, X-ReadR-Token, Content-Type" else "content-type"
                    )
                    if (originAllowed && origin != null) {
                        response.addHeader("Access-Control-Allow-Origin", origin)
                        response.addHeader("Vary", "Origin")
                    }
                    return response
                }

                Method.POST -> {
                    if (!origin.isNullOrBlank() && !originAllowed) {
                        return jsonErrorResponse(
                            Response.Status.FORBIDDEN,
                            "跨站请求被拒绝",
                            closeConnection = true
                        )
                    }
                    // Reject before NanoHTTPD writes a multipart upload to disk.
                    if (isAgent) {
                        val auth = AgentAuth.authorize(session.remoteIpAddress, session.headers)
                        if (auth is AgentAuth.AuthResult.Denied) {
                            return jsonErrorResponse(auth.httpStatus, auth.message, closeConnection = true)
                        }
                    }
                    val maxBodyBytes = when (uri) {
                        "/addLocalBook", AgentRouter.UPLOAD -> MAX_UPLOAD_BODY_BYTES
                        else -> MAX_JSON_BODY_BYTES
                    }
                    val contentLength = session.headers["content-length"]?.trim()?.toLongOrNull()
                    if (contentLength != null && contentLength > maxBodyBytes) {
                        val limitMb = maxBodyBytes / (1024 * 1024)
                        return jsonErrorResponse(
                            Response.Status.PAYLOAD_TOO_LARGE,
                            "请求体超过限制（最大 ${limitMb}MB）",
                            closeConnection = true
                        )
                    }

                    val files = HashMap<String, String>()
                    session.parseBody(files)
                    if (isAgent) {
                        return agentResponse(session, files, origin.takeIf { originAllowed })
                    }
                    val postData = files["postData"]

                    returnData = runBlocking {
                        when (uri) {
                            "/saveBookSource" -> BookSourceController.saveSource(postData)
                            "/saveBookSources" -> BookSourceController.saveSources(postData)
                            "/deleteBookSources" -> BookSourceController.deleteSources(postData)
                            "/saveBook" -> BookController.saveBook(postData)
                            "/deleteBook" -> BookController.deleteBook(postData)
                            "/saveBookProgress" -> BookController.saveBookProgress(postData)
                            "/addLocalBook" -> BookController.addLocalBook(session.parameters, files)
                            "/saveReadConfig" -> BookController.saveWebReadConfig(postData)
                            "/saveRssSource" -> RssSourceController.saveSource(postData)
                            "/saveRssSources" -> RssSourceController.saveSources(postData)
                            "/deleteRssSources" -> RssSourceController.deleteSources(postData)
                            "/saveReplaceRule" -> ReplaceRuleController.saveRule(postData)
                            "/deleteReplaceRule" -> ReplaceRuleController.delete(postData)
                            "/testReplaceRule" -> ReplaceRuleController.testRule(postData)
                            "/tts" -> TtsController.synthesize(postData)
                            else -> null
                        }
                    }
                }

                Method.GET -> {
                    val parameters = session.parameters

                    returnData = when (uri) {
                        "/getBookSource" -> BookSourceController.getSource(parameters)
                        "/getBookSources" -> BookSourceController.sources
                        "/getBookshelf" -> BookController.bookshelf
                        "/getChapterList" -> BookController.getChapterList(parameters)
                        "/refreshToc" -> BookController.refreshToc(parameters)
                        "/getBookContent" -> BookController.getBookContent(parameters)
                        "/cover" -> BookController.getCover(parameters)
                        "/image" -> BookController.getImg(parameters)
                        "/getReadConfig" -> BookController.getWebReadConfig()
                        "/getRssSource" -> RssSourceController.getSource(parameters)
                        "/getRssSources" -> RssSourceController.sources
                        "/getReplaceRules" -> ReplaceRuleController.allRules
                        "/getHttpTTSList" -> TtsController.getHttpTTSList()
                        else -> null
                    }
                }

                else -> Unit
            }

            if (returnData == null) {
                if (uri == "/reader" || uri == "/reader/" || uri == "/reader/index.html") {
                    uri = "/index.html"
                } else if (uri.endsWith("/")) {
                    uri += "index.html"
                }
                return assetsWeb.getResponse(uri)
            }

            val response = when (val data = returnData.data) {
                is WebAudioData -> {
                    newFixedLengthResponse(
                        Response.Status.OK,
                        data.contentType,
                        ByteArrayInputStream(data.bytes),
                        data.bytes.size.toLong()
                    ).apply {
                        addHeader("Cache-Control", "no-store")
                    }
                }

                is WebImageData -> {
                    newFixedLengthResponse(
                        Response.Status.OK,
                        data.contentType,
                        ByteArrayInputStream(data.bytes),
                        data.bytes.size.toLong()
                    ).apply {
                        addHeader("Cache-Control", "public, max-age=3600")
                    }
                }

                is Bitmap -> {
                    val isCover = uri == "/cover"
                    val format = if (isCover) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
                    val quality = if (isCover) 82 else 100
                    val mime = if (isCover) "image/jpeg" else "image/png"
                    val byteArray = ByteArrayOutputStream().use { outputStream ->
                        data.compress(format, quality, outputStream)
                        outputStream.toByteArray()
                    }
                    newFixedLengthResponse(
                        Response.Status.OK,
                        mime,
                        ByteArrayInputStream(byteArray),
                        byteArray.size.toLong()
                    ).apply {
                        addHeader("Cache-Control", "public, max-age=3600")
                    }
                }

                else -> {
                    if (data is List<*> && data.size > 3000) {
                        val pipe = Pipe(16 * 1024)
                        Coroutine.async {
                            pipe.sink.buffer().outputStream().bufferedWriter(Charsets.UTF_8).use {
                                GSON.toJson(returnData, it)
                            }
                        }
                        newChunkedResponse(
                            Response.Status.OK,
                            "application/json; charset=utf-8",
                            pipe.source.buffer().inputStream()
                        )
                    } else {
                        newFixedLengthResponse(
                            Response.Status.OK,
                            "application/json; charset=utf-8",
                            GSON.toJson(returnData)
                        )
                    }
                }
            }
            response.addHeader("Access-Control-Allow-Methods", "GET, POST")
            if (originAllowed && origin != null) {
                response.addHeader("Access-Control-Allow-Origin", origin)
                response.addHeader("Vary", "Origin")
            }
            LogUtils.d(TAG) {
                "${session.method.name} - $uri - ${session.queryParameterString} - End($startAt)"
            }
            return response
        } catch (e: Exception) {
            if (isAgent) {
                LogUtils.d(TAG) { "Agent API ${session.method}: ${e.javaClass.simpleName}" }
                return jsonErrorResponse(Response.Status.INTERNAL_ERROR, "Agent API 请求失败", true)
            }
            LogUtils.d(TAG) {
                "${session.method.name} - $uri - ${session.queryParameterString} - Error End($startAt)\n$e\n${e.stackTraceStr}"
            }
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            return jsonErrorResponse(Response.Status.INTERNAL_ERROR, msg, closeConnection = true)
        }

    }

    private fun agentResponse(
        session: IHTTPSession,
        files: Map<String, String>,
        origin: String?
    ): Response {
        val (status, result) = checkNotNull(
            AgentRouter.handle(session.method, session.uri, session, files["postData"], files)
        )
        return newFixedLengthResponse(
            status, "application/json; charset=utf-8", GSON.toJson(result)
        ).apply {
            addHeader("Cache-Control", "no-store")
            if (origin != null) {
                addHeader("Access-Control-Allow-Origin", origin)
                addHeader("Vary", "Origin")
            }
        }
    }

    private fun jsonErrorResponse(
        status: Response.IStatus,
        msg: String,
        closeConnection: Boolean = false
    ): Response {
        return newFixedLengthResponse(
            status,
            "application/json; charset=utf-8",
            GSON.toJson(ReturnData().setErrorMsg(msg))
        ).apply {
            if (closeConnection) {
                closeConnection(true)
            }
        }
    }

    companion object {
        private const val TAG = "HttpServer"
        private const val MAX_JSON_BODY_BYTES = 20L * 1024 * 1024
        private const val MAX_UPLOAD_BODY_BYTES = 250L * 1024 * 1024

        fun isAllowedOrigin(origin: String?, host: String?): Boolean {
            if (origin.isNullOrBlank()) return false
            val originUri = runCatching { URI(origin.trim()) }.getOrNull() ?: return false
            val scheme = originUri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return false
            if (originUri.userInfo != null) return false
            val originHost = originUri.host?.lowercase()?.trim('[', ']')
                ?.takeIf { it.isNotEmpty() } ?: return false
            if (originHost == "localhost" || originHost == "127.0.0.1" || originHost == "::1") {
                return true
            }
            val requestHost = host?.trim()?.takeIf { it.isNotEmpty() }?.let { rawHost ->
                runCatching { URI("http://$rawHost").host?.lowercase()?.trim('[', ']') }.getOrNull()
            } ?: return false
            return originHost == requestHost
        }
    }

}
