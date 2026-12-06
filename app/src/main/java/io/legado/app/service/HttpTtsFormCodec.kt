package io.legado.app.service

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Bidirectional codec between Legado's legacy `url,{"method":"POST","body":...}` + JSON header
 * representation and a clean structured form representation for modern HTTP TTS APIs.
 *
 * Preserves full backward compatibility with all existing HttpTTS configs and falls back to
 * raw mode automatically when JavaScript expressions (`@js:` / `<js>`) are present.
 */
object HttpTtsFormCodec {

    enum class HttpMethod { POST, GET }

    enum class AuthMode { NONE, BEARER, API_KEY }

    data class TtsFormState(
        val endpoint: String = "",
        val method: HttpMethod = HttpMethod.POST,
        val body: String = "",
        val authMode: AuthMode = AuthMode.NONE,
        val apiKey: String = "",
        val contentType: String = "",
        val extraHeadersJson: String = "",
        val extraOptionsJson: String = "",
        val isComplexRaw: Boolean = false
    )

    data class TtsPreset(
        val label: String,
        val defaultName: String,
        val state: TtsFormState
    )

    private val compactGson: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .create()

    private val prettyGson: Gson = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    val presets: List<TtsPreset> = listOf(
        TtsPreset(
            label = "通用 /v1/tts",
            defaultName = "自定义 TTS",
            state = TtsFormState(
                endpoint = "http://127.0.0.1:8000/v1/tts",
                method = HttpMethod.POST,
                body = """
                    {
                      "text": "{{speakText}}",
                      "voice_id": "default",
                      "language": "zh",
                      "response_format": "wav"
                    }
                """.trimIndent(),
                authMode = AuthMode.BEARER,
                apiKey = "",
                contentType = "audio/wav"
            )
        ),
        TtsPreset(
            label = "xAI TTS",
            defaultName = "xAI TTS",
            state = TtsFormState(
                endpoint = "https://api.x.ai/v1/tts",
                method = HttpMethod.POST,
                body = """
                    {
                      "text": "{{speakText}}",
                      "voice_id": "eve",
                      "language": "zh",
                      "output_format": {
                        "codec": "mp3",
                        "sample_rate": 24000,
                        "bit_rate": 128000
                      }
                    }
                """.trimIndent(),
                authMode = AuthMode.BEARER,
                apiKey = "",
                contentType = "audio/mpeg"
            )
        ),
        TtsPreset(
            label = "OpenAI TTS",
            defaultName = "OpenAI TTS",
            state = TtsFormState(
                endpoint = "https://api.openai.com/v1/audio/speech",
                method = HttpMethod.POST,
                body = """
                    {
                      "model": "gpt-4o-mini-tts",
                      "input": "{{speakText}}",
                      "voice": "alloy",
                      "response_format": "mp3"
                    }
                """.trimIndent(),
                authMode = AuthMode.BEARER,
                apiKey = "",
                contentType = "audio/mpeg"
            )
        ),
        TtsPreset(
            label = "MiMo TTS",
            defaultName = "MiMo TTS",
            state = TtsFormState(
                endpoint = "https://api.xiaomimimo.com/v1/chat/completions",
                method = HttpMethod.POST,
                body = """
                    {
                      "model": "mimo-v2-tts",
                      "messages": [
                        {
                          "role": "assistant",
                          "content": "{{speakText}}"
                        }
                      ],
                      "audio": {
                        "format": "wav",
                        "voice": "mimo_default"
                      }
                    }
                """.trimIndent(),
                authMode = AuthMode.BEARER,
                apiKey = "",
                contentType = "audio/wav"
            )
        ),
        TtsPreset(
            label = "GET 简易",
            defaultName = "GET TTS",
            state = TtsFormState(
                endpoint = "https://example.com/tts?text={{java.encodeURI(speakText)}}&speed={{speakSpeed}}",
                method = HttpMethod.GET,
                body = "",
                authMode = AuthMode.NONE,
                apiKey = "",
                contentType = "audio/mpeg"
            )
        )
    )

