package io.legado.app.web

import fi.iki.elonen.NanoWSD
import io.legado.app.api.ReturnData
import io.legado.app.service.WebService
import io.legado.app.utils.GSON
import io.legado.app.web.socket.*

class WebSocketServer(port: Int) : NanoWSD(port) {

    override fun serve(session: IHTTPSession): Response {
        val origin = session.headers["origin"]
        val host = session.headers["host"]
        if (!origin.isNullOrBlank() && !HttpServer.isAllowedOrigin(origin, host)) {
            return newFixedLengthResponse(
                Response.Status.FORBIDDEN,
                "application/json; charset=utf-8",
                GSON.toJson(ReturnData().setErrorMsg("跨站请求被拒绝"))
            ).apply {
                closeConnection(true)
            }
        }
        return super.serve(session)
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket? {
        WebService.serve()
        val origin = handshake.headers["origin"]
        val host = handshake.headers["host"]
        if (!origin.isNullOrBlank() && !HttpServer.isAllowedOrigin(origin, host)) {
            throw SecurityException("Cross-origin WebSocket rejected")
        }
        return when (handshake.uri) {
            "/bookSourceDebug" -> {
                BookSourceDebugWebSocket(handshake)
            }
            "/rssSourceDebug" -> {
                RssSourceDebugWebSocket(handshake)
            }
            "/searchBook" -> {
                BookSearchWebSocket(handshake)
            }
            else -> null
        }
    }
}
