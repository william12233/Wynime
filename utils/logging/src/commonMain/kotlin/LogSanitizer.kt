package com.wynime.utils.logging

/**
 * Masks secrets in a log message before it reaches any log sink: URL query
 * strings, Authorization/Cookie header values, bearer tokens, and
 * token-like `key=value` pairs. Applied by the [Logger] extension functions
 * in this module and by the platform log backends (logback on Android,
 * log4j2 on desktop), which also cover third-party loggers and throwable
 * text. Masking is idempotent.
 */
fun sanitizeLogMessage(message: String?): String {
    if (message.isNullOrEmpty()) return message.orEmpty()
    var result = message
    result = AUTHORIZATION_HEADER.replace(result) { "${it.groupValues[1]}${it.groupValues[2]}***" }
    result = BEARER_TOKEN.replace(result, "Bearer ***")
    result = TOKEN_VALUE.replace(result) { "${it.groupValues[1]}${it.groupValues[2]}***" }
    result = URL_QUERY.replace(result) { "${it.groupValues[1]}?***" }
    return result
}

private val AUTHORIZATION_HEADER = Regex(
    """(?i)\b(authorization|proxy-authorization|cookie|set-cookie)(\s*[:=]\s*)[^\r\n]+""",
)

private val BEARER_TOKEN = Regex(
    """(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+""",
)

private val TOKEN_VALUE = Regex(
    """(?i)\b(access_token|refresh_token|id_token|session_token|token|ticket|password|passwd|secret|api[_-]?key|client_secret)("?\s*[:=]\s*"?)[^\s&,;"'}]+""",
)

private val URL_QUERY = Regex(
    """(?i)\b([a-z][a-z0-9+.-]*://[^\s?#"'<>]+)\?[^\s"'<>]*""",
)
