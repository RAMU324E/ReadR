package io.readr.app.translate.engine

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.readr.app.agent.AgentTool
import io.readr.app.mcp.McpHttpClient
import io.readr.app.mcp.McpServerConfig
import io.readr.app.translate.model.GlossaryEntry

internal val json = Gson()

internal fun tool(
    name: String, description: String, properties: String = "", vararg required: String,
    handler: suspend (JsonObject) -> Any,
) = object : AgentTool {
    override val name = name
    override val description = description
    override val parametersSchema = JsonParser.parseString(
        """{"type":"object","properties":{$properties},"required":${json.toJson(required)}}"""
    ).asJsonObject

    override suspend fun execute(args: JsonObject): String = json.toJson(handler(args))
}

internal const val TERMS = """{"type":"array","items":{"type":"object","required":["src","dst"],
    "properties":{"src":{"type":"string"},"dst":{"type":"string"},"type":{"type":"string"},
    "note":{"type":"string"},"aliases":{"type":"array","items":{"type":"string"}}}}}"""

internal fun JsonObject.str(key: String): String =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()

internal fun JsonArray.entries(preserveLocked: Boolean = false) = map {
    val term = it.asJsonObject
    GlossaryEntry(
        src = term["src"].asString.trim(), dst = term["dst"].asString.trim(),
        type = term.str("type").ifEmpty { "person" }, note = term.str("note"),
        locked = preserveLocked && term["locked"]?.asBoolean == true,
        aliases = term.getAsJsonArray("aliases")?.map { alias -> alias.asString }.orEmpty()
    )
}

internal suspend fun withMcpTools(block: suspend (List<AgentTool>) -> Unit) {
    val clients = McpServerConfig.load().filter { it.enabled }.map { McpHttpClient(it) }
    try {
        block(clients.flatMap { it.listTools() })
    } finally {
        clients.forEach { it.close() }
    }
}
