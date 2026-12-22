package com.wynime.app.domain.sourceplugin

import kotlinx.coroutines.CancellationException
import com.wynime.app.domain.mediasource.web.SolveRequest
import com.wynime.source.plugin.api.SourceDiagnostics
import com.wynime.source.plugin.api.SourcePluginException
import com.wynime.source.plugin.api.SourceResultStatus

/**
 * Host-side classified source failure. It extends the plugin API's
 * [SourcePluginException] so that a plugin which catches
 * [SourcePluginException] around a host HTTP call also sees host-classified
 * failures (auth, challenge, HTTP) and can let them propagate with their
 * classification instead of swallowing them into a fallback.
 */
class SourcePluginFailure(
    status: SourceResultStatus,
    val diagnostics: SourceDiagnostics,
    val retryable: Boolean,
    val requiresVerification: Boolean = false,
    val verificationRequest: SolveRequest? = null,
    cause: Throwable? = null,
) : SourcePluginException(
    status = status,
    message = "Source plugin ${diagnostics.provider} failed with ${status.name} " +
        "at ${diagnostics.entryPoint}",
    cause = cause,
    httpStatusCode = diagnostics.statusCode,
)

class SourcePluginNoMatchException(
    val diagnostics: SourceDiagnostics,
) : Exception(
    "Source plugin ${diagnostics.provider} returned no safe match",
)

internal fun safeSourceUrl(url: String): String {
    val withoutQuery = url.substringBefore('#').substringBefore('?')
    val schemeSeparator = withoutQuery.indexOf("://")
    if (schemeSeparator < 0) return withoutQuery.ifBlank { url }

    val prefix = withoutQuery.substring(0, schemeSeparator + 3)
    val remainder = withoutQuery.substring(schemeSeparator + 3)
    val pathStart = remainder.indexOf('/')
    val authority = if (pathStart < 0) remainder else remainder.substring(0, pathStart)
    val path = if (pathStart < 0) "" else remainder.substring(pathStart)
    return prefix + authority.substringAfterLast('@') + path
}

internal fun sourceDomain(url: String): String? {
    val authority = url.substringAfter("://", "").substringBefore('/')
    return authority.substringAfterLast('@').substringBefore(':').takeIf(String::isNotBlank)
}

internal fun sourceFailureDiagnostics(
    traceId: String,
    provider: String,
    entryPoint: String,
    status: SourceResultStatus,
    url: String? = null,
    statusCode: Int? = null,
    contentType: String? = null,
    redirectCount: Int? = null,
    elapsedMillis: Long? = null,
    refererPresent: Boolean? = null,
    challengeDetected: String? = null,
    failureReason: String? = null,
): SourceDiagnostics = SourceDiagnostics(
    traceId = traceId,
    provider = provider,
    entryPoint = entryPoint,
    url = url?.let(::safeSourceUrl),
    domain = url?.let(::sourceDomain),
    statusCode = statusCode,
    contentType = contentType,
    redirectCount = redirectCount,
    elapsedMillis = elapsedMillis,
    responseCategory = status,
    userAgentProfile = "BROWSER",
    refererPresent = refererPresent,
    challengeDetected = challengeDetected,
    failureReason = failureReason,
)

/**
 * Whether blindly retrying the same resolve can plausibly succeed, by
 * failure classification. Timeouts, network failures and retryable HTTP
 * statuses (408/425/429/5xx, mirroring the host HTTP client) are transient;
 * auth, challenge, no-match and parse failures need something else to change
 * first. A resolve failure without a narrower classification keeps the
 * historical retryable behaviour. An HTTP error without a status code is
 * not retried blindly, since it may be a permanent 4xx.
 */
internal fun sourcePluginFailureRetryable(
    status: SourceResultStatus,
    httpStatusCode: Int?,
): Boolean = when (status) {
    SourceResultStatus.TIMEOUT,
    SourceResultStatus.NETWORK_ERROR,
    SourceResultStatus.RESOLVE_ERROR,
    -> true
    SourceResultStatus.HTTP_ERROR ->
        httpStatusCode == 408 || httpStatusCode == 425 || httpStatusCode == 429 ||
            (httpStatusCode != null && httpStatusCode >= 500)
    SourceResultStatus.SUCCESS,
    SourceResultStatus.SUBJECT_NO_MATCH,
    SourceResultStatus.EPISODE_NO_MATCH,
    SourceResultStatus.BLOCKED_BY_CHALLENGE,
    SourceResultStatus.AUTH_REQUIRED,
    SourceResultStatus.PARSE_ERROR,
    SourceResultStatus.MEDIA_UNREACHABLE,
    SourceResultStatus.PLAYBACK_ERROR,
    SourceResultStatus.PLUGIN_ERROR,
    -> false
}

/**
 * Converts a plugin-thrown [SourcePluginException] into the host failure
 * type, preserving the plugin's classification. A plugin that reports
 * [SourceResultStatus.SUCCESS] as a failure is misreporting; it is recorded
 * as a resolve error rather than a successful failure.
 */
internal fun sourcePluginFailureFromException(
    traceId: String,
    provider: String,
    entryPoint: String,
    url: String?,
    error: SourcePluginException,
): SourcePluginFailure {
    val status = if (error.status == SourceResultStatus.SUCCESS) {
        SourceResultStatus.RESOLVE_ERROR
    } else {
        error.status
    }
    return SourcePluginFailure(
        status = status,
        diagnostics = sourceFailureDiagnostics(
            traceId = traceId,
            provider = provider,
            entryPoint = entryPoint,
            status = status,
            url = url,
            statusCode = error.httpStatusCode,
            failureReason = error::class.simpleName,
        ),
        retryable = sourcePluginFailureRetryable(status, error.httpStatusCode),
        requiresVerification = status == SourceResultStatus.AUTH_REQUIRED ||
            status == SourceResultStatus.BLOCKED_BY_CHALLENGE,
        cause = error,
    )
}

internal fun sourcePluginBoundaryFailure(
    traceId: String,
    provider: String,
    entryPoint: String,
    fallbackStatus: SourceResultStatus,
    error: Throwable,
    url: String? = null,
    retryable: Boolean,
): SourcePluginFailure {
    if (error is CancellationException) throw error
    if (error is Error && error !is LinkageError) throw error
    // A plugin-classified failure keeps its classification at every host
    // boundary, not only in the media resolver. Host failures already carry
    // their own diagnostics and retry decision, so they keep the caller's.
    val pluginStatus = (error as? SourcePluginException)
        ?.takeIf { error !is SourcePluginFailure }
        ?.status
        ?.takeIf { it != SourceResultStatus.SUCCESS }
    val status = when {
        error is LinkageError || error is ClassCastException ->
            SourceResultStatus.PLUGIN_ERROR
        pluginStatus != null -> pluginStatus
        else -> fallbackStatus
    }
    return SourcePluginFailure(
        status = status,
        diagnostics = sourceFailureDiagnostics(
            traceId = traceId,
            provider = provider,
            entryPoint = entryPoint,
            status = status,
            url = url,
            statusCode = (error as? SourcePluginException)?.httpStatusCode,
            failureReason = error::class.simpleName,
        ),
        retryable = if (pluginStatus != null && status == pluginStatus) {
            sourcePluginFailureRetryable(
                status,
                (error as SourcePluginException).httpStatusCode,
            )
        } else {
            retryable && status != SourceResultStatus.PLUGIN_ERROR
        },
        requiresVerification = status == SourceResultStatus.AUTH_REQUIRED ||
            status == SourceResultStatus.BLOCKED_BY_CHALLENGE,
        cause = error,
    )
}
