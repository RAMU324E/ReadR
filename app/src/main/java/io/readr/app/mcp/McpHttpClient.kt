package io.readr.app.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.readr.app.agent.AgentTool
import io.readr.app.llm.awaitBody
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit

class McpToolAdapter(
    serverName: String,
    tool: JsonObject,
    private val client: McpHttpClient
) : AgentTool {
    internal val remoteName = tool["name"].asString
    override val name = "mcp_${serverName}_$remoteName".let { raw ->
        val safe = raw.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        if (safe.length <= 64) safe else safe.take(55) + "_" + raw.hashCode().toUInt().toString(16).padStart(8, '0')
    }
    override val description = tool["description"]?.asString.orEmpty()
    override val parametersSchema: JsonObject = (tool.getAsJsonObject("inputSchema")?.deepCopy() ?: JsonObject()).apply {
        remove("\$schema")
    }

    override suspend fun execute(args: JsonObject): String {
        val result = client.callTool(remoteName, args)
        val contentText = result.getAsJsonArray("content")
            ?.mapNotNull { entry ->
                entry.takeIf { it.isJsonObject }?.asJsonObject?.get("text")
                    ?.takeIf { it.isJsonPrimitive }?.asString
            }
            ?.joinToString("\n")
            ?.takeIf { it.isNotBlank() }
        val structured = result["structuredContent"]?.takeUnless { it.isJsonNull }?.toString()
        val body = when {
            contentText != null && structured != null -> "$contentText\n$structured"
            contentText != null -> contentText
            structured != null -> structured
            else -> result.toString()
        }
        val text = if (result["isError"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true) {
            "MCP tool error: $body"
        } else body
        return if (text.length <= 12_000) text else text.take(12_000)
    }
}

/** Keep open while using the returned tools; classic SSE delivers replies on one GET stream. */
class McpHttpClient(
    private val server: McpServerConfig,
    http: OkHttpClient = defaultHttp,
    private val timeoutMs: Long = 120_000L
) : Closeable {
    private val http: OkHttpClient = if (timeoutMs != 120_000L) {
        http.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
    } else {
        http
    }
    private val base = server.url.toHttpUrl()
    private var postUrl = base
    private var sessionId: String? = null
    private var protocol: String? = null
    private var nextId = 0
    private val lock = Mutex()
    private var stream: Call? = null
    private val events = Channel<Pair<String, String>>(Channel.BUFFERED)

    suspend fun listTools(): List<McpToolAdapter> {
        if (!server.enabled) return emptyList()
        val tools = mutableListOf<McpToolAdapter>()
        val params = JsonObject()
        do {
            val page = request("tools/list", params)
            for (entry in page.getAsJsonArray("tools")) {
                val tool = entry.asJsonObject
                if (server.enabledTools.isEmpty() || tool["name"].asString in server.enabledTools) {
                    tools += McpToolAdapter(server.name, tool, this)
                }
            }
            val cursor = page["nextCursor"]?.asString
            if (cursor != null) params.addProperty("cursor", cursor)
        } while (!cursor.isNullOrEmpty())
        return tools
    }

    internal suspend fun callTool(name: String, args: JsonObject) = request("tools/call", JsonObject().apply {
        addProperty("name", name)
        add("arguments", args)
    })

    // Serialize requests so the classic stream has exactly one waiting consumer.
    private suspend fun request(method: String, params: JsonObject): JsonObject = lock.withLock {
        if (protocol == null) {
            val init = rpc("initialize", JsonObject().apply {
                addProperty("protocolVersion", "2025-03-26")
                add("capabilities", JsonObject())
                add("clientInfo", JsonObject().apply {
                    addProperty("name", "ReadR")
                    addProperty("version", "1")
                })
            })
            protocol = init["protocolVersion"].asString
            post(JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                addProperty("method", "notifications/initialized")
            })
        }
        rpc(method, params)
    }

    private suspend fun rpc(method: String, params: JsonObject): JsonObject {
        val id = ++nextId
        val body = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", method)
            add("params", params)
        }
        var reply = post(body)
        if (reply == null && stream == null) {
            openStream()
            post(body)
        }
        if (reply == null) {
            reply = nextEvent { event, data ->
                if (event == "message") matchingReply(data, id) else null
            }
        }
        reply["error"]?.let { throw IOException("MCP $method: ${it.asJsonObject["message"].asString}") }
        return reply.getAsJsonObject("result") ?: throw IOException("Missing MCP result")
    }

    private fun requestBuilder(url: HttpUrl) = Request.Builder().url(url).apply {
        server.headers.forEach { (key, value) -> header(key, value) }
        sessionId?.let { header("Mcp-Session-Id", it) }
        protocol?.let { header("MCP-Protocol-Version", it) }
    }

    private suspend fun post(body: JsonObject): JsonObject? {
        val request = requestBuilder(postUrl)
            .header("Accept", "application/json, text/event-stream")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(request).awaitBody { response ->
            if (stream == null && body["method"].asString == "initialize" &&
                (response.code == 404 || response.code == 405)
            ) return@awaitBody null
            if (!response.isSuccessful) throw IOException("MCP HTTP ${response.code}")
            response.header("Mcp-Session-Id")?.let { sessionId = it }
            if (stream != null || !body.has("id")) return@awaitBody null
            val id = body["id"].asInt
            val reply = if (response.body.contentType()?.subtype == "event-stream") {
                response.body.source().frames().firstNotNullOfOrNull { (event, data) ->
                    if (event == "message") matchingReply(data, id) else null
                }
            } else {
                matchingReply(response.body.string(), id)
            }
            reply ?: throw IOException("Missing MCP reply for id $id")
        }
    }

    private suspend fun openStream() {
        val request = requestBuilder(base).header("Accept", "text/event-stream").build()
        val call = http.newBuilder().readTimeout(0, TimeUnit.SECONDS).build().newCall(request)
        stream = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                events.close(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) throw IOException("MCP SSE HTTP ${it.code}")
                        for (frame in it.body.source().frames()) {
                            if (events.trySendBlocking(frame).isFailure) break
                        }
                    }
                    events.close(IOException("MCP SSE stream ended"))
                } catch (e: IOException) {
                    events.close(e)
                }
            }
        })
        val path = nextEvent { event, data -> data.takeIf { event == "endpoint" } }
        // Never forward configured credentials to a different origin advertised by SSE.
        postUrl = base.resolve(path)?.takeIf {
            it.scheme == base.scheme && it.host == base.host && it.port == base.port
        } ?: throw IOException("Invalid MCP SSE endpoint")
    }

    private suspend fun <T : Any> nextEvent(match: (String, String) -> T?): T =
        withTimeoutOrNull(timeoutMs) {
            var value: T?
            do {
                val (event, data) = events.receive()
                value = match(event, data)
            } while (value == null)
            value
        } ?: throw IOException("MCP SSE timeout")

    override fun close() {
        stream?.cancel()
        events.cancel()
    }

    companion object {
        private val defaultHttp by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .readTimeout(120, TimeUnit.SECONDS)
                .build()
        }

        private fun matchingReply(data: String, id: Int): JsonObject? {
            val message = JsonParser.parseString(data).asJsonObject
            return message.takeIf { it["id"]?.asString == id.toString() && !it.has("method") }
        }

        private fun BufferedSource.frames() = sequence {
            var event = "message"
            val data = mutableListOf<String>()
            while (true) {
                val line = readUtf8Line()
                when {
                    line.isNullOrEmpty() -> {
                        if (data.any { it.isNotBlank() }) yield(event to data.joinToString("\n"))
                        if (line == null) break
                        event = "message"
                        data.clear()
                    }
                    line.startsWith("event:") -> event = line.substringAfter(':').trim()
                    line.startsWith("data:") -> data += line.substringAfter(':').removePrefix(" ")
                }
            }
        }
    }
}
