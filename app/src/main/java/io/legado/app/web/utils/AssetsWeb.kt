package io.legado.app.web.utils

import android.content.res.AssetManager
import android.text.TextUtils
import fi.iki.elonen.NanoHTTPD
import splitties.init.appCtx
import java.io.IOException

class AssetsWeb(rootPath: String) {
    private val assetManager: AssetManager = appCtx.assets
    private var rootPath = "web"

    init {
        if (!TextUtils.isEmpty(rootPath)) {
            this.rootPath = rootPath.trim('/')
        }
    }

    @Throws(IOException::class)
    fun getResponse(path: String): NanoHTTPD.Response {
        val cleanPath = path.trimStart('/').replace(Regex("/+"), "/")
        if (cleanPath.split("/").any { it == ".." }) {
            return NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.FORBIDDEN,
                "text/plain; charset=utf-8",
                "Forbidden"
            )
        }
        val assetPath = "$rootPath/$cleanPath"
        return try {
            val inputStream = assetManager.open(assetPath)
            NanoHTTPD.newChunkedResponse(
                NanoHTTPD.Response.Status.OK,
                getMimeType(assetPath),
                inputStream
            )
        } catch (_: IOException) {
            NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.NOT_FOUND,
                "text/plain; charset=utf-8",
                "Not Found"
            )
        }
    }

    private fun getMimeType(path: String): String {
        val dot = path.lastIndexOf('.')
        if (dot == -1) return "application/octet-stream"
        val suffix = path.substring(dot).lowercase()
        return when (suffix) {
            ".html", ".htm" -> "text/html; charset=utf-8"
            ".js", ".mjs" -> "text/javascript; charset=utf-8"
            ".css" -> "text/css; charset=utf-8"
            ".json" -> "application/json; charset=utf-8"
            ".svg" -> "image/svg+xml"
            ".ico" -> "image/x-icon"
            ".png" -> "image/png"
            ".jpg", ".jpeg" -> "image/jpeg"
            ".webp" -> "image/webp"
            ".woff" -> "font/woff"
            ".woff2" -> "font/woff2"
            ".ttf" -> "font/ttf"
            else -> "application/octet-stream"
        }
    }
}
