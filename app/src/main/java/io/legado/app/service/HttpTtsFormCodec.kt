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

    enum class AuthMode { NONE, BEARER, API_KEY, XI_API_KEY }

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
                      "text": {{JSON.stringify(speakText)}},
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
                      "text": {{JSON.stringify(speakText)}},
                      "voice_id": "eve",
                      "language": "auto"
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
                      "input": {{JSON.stringify(speakText)}},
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
                      "model": "mimo-v2.5-tts",
                      "messages": [
                        {
                          "role": "assistant",
                          "content": {{JSON.stringify(speakText)}}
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
            label = "ElevenLabs v4 Turbo",
            defaultName = "ElevenLabs v4 Turbo",
            state = TtsFormState(
                endpoint = "https://api.elevenlabs.io/v1/text-to-speech/YOUR_VOICE_ID",
                method = HttpMethod.POST,
                body = """
                    {"text": {{JSON.stringify(speakText)}}, "model_id": "eleven_v4_turbo", "voice_settings": {"stability": 0.3, "similarity_boost": 0.8}}
                """.trimIndent(),
                authMode = AuthMode.XI_API_KEY,
                apiKey = "",
                contentType = "audio/mpeg"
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
            val shielded = shieldUnquotedPlaceholders(optText)
            val parsedOpt = runCatching { JsonParser.parseString(shielded.text) }.getOrNull()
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
                body = unshieldPlaceholders(formatBodyElement(bodyElem), shielded.tokens)
            }
            val extraOpts = JsonObject()
            for ((k, v) in optObj.entrySet()) {
                if (!k.equals("method", ignoreCase = true) && !k.equals("body", ignoreCase = true)) {
                    extraOpts.add(k, v)
                }
            }
            if (extraOpts.size() > 0) {
                extraOptionsJson = unshieldPlaceholders(prettyGson.toJson(extraOpts), shielded.tokens)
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
            val shieldedHeader = shieldUnquotedPlaceholders(rawHeader)
            val parsedHeader = runCatching { JsonParser.parseString(shieldedHeader.text) }.getOrNull()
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
                val isShieldedExpr = shieldedHeader.tokens.containsKey(strVal)
                when {
                    !isShieldedExpr &&
                        k.equals("Authorization", ignoreCase = true) &&
                        strVal.startsWith("Bearer ", ignoreCase = true) &&
                        authMode == AuthMode.NONE -> {
                        authMode = AuthMode.BEARER
                        apiKey = strVal.substring(7).trim()
                    }

                    !isShieldedExpr &&
                        k.equals("xi-api-key", ignoreCase = true) &&
                        authMode == AuthMode.NONE -> {
                        authMode = AuthMode.XI_API_KEY
                        apiKey = strVal.trim()
                    }

                    !isShieldedExpr &&
                        k.equals("api-key", ignoreCase = true) &&
                        authMode == AuthMode.NONE -> {
                        authMode = AuthMode.API_KEY
                        apiKey = strVal.trim()
                    }

                    !isShieldedExpr &&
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
                extraHeadersJson = unshieldPlaceholders(prettyGson.toJson(remaining), shieldedHeader.tokens)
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

        val allTokens = linkedMapOf<String, String>()
        val optObj = JsonObject()
        if (extraOptTrim.isNotEmpty()) {
            val shieldedOpt = shieldUnquotedPlaceholders(extraOptTrim, startIndex = allTokens.size)
            allTokens.putAll(shieldedOpt.tokens)
            val parsed = runCatching { JsonParser.parseString(shieldedOpt.text) }.getOrNull()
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
                val shieldedBody = shieldUnquotedPlaceholders(bodyTrim, startIndex = allTokens.size)
                val parsedBody = runCatching { JsonParser.parseString(shieldedBody.text) }.getOrNull()
                if (parsedBody != null && (parsedBody.isJsonObject || parsedBody.isJsonArray)) {
                    allTokens.putAll(shieldedBody.tokens)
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
            if (ep.isEmpty()) "" else "$ep,${unshieldPlaceholders(compactGson.toJson(ordered), allTokens)}"
        }

        val hdrObj = JsonObject()
        val hdrTokens = linkedMapOf<String, String>()
        val extraHdrTrim = state.extraHeadersJson.trim()
        if (extraHdrTrim.isNotEmpty()) {
            val shieldedHdr = shieldUnquotedPlaceholders(extraHdrTrim)
            val parsed = runCatching { JsonParser.parseString(shieldedHdr.text) }.getOrNull()
            if (parsed != null && parsed.isJsonObject) {
                hdrTokens.putAll(shieldedHdr.tokens)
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

                AuthMode.XI_API_KEY -> {
                    removeKeyIgnoreCase(hdrObj, "xi-api-key")
                    hdrObj.addProperty("xi-api-key", cleanKey)
                }

                AuthMode.NONE -> Unit
            }
        }
        if (state.method == HttpMethod.POST && isLikelyJson(bodyTrim) && !hasKeyIgnoreCase(hdrObj, "Content-Type")) {
            hdrObj.addProperty("Content-Type", "application/json")
        }

        val compiledHeader = if (hdrObj.size() == 0) {
            null
        } else {
            unshieldPlaceholders(compactGson.toJson(hdrObj), hdrTokens)
        }
        return compiledUrl to compiledHeader
    }

    fun formatJsonPretty(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val shielded = shieldUnquotedPlaceholders(trimmed)
        val parsed = runCatching { JsonParser.parseString(shielded.text) }.getOrNull()
        return if (parsed != null && (parsed.isJsonObject || parsed.isJsonArray)) {
            unshieldPlaceholders(prettyGson.toJson(parsed), shielded.tokens)
        } else {
            raw
        }
    }

    /**
     * Validates that a non-blank string is a valid JSON object (allowing `{{...}}` placeholders).
     * Returns null when blank or valid, otherwise returns an actionable error message.
     */
    fun validateJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val shielded = shieldUnquotedPlaceholders(trimmed)
        val parsed = runCatching { JsonParser.parseString(shielded.text) }.getOrElse { e ->
            return "JSON 格式错误：${e.localizedMessage ?: "语法无效"}"
        }
        if (!parsed.isJsonObject) {
            return "必须是 JSON 对象（以 { 开头、} 结尾）"
        }
        return null
    }

    private data class ShieldedJson(
        val text: String,
        val tokens: Map<String, String>
    )

    /**
     * Temporarily replaces unquoted `{{...}}` template expressions (such as
     * `"text": {{JSON.stringify(speakText)}}`) outside JSON string literals with valid JSON string
     * sentinels so Gson can parse and pretty-print them without loss.
     */
    private fun shieldUnquotedPlaceholders(input: String, startIndex: Int = 0): ShieldedJson {
        val sb = StringBuilder(input.length + 32)
        val tokens = linkedMapOf<String, String>()
        var idx = startIndex
        var inString = false
        var escaped = false
        var i = 0
        val n = input.length
        while (i < n) {
            val ch = input[i]
            if (inString) {
                sb.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (ch == '"') {
                inString = true
                sb.append(ch)
                i++
                continue
            }
            if (ch == '{' && i + 1 < n && input[i + 1] == '{') {
                val end = findPlaceholderEnd(input, i + 2)
                if (end != -1) {
                    val expr = input.substring(i, end + 2)
                    val key = "__READR_EXPR_${idx++}__"
                    tokens[key] = expr
                    sb.append('"').append(key).append('"')
                    i = end + 2
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        return ShieldedJson(sb.toString(), tokens)
    }

    /**
     * Finds the index of the closing `}}` matching an opening `{{` whose body starts at [startIndex],
     * tracking nested `{`/`}` brace depth while ignoring quoted string literals.
     */
    private fun findPlaceholderEnd(input: String, startIndex: Int): Int {
        var j = startIndex
        val n = input.length
        var braceDepth = 0
        var quoteChar = '\u0000'
        var escaped = false
        while (j < n) {
            val c = input[j]
            if (quoteChar != '\u0000') {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quoteChar) {
                    quoteChar = '\u0000'
                }
                j++
                continue
            }
            if (c == '"' || c == '\'' || c == '`') {
                quoteChar = c
                j++
                continue
            }
            if (c == '{') {
                braceDepth++
                j++
                continue
            }
            if (c == '}') {
                if (braceDepth == 0 && j + 1 < n && input[j + 1] == '}') {
                    return j
                }
                if (braceDepth > 0) {
                    braceDepth--
                }
                j++
                continue
            }
            j++
        }
        return -1
    }

    private fun unshieldPlaceholders(json: String, tokens: Map<String, String>): String {
        if (tokens.isEmpty()) return json
        var result = json
        for ((key, expr) in tokens) {
            result = result.replace("\"$key\"", expr)
        }
        return result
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
