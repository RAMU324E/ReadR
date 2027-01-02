package io.readr.app.agent

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.readr.app.llm.OpenAiChatClient
import io.readr.app.llm.ResolvedEndpoint
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.mcp.McpHttpClient
import io.readr.app.mcp.McpServerConfig
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PiAgentAndMcpTest {
    private val endpoint = ResolvedEndpoint(
        "https://example.org/v1/chat/completions", "", "dspf/deepseek-flash", "low", 0.3, 8192, 120, true
    )
    private val call = """{"id":"abc","type":"function","function":{"name":"lookup","arguments":"{}"}}"""
    private val finalReply = """{"choices":[{"finish_reason":"stop","message":{"content":"<think>private</think> Done"}}],
        "usage":{"prompt_tokens":12,"completion_tokens":3}}"""

    @Test
    fun normalizesChatUrls() {
        val query = "?route=x%2Fy&tag=a+b"
        for (path in listOf("", "/v1/", "/v1/chat/completions///")) {
            assertEquals(endpoint.chatCompletionsUrl + query,
                TranslateLlmConfig.normalizeChatUrl("https://example.org$path$query"))
        }
        assertEquals("https://example.org/custom/chat/completions",
            TranslateLlmConfig.normalizeChatUrl(" https://example.org/custom/chat/completions/ "))
        assertNull(TranslateLlmConfig.normalizeChatUrl("https:///missing-host"))
    }

    @Test
    fun preservesAssistantExtrasAndNativeToolRules() {
        val searches = """[{"type":"deepseek_web_search","signature":"opaque+"},{"type":"deepseek_read_url"}]"""
        for (calls in listOf(call, "[$call]")) {
            val result = OpenAiChatClient.parseResponse(
                """{"choices":[{"finish_reason":"tool_calls","message":{"content":null,
                  "reasoning_content":" reason ","server_tool_calls":$searches,"tool_calls":$calls}}]}"""
            )
            assertEquals("lookup", result.toolCalls.single().name)
            val payload = OpenAiChatClient.buildPayload(endpoint, listOf(result.assistantMessage), emptyList(), true)
            val echoed = payload.getAsJsonArray("messages").single().asJsonObject
            assertEquals(" reason ", echoed["reasoning_content"].asString)
            assertEquals(JsonParser.parseString(searches), echoed["server_tool_calls"])
            assertEquals(JsonParser.parseString(call), echoed.getAsJsonArray("tool_calls").single())
            assertEquals("low", payload["reasoning_effort"].asString)
            assertEquals("enabled", payload.getAsJsonObject("thinking")["type"].asString)
            assertEquals(listOf("deepseek_web_search", "deepseek_read_url"),
                payload.getAsJsonArray("tools").map { it.asJsonObject["type"].asString })
            assertFalse(payload.has("tool_choice"))
            assertFalse(payload.has("response_format"))
        }
        assertEquals("Done", OpenAiChatClient.parseResponse(finalReply).text)
    }

    private val requests = mutableListOf<Request>()

    private fun http(vararg replies: Response.Builder) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        replies[requests.lastIndex].request(request).build()
    }.build()

    private fun response(body: String, code: Int = 200, type: String = "application/json") =
        Response.Builder().protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body(body.toResponseBody(type.toMediaType()))

    private fun Request.json(): JsonObject {
        val buffer = Buffer()
        requireNotNull(body).writeTo(buffer)
        return JsonParser.parseString(buffer.readUtf8()).asJsonObject
    }

    private val lookup = object : AgentTool {
        override val name = "lookup"
        override val description = "Look up a word"
        override val parametersSchema = JsonObject().apply { addProperty("type", "object") }
        override suspend fun execute(args: JsonObject): String =
            args["word"]?.asString ?: error("Missing word")
    }

    @Test
    fun recoversFromToolErrors() = runBlocking {
        val corrected = call.replace("abc", "def").replace("{}", """{\"word\":\"cat\"}""")
        val chat = OpenAiChatClient(http(
            response("""{"choices":[{"message":{"tool_calls":$call}}]}"""),
            response("""{"choices":[{"message":{"tool_calls":[$corrected]}}]}"""),
            response(finalReply)
        ))
        val result = PiAgentRunner(chat).run(endpoint, "system", "user", listOf(lookup))
        assertEquals("Done", result)
        val messages = requests.last().json().getAsJsonArray("messages")
        val error = messages[3].asJsonObject
        assertEquals("abc", error["tool_call_id"].asString)
        assertEquals("Missing word", JsonParser.parseString(error["content"].asString).asJsonObject["error"].asString)
        assertEquals("def", messages[5].asJsonObject["tool_call_id"].asString)
        assertEquals("cat", messages[5].asJsonObject["content"].asString)
    }

    @Test
    fun retriesOnlyUnsupportedOptionsAndWrapsUpWithoutTools() = runBlocking {
        val chat = OpenAiChatClient(http(
            response("Unsupported tool type deepseek_web_search", 400),
            response("""{"choices":[{"message":{"tool_calls":$call}}]}"""),
            response("Unsupported parameter reasoning_effort", 400),
            response(finalReply)
        ))
        val result = PiAgentRunner(chat).run(endpoint.copy(model = "other"), "s", "u", listOf(lookup), maxTurns = 1)
        assertEquals("Done", result)
        assertEquals("function", requests[1].json().getAsJsonArray("tools").single().asJsonObject["type"].asString)
        assertEquals("low", requests[1].json()["reasoning_effort"].asString)
        assertFalse(requests.last().json().has("tools"))
        assertFalse(requests.last().json().has("reasoning_effort"))
        assertEquals("user", requests.last().json().getAsJsonArray("messages").last().asJsonObject["role"].asString)
    }

    private val server = McpServerConfig(
        "1", "My Server", "https://example.org/mcp", mapOf("X-Key" to "test"), enabledTools = setOf("find")
    )
    private val init = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26"}}"""
    private val schema = """{"type":"object","properties":{"word":{"type":"string"}}}"""
    private val listing = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"find","description":"Find",
        "inputSchema":$schema},{"name":"disabled","inputSchema":{}}]}}""".replace("\n", "")

    @Test
    fun mcpSessionSchemaAndStreamedResult() = runBlocking {
        val http = http(
            response(init).header("Mcp-Session-Id", "session"),
            response("", 202),
            response(listing),
            response(
                """
                : keepalive

                data:

                data: {"jsonrpc":"2.0","method":"notifications/progress"}

                event: message
                data: {"jsonrpc":"2.0","id":3,
                data: "result":{"content":[{"type":"text","text":"found"}]}}

                """.trimIndent(), type = "text/event-stream"
            )
        )
        McpHttpClient(server, http).use { client ->
            val tool = client.listTools().single()
            val function = tool.toOpenAiTool().getAsJsonObject("function")
            assertEquals("mcp_My_Server_find", function["name"].asString)
            assertEquals("Find", function["description"].asString)
            assertEquals(JsonParser.parseString(schema), function["parameters"])
            assertTrue(tool.execute(JsonObject().apply { addProperty("word", "cat") }).contains("found"))
        }
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "tools/call"),
            requests.map { it.json()["method"].asString })
        assertFalse(requests[1].json().has("id"))
        assertTrue(requests.drop(1).all { it.header("Mcp-Session-Id") == "session" })
        assertTrue(requests.all { it.header("X-Key") == "test" })
        val params = requests.last().json().getAsJsonObject("params")
        assertEquals("find", params["name"].asString)
        assertEquals("cat", params.getAsJsonObject("arguments")["word"].asString)
    }

    @Test
    fun sanitizesToolNamesButCallsTheOriginalRemoteName() = runBlocking {
        val prefix = "find.by/name:" + "x".repeat(60)
        val remote = prefix + "1"
        val tools = listing.replace("find", remote).replace("disabled", prefix + "2")
        val http = http(response(init), response("", 202), response(tools), response("""{"id":3,"result":{}}"""))
        McpHttpClient(server.copy(enabledTools = emptySet()), http).use { client ->
            val (first, second) = client.listTools()
            assertTrue(first.name.startsWith("mcp_My_Server_find_by_name_"))
            assertTrue(first.name.matches(Regex("[a-zA-Z0-9_-]{64}")))
            assertFalse(first.name == second.name)
            first.execute(JsonObject())
            assertEquals(remote, requests.last().json().getAsJsonObject("params")["name"].asString)
        }
    }

    @Test
    fun fallsBackToClassicSse() = runBlocking {
        val http = http(
            response("", 405),
            response("event: endpoint\ndata: /messages?session=1\n\ndata: $init\n\ndata: $listing\n\n",
                type = "text/event-stream"),
            response("", 202), response("", 202), response("", 202)
        )
        McpHttpClient(server, http).use { client ->
            assertEquals("mcp_My_Server_find", client.listTools().single().name)
        }
        assertEquals("GET", requests[1].method)
        assertTrue(requests.drop(2).all { it.url.toString() == "https://example.org/messages?session=1" })
    }
}
