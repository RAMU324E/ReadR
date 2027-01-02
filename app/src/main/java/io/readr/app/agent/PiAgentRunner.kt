package io.readr.app.agent

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.readr.app.llm.ChatMessage
import io.readr.app.llm.OpenAiChatClient
import io.readr.app.llm.ResolvedEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class PiAgentRunner(private val client: OpenAiChatClient = OpenAiChatClient()) {
    suspend fun run(
        endpoint: ResolvedEndpoint,
        systemPrompt: String,
        userPrompt: String,
        tools: List<AgentTool>,
        includeNativeWebSearch: Boolean = endpoint.enableNativeWebSearch,
        maxTurns: Int = 10
    ): String {
        val messages = mutableListOf(
            ChatMessage("system", systemPrompt),
            ChatMessage("user", userPrompt)
        )
        val byName = tools.associateBy { it.name }
        require(byName.size == tools.size) { "Duplicate tool names" }
        val definitions = tools.map { it.toOpenAiTool() }
        var turns = 0
        while (true) {
            val wrapUp = turns >= maxTurns
            if (wrapUp) {
                messages += ChatMessage("user", "Give your final answer now using the information already available.")
            }
            turns++
            val result = client.chat(
                endpoint, messages, if (wrapUp) emptyList() else definitions,
                includeNativeWebSearch && !wrapUp
            )
            if (wrapUp || result.toolCalls.isEmpty()) {
                return result.text
            }
            messages += result.assistantMessage
            for (call in result.toolCalls) {
                currentCoroutineContext().ensureActive()
                val output = try {
                    val tool = byName[call.name] ?: error("Unknown tool: ${call.name}")
                    tool.execute(JsonParser.parseString(call.argumentsJson).asJsonObject)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    JsonObject().apply {
                        addProperty("error", e.message ?: e.javaClass.simpleName)
                    }.toString()
                }
                messages += ChatMessage("tool", output, toolCallId = call.id)
            }
        }
    }
}
