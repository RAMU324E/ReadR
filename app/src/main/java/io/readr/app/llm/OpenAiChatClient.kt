package io.readr.app.llm

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

data class ToolCall(val id: String, val name: String, val argumentsJson: String)

data class ChatMessage(
    val role: String,
    val content: String? = null,
    val toolCallId: String? = null,
    val toolCalls: List<ToolCall>? = null,
    val rawAssistantExtras: JsonObject? = null
) {
    internal fun toJson() = JsonObject().apply {
        addProperty("role", role)
        addProperty("content", content)
        toolCallId?.let { addProperty("tool_call_id", it) }
        if (!toolCalls.isNullOrEmpty()) {
            add("tool_calls", JsonArray().apply {
                for (call in toolCalls) add(JsonObject().apply {
                    addProperty("id", call.id)
                    addProperty("type", "function")
                    add("function", JsonObject().apply {
                        addProperty("name", call.name)
                        addProperty("arguments", call.argumentsJson)
                    })
                })
            })
        }
        rawAssistantExtras?.entrySet()?.forEach { (key, value) -> add(key, value) }
    }
}

data class ChatResult(
    val assistantMessage: ChatMessage,
    val text: String,
    val toolCalls: List<ToolCall>
)

// Keep cancellation connected while reading the body, including streaming responses.
internal suspend fun <T> Call.awaitBody(read: (Response) -> T): T =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                cont.resumeWith(runCatching { response.use(read) })
            }
        })
    }

class OpenAiChatClient(private val http: OkHttpClient = defaultHttp) {
    suspend fun chat(
        endpoint: ResolvedEndpoint,
        messages: List<ChatMessage>,
        clientTools: List<JsonObject> = emptyList(),
        includeNativeWebSearch: Boolean = endpoint.enableNativeWebSearch
    ): ChatResult {
        val client = http.newBuilder()
            .callTimeout(endpoint.timeoutSec.toLong(), TimeUnit.SECONDS)
            .readTimeout(endpoint.timeoutSec.toLong(), TimeUnit.SECONDS)
            .build()
        var active = endpoint
        var native = includeNativeWebSearch
        var adjusted = false
        var retried = false
        while (true) {
            val payload = buildPayload(active, messages, clientTools, native)
            val request = Request.Builder().url(endpoint.chatCompletionsUrl)
                .apply { if (endpoint.apiKey.isNotBlank()) header("Authorization", "Bearer ${endpoint.apiKey}") }
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val (code, body) = try {
                client.newCall(request).awaitBody { it.code to it.body.string() }
            } catch (e: IOException) {
                if (retried) throw e
                retried = true
                delay(500)
                continue
            }
            if (code in 200..299) return parseResponse(body)
            if (code == 400 && !adjusted) {
                val error = body.lowercase()
                val dropNative = native && ("deepseek_web_search" in error || "deepseek_read_url" in error ||
                    ("tools" in error && !endpoint.model.contains("deepseek", true)))
                val dropEffort = (payload.has("reasoning_effort") || payload.has("thinking")) &&
                    ("reasoning_effort" in error || "reasoning effort" in error || "thinking" in error)
                if (dropNative || dropEffort) {
                    if (dropNative) native = false
                    if (dropEffort) active = active.copy(reasoningEffort = "")
                    adjusted = true
                    continue
                }
            }
            if (retried || code !in listOf(429, 502, 503, 504)) {
                throw IOException("LLM HTTP $code: ${body.take(240)}")
            }
            retried = true
            delay(500)
        }
    }

    companion object {
        private val defaultHttp by lazy { OkHttpClient() }
        private val think = Regex("""<think>[\s\S]*?(?:</think>|$)""", RegexOption.IGNORE_CASE)

        internal fun buildPayload(
            endpoint: ResolvedEndpoint,
            messages: List<ChatMessage>,
            clientTools: List<JsonObject>,
            includeNativeWebSearch: Boolean
        ) = JsonObject().apply {
            addProperty("model", endpoint.model)
            add("messages", JsonArray().apply { messages.forEach { add(it.toJson()) } })
            if (endpoint.maxTokens > 0) addProperty("max_tokens", endpoint.maxTokens)
            endpoint.temperature?.let { addProperty("temperature", it) }
            if (endpoint.reasoningEffort == "none" && endpoint.model.contains("deepseek", true)) {
                add("thinking", JsonObject().apply { addProperty("type", "disabled") })
            } else if (endpoint.reasoningEffort in listOf("low", "medium", "high")) {
                addProperty("reasoning_effort", endpoint.reasoningEffort)
                if (includeNativeWebSearch && endpoint.model.contains("deepseek", true)) {
                    add("thinking", JsonObject().apply { addProperty("type", "enabled") })
                }
            }
            val tools = JsonArray()
            clientTools.forEach { tools.add(it) }
            if (includeNativeWebSearch) {
                tools.add(JsonObject().apply { addProperty("type", "deepseek_web_search") })
                tools.add(JsonObject().apply { addProperty("type", "deepseek_read_url") })
            }
            if (!tools.isEmpty) add("tools", tools)
        }

        internal fun parseResponse(json: String): ChatResult {
            val root = JsonParser.parseString(json).asJsonObject
            val choice = root.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
                ?: throw IOException("Missing LLM choices")
            val message = choice.getAsJsonObject("message") ?: throw IOException("Missing LLM message")
            val rawCalls = message["tool_calls"]
            val calls = when {
                rawCalls == null || rawCalls.isJsonNull -> emptyList()
                rawCalls.isJsonObject -> listOf(rawCalls)
                else -> rawCalls.asJsonArray.toList()
            }.map {
                val call = it.asJsonObject
                val function = call.getAsJsonObject("function")
                ToolCall(call["id"].asString, function["name"].asString, function["arguments"].asString)
            }
            val extras = JsonObject()
            message["reasoning_content"]?.let { extras.add("reasoning_content", it) }
            message["server_tool_calls"]?.let { extras.add("server_tool_calls", it) }
            val content = message["content"]?.takeUnless { it.isJsonNull }?.asString
            val text = if (message["reasoning_content"]?.isJsonPrimitive == true) {
                content.orEmpty()
            } else {
                content.orEmpty().replace(think, "").trim()
            }
            return ChatResult(
                ChatMessage("assistant", content, toolCalls = calls, rawAssistantExtras = extras.takeIf { it.size() > 0 }),
                text, calls
            )
        }
    }
}