    fun parse(url: String?, header: String?, contentType: String?): TtsFormState {
        val rawUrl = url?.trim().orEmpty()
        val rawHeader = header?.trim().orEmpty()
        val ct = contentType?.trim().orEmpty()

        if (containsJsScript(rawUrl) || containsJsScript(rawHeader)) {
            return TtsFormState(
                endpoint = rawUrl,
                contentType = ct,
                extraHeadersJson = rawHeader,
                isComplexRaw = true
            )
        }

        // Split endpoint and optional trailing ,{...} JSON options
        var endpoint = rawUrl
        var method = HttpMethod.GET
        var body = ""
        var extraOptionsJson = ""

        val splitIdx = findUrlOptionCommaIndex(rawUrl)
        if (splitIdx >= 0) {
            endpoint = rawUrl.substring(0, splitIdx).trim()
            val optText = rawUrl.substring(splitIdx + 1).trim()
            val parsedOpt = runCatching { JsonParser.parseString(optText) }.getOrNull()
            if (parsedOpt == null || !parsedOpt.isJsonObject) {
                return TtsFormState(
                    endpoint = rawUrl,
                    contentType = ct,
                    extraHeadersJson = rawHeader,
                    isComplexRaw = true
                )
            }
            val optObj = parsedOpt.asJsonObject
            val methodStr = optObj.get("method")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
            val hasBody = optObj.has("body") && !optObj.get("body").isJsonNull
            method = when {
                methodStr.equals("POST", ignoreCase = true) -> HttpMethod.POST
                methodStr.equals("GET", ignoreCase = true) -> HttpMethod.GET
                hasBody -> HttpMethod.POST
                else -> HttpMethod.GET
            }
            if (hasBody) {
                val bodyElem = optObj.get("body")
                body = formatBodyElement(bodyElem)
            }
            val extraOpts = JsonObject()
            for ((k, v) in optObj.entrySet()) {
                if (!k.equals("method", ignoreCase = true) && !k.equals("body", ignoreCase = true)) {
                    extraOpts.add(k, v)
                }
            }
            if (extraOpts.size() > 0) {
                extraOptionsJson = prettyGson.toJson(extraOpts)
            }
        } else if (rawUrl.isEmpty()) {
            // Default new engine to POST for modern TTS APIs
            method = HttpMethod.POST
        }

        // Parse JSON headers -> authMode + apiKey + extraHeaders
        var authMode = AuthMode.NONE
        var apiKey = ""
        var extraHeadersJson = ""
        if (rawHeader.isNotEmpty()) {
            val parsedHeader = runCatching { JsonParser.parseString(rawHeader) }.getOrNull()
            if (parsedHeader == null || !parsedHeader.isJsonObject) {
                return TtsFormState(
                    endpoint = rawUrl,
                    contentType = ct,
                    extraHeadersJson = rawHeader,
                    isComplexRaw = true
                )
            }
            val hdrObj = parsedHeader.asJsonObject
            val remaining = JsonObject()
            for ((k, v) in hdrObj.entrySet()) {
                val strVal = if (v.isJsonPrimitive) v.asString else compactGson.toJson(v)
                when {
                    k.equals("Authorization", ignoreCase = true) &&
                        strVal.startsWith("Bearer ", ignoreCase = true) &&
                        authMode == AuthMode.NONE -> {
                        authMode = AuthMode.BEARER
                        apiKey = strVal.substring(7).trim()
                    }

                    k.equals("api-key", ignoreCase = true) && authMode == AuthMode.NONE -> {
                        authMode = AuthMode.API_KEY
                        apiKey = strVal.trim()
                    }

                    k.equals("Content-Type", ignoreCase = true) &&
                        strVal.equals("application/json", ignoreCase = true) &&
                        method == HttpMethod.POST &&
                        isLikelyJson(body) -> {
                        // Auto-managed for JSON POST requests; omit from extra headers
                    }

                    else -> remaining.add(k, v)
                }
            }
            if (remaining.size() > 0) {
                extraHeadersJson = prettyGson.toJson(remaining)
            }
        }

        return TtsFormState(
            endpoint = endpoint,
            method = method,
            body = body,
            authMode = authMode,
            apiKey = apiKey,
            contentType = ct,
            extraHeadersJson = extraHeadersJson,
            extraOptionsJson = extraOptionsJson,
            isComplexRaw = false
        )
    }

