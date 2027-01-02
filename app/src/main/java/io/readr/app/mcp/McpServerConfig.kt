package io.readr.app.mcp

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import io.readr.app.llm.defaultSharedPreferences
import splitties.init.appCtx

data class McpServerConfig(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("url") val url: String,
    @SerializedName("headers") val headers: Map<String, String> = emptyMap(),
    @SerializedName("enabled") val enabled: Boolean = true,
    @SerializedName("enabledTools") val enabledTools: Set<String> = emptySet()
) {
    companion object {
        private const val KEY = "readr_translate_mcp_servers"
        private val gson = Gson()

        fun load(): List<McpServerConfig> {
            val json = appCtx.defaultSharedPreferences.getString(KEY, "[]")
            return gson.fromJson(json, Array<McpServerConfig>::class.java).toList()
        }

        fun save(servers: List<McpServerConfig>) {
            appCtx.defaultSharedPreferences.edit().putString(KEY, gson.toJson(servers)).apply()
        }
    }
}
