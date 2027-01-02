package io.readr.app.agent

import com.google.gson.JsonObject

interface AgentTool {
    val name: String
    val description: String
    val parametersSchema: JsonObject

    suspend fun execute(args: JsonObject): String

    fun toOpenAiTool() = JsonObject().apply {
        addProperty("type", "function")
        add("function", JsonObject().apply {
            addProperty("name", name)
            addProperty("description", description)
            add("parameters", parametersSchema)
        })
    }
}