    /**
     * Compiles structured form state back into Legado-compatible `(url, header)` strings.
     */
    fun build(state: TtsFormState): Pair<String, String?> {
        val ep = state.endpoint.trim()
        val bodyTrim = state.body.trim()
        val extraOptTrim = state.extraOptionsJson.trim()

        val optObj = JsonObject()
        if (extraOptTrim.isNotEmpty()) {
            val parsed = runCatching { JsonParser.parseString(extraOptTrim) }.getOrNull()
            if (parsed != null && parsed.isJsonObject) {
                for ((k, v) in parsed.asJsonObject.entrySet()) {
                    optObj.add(k, v)
                }
            }
        }

        val needOptionBlock = state.method == HttpMethod.POST || bodyTrim.isNotEmpty() || optObj.size() > 0
        val compiledUrl = if (!needOptionBlock) {
            ep
        } else {
            val ordered = JsonObject()
            ordered.addProperty("method", state.method.name)
            if (bodyTrim.isNotEmpty()) {
                val parsedBody = runCatching { JsonParser.parseString(bodyTrim) }.getOrNull()
                if (parsedBody != null && (parsedBody.isJsonObject || parsedBody.isJsonArray)) {
                    ordered.add("body", parsedBody)
                } else {
                    ordered.addProperty("body", bodyTrim)
                }
            }
            for ((k, v) in optObj.entrySet()) {
                if (!ordered.has(k)) {
                    ordered.add(k, v)
                }
            }
            if (ep.isEmpty()) "" else "$ep,${compactGson.toJson(ordered)}"
        }

        val hdrObj = JsonObject()
        val extraHdrTrim = state.extraHeadersJson.trim()
        if (extraHdrTrim.isNotEmpty()) {
            val parsed = runCatching { JsonParser.parseString(extraHdrTrim) }.getOrNull()
            if (parsed != null && parsed.isJsonObject) {
                for ((k, v) in parsed.asJsonObject.entrySet()) {
                    hdrObj.add(k, v)
                }
            }
        }
        val cleanKey = state.apiKey.trim()
        if (cleanKey.isNotEmpty()) {
            when (state.authMode) {
                AuthMode.BEARER -> {
                    removeKeyIgnoreCase(hdrObj, "Authorization")
                    hdrObj.addProperty("Authorization", "Bearer $cleanKey")
                }

                AuthMode.API_KEY -> {
                    removeKeyIgnoreCase(hdrObj, "api-key")
                    hdrObj.addProperty("api-key", cleanKey)
                }

                AuthMode.NONE -> Unit
            }
        }
        if (state.method == HttpMethod.POST && isLikelyJson(bodyTrim) && !hasKeyIgnoreCase(hdrObj, "Content-Type")) {
            hdrObj.addProperty("Content-Type", "application/json")
        }

        val compiledHeader = if (hdrObj.size() == 0) null else compactGson.toJson(hdrObj)
        return compiledUrl to compiledHeader
    }

    fun formatJsonPretty(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { JsonParser.parseString(trimmed) }.getOrNull()
        return if (parsed != null && (parsed.isJsonObject || parsed.isJsonArray)) {
            prettyGson.toJson(parsed)
        } else {
            raw
        }
    }

    private fun formatBodyElement(elem: JsonElement): String {
        if (elem.isJsonObject || elem.isJsonArray) {
            return prettyGson.toJson(elem)
        }
        if (elem.isJsonPrimitive && elem.asJsonPrimitive.isString) {
            val s = elem.asString.trim()
            if (isLikelyJson(s)) {
                val inner = runCatching { JsonParser.parseString(s) }.getOrNull()
                if (inner != null && (inner.isJsonObject || inner.isJsonArray)) {
                    return prettyGson.toJson(inner)
                }
            }
            return elem.asString
        }
        return compactGson.toJson(elem)
    }

    private fun findUrlOptionCommaIndex(url: String): Int {
        // Matches AnalyzeUrl's `, { ... }` convention at the end of a URL, ignoring commas inside {{...}}
        var braceDepth = 0
        var i = 0
        while (i < url.length) {
            val ch = url[i]
            if (ch == '{' && i + 1 < url.length && url[i + 1] == '{') {
                braceDepth++
                i += 2
                continue
            }
            if (ch == '}' && i + 1 < url.length && url[i + 1] == '}' && braceDepth > 0) {
                braceDepth--
                i += 2
                continue
            }
            if (ch == ',' && braceDepth == 0) {
                var j = i + 1
                while (j < url.length && url[j].isWhitespace()) j++
                if (j < url.length && url[j] == '{') {
                    return i
                }
            }
            i++
        }
        return -1
    }

    private fun containsJsScript(text: String): Boolean {
        return text.contains("@js:", ignoreCase = true) || text.contains("<js>", ignoreCase = true)
    }

    private fun isLikelyJson(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))
    }

    private fun hasKeyIgnoreCase(obj: JsonObject, key: String): Boolean {
        return obj.keySet().any { it.equals(key, ignoreCase = true) }
    }

    private fun removeKeyIgnoreCase(obj: JsonObject, key: String) {
        val matches = obj.keySet().filter { it.equals(key, ignoreCase = true) }
        matches.forEach { obj.remove(it) }
    }
}
