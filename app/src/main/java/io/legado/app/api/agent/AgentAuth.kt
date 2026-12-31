package io.legado.app.api.agent

import fi.iki.elonen.NanoHTTPD.Response.Status
import io.legado.app.help.config.AppConfig
import java.security.MessageDigest
import java.security.SecureRandom

object AgentAuth {
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
    private val random = SecureRandom()

    sealed interface AuthResult {
        object Allowed : AuthResult
        data class Denied(val httpStatus: Status, val message: String) : AuthResult
    }

    fun generateToken(): String = buildString(24) {
        repeat(24) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    fun isLoopbackIp(ip: String?): Boolean = when (ip?.trim()?.lowercase()) {
        "127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1" -> true
        else -> false
    }

    fun extractToken(headers: Map<String, String>): String? {
        fun header(name: String) = headers.entries.firstOrNull {
            it.key.equals(name, ignoreCase = true)
        }?.value?.trim()
        val authorization = header("Authorization")
        return if (authorization?.startsWith("Bearer ", ignoreCase = true) == true) {
            authorization.substringAfter(' ').trim()
        } else {
            header("X-ReadR-Token")
        }
    }

    fun verifyToken(expected: String, provided: String?): Boolean =
        expected.isNotBlank() && !provided.isNullOrBlank() &&
            MessageDigest.isEqual(expected.toByteArray(), provided.toByteArray())

    fun authorize(
        remoteIp: String?,
        headers: Map<String, String>,
        enabled: Boolean = AppConfig.agentApiEnable,
        loopbackOnly: Boolean = AppConfig.agentLoopbackOnly,
        expectedToken: String = AppConfig.agentApiToken
    ): AuthResult = when {
        !enabled -> AuthResult.Denied(Status.FORBIDDEN, "Agent API 未启用")
        loopbackOnly && !isLoopbackIp(remoteIp) ->
            AuthResult.Denied(Status.FORBIDDEN, "仅允许本机访问")
        !verifyToken(expectedToken, extractToken(headers)) ->
            AuthResult.Denied(Status.UNAUTHORIZED, "缺少或无效的 Agent API Token")
        else -> AuthResult.Allowed
    }

    fun maskSecret(value: String?): String? = when {
        value.isNullOrEmpty() -> value
        value.length <= 8 -> "****"
        else -> value.take(4) + "****" + value.takeLast(2)
    }

    // Cookie headers may contain several semicolon-separated credentials.
    private val cookieHeader = Regex("""(?i)(\bcookie[ \t]*:[ \t]*+)(?!["'])[^\r\n]+""")
    private val querySecret = Regex(
        """(?i)([?&](?:key|apikey|api_key|token|access_token|secret|password)=)[^&\s"']+"""
    )
    private val secret = Regex(
        """(?i)((?<![a-z0-9_-])[a-z0-9_-]*(?:password|passwd|secret|token|api[_-]?key|""" +
            """subscription[_-]?key|authorization|cookie|session[_-]?id|x-auth[a-z0-9_-]*)["']?[ \t]*[:=][ \t]*)""" +
            """("(?:[^"\\]++|\\.)*+"|'(?:[^'\\]++|\\.)*+'|(?:basic[ \t]+|bearer[ \t]+)?[^\s&;,"'{}<>\]]+)"""
    )
    private val bearer = Regex("""(?i)(\bbearer[ \t]+)[a-z0-9._~+/-]+=*""")

    fun redactSecrets(text: String, vararg credentials: String): String {
        val configuredEmotionKey = runCatching { AppConfig.ttsEmotionLlmApiKey }.getOrDefault("")
        val knownRedacted = (credentials.asSequence() + sequenceOf(configuredEmotionKey)).fold(text) { current, value ->
            if (value.isBlank()) current else current.replace(value, "****")
        }
        val sanitized = querySecret.replace(cookieHeader.replace(knownRedacted, "$1****"), "$1****")
        val masked = secret.replace(sanitized) { match ->
            val quote = match.groupValues[2].first().takeIf { it == '"' || it == '\'' }
                ?: '"'.takeIf { '"' in match.groupValues[1] }
            match.groupValues[1] + if (quote == null) "****" else "$quote****$quote"
        }
        return bearer.replace(masked, "$1****")
    }
}
