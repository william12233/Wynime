package com.wynime.app.domain.sourceplugin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import com.wynime.source.plugin.api.SourcePluginException
import com.wynime.source.plugin.api.SourceResultStatus

class SourcePluginDiagnosticsTest {
    @Test
    fun `safe source url removes credentials query and fragment`() {
        val safe = safeSourceUrl("https://user:password@example.com/path?token=private#fragment")

        assertEquals("https://example.com/path", safe)
        assertFalse(safe.contains("password"))
        assertFalse(safe.contains("token"))
    }

    @Test
    fun `failure diagnostics retain only safe request metadata`() {
        val diagnostics = sourceFailureDiagnostics(
            traceId = "trace-1",
            provider = "provider",
            entryPoint = "SEARCH_REQUEST",
            status = SourceResultStatus.HTTP_ERROR,
            url = "https://user:password@example.com/path?token=private",
            statusCode = 503,
            failureReason = "HTTP 503",
        )

        assertEquals("https://example.com/path", diagnostics.url)
        assertEquals("example.com", diagnostics.domain)
        assertEquals(503, diagnostics.statusCode)
        assertEquals(SourceResultStatus.HTTP_ERROR, diagnostics.responseCategory)
        assertEquals(emptyList(), diagnostics.cookieNames)
    }

    @Test
    fun `linkage and plugin boundary cast failures are plugin errors`() {
        val linkage = sourcePluginBoundaryFailure(
            traceId = "trace-linkage",
            provider = "provider",
            entryPoint = "SEARCH_REQUEST",
            fallbackStatus = SourceResultStatus.PARSE_ERROR,
            error = NoSuchMethodError("legacy constructor"),
            url = "https://example.com/search",
            retryable = false,
        )
        val contract = sourcePluginBoundaryFailure(
            traceId = "trace-contract",
            provider = "provider",
            entryPoint = "SEARCH_REQUEST",
            fallbackStatus = SourceResultStatus.PARSE_ERROR,
            error = ClassCastException("plugin contract"),
            url = "https://example.com/search",
            retryable = false,
        )

        assertEquals(SourceResultStatus.PLUGIN_ERROR, linkage.status)
        assertEquals(SourceResultStatus.PLUGIN_ERROR, contract.status)
    }

    @Test
    fun `plugin classified failure keeps its status and retry decision`() {
        val auth = sourcePluginFailureFromException(
            traceId = "trace-auth",
            provider = "provider",
            entryPoint = "PLAY_RESOLVE",
            url = "https://example.com/play?token=private",
            error = SourcePluginException(SourceResultStatus.AUTH_REQUIRED, "login"),
        )
        assertEquals(SourceResultStatus.AUTH_REQUIRED, auth.status)
        assertEquals(SourceResultStatus.AUTH_REQUIRED, auth.diagnostics.responseCategory)
        assertFalse(auth.retryable)
        assertTrue(auth.requiresVerification)
        assertEquals("https://example.com/play", auth.diagnostics.url)

        val serverError = sourcePluginFailureFromException(
            traceId = "trace-503",
            provider = "provider",
            entryPoint = "PLAY_RESOLVE",
            url = null,
            error = SourcePluginException(
                SourceResultStatus.HTTP_ERROR,
                httpStatusCode = 503,
            ),
        )
        assertEquals(SourceResultStatus.HTTP_ERROR, serverError.status)
        assertEquals(503, serverError.diagnostics.statusCode)
        assertTrue(serverError.retryable)
        assertFalse(serverError.requiresVerification)

        val notFound = sourcePluginFailureFromException(
            traceId = "trace-404",
            provider = "provider",
            entryPoint = "PLAY_RESOLVE",
            url = null,
            error = SourcePluginException(
                SourceResultStatus.HTTP_ERROR,
                httpStatusCode = 404,
            ),
        )
        assertFalse(notFound.retryable)
    }

    @Test
    fun `retry decision follows the failure classification`() {
        assertTrue(sourcePluginFailureRetryable(SourceResultStatus.TIMEOUT, null))
        assertTrue(sourcePluginFailureRetryable(SourceResultStatus.NETWORK_ERROR, null))
        assertTrue(sourcePluginFailureRetryable(SourceResultStatus.HTTP_ERROR, 429))
        assertTrue(sourcePluginFailureRetryable(SourceResultStatus.HTTP_ERROR, 500))
        assertFalse(sourcePluginFailureRetryable(SourceResultStatus.HTTP_ERROR, 403))
        assertFalse(sourcePluginFailureRetryable(SourceResultStatus.HTTP_ERROR, null))
        assertFalse(sourcePluginFailureRetryable(SourceResultStatus.BLOCKED_BY_CHALLENGE, null))
        assertFalse(sourcePluginFailureRetryable(SourceResultStatus.EPISODE_NO_MATCH, null))
        assertFalse(sourcePluginFailureRetryable(SourceResultStatus.PARSE_ERROR, null))
    }

    @Test
    fun `success reported as a failure is recorded as a resolve error`() {
        val failure = sourcePluginFailureFromException(
            traceId = "trace-success",
            provider = "provider",
            entryPoint = "PLAY_RESOLVE",
            url = null,
            error = SourcePluginException(SourceResultStatus.SUCCESS),
        )

        assertEquals(SourceResultStatus.RESOLVE_ERROR, failure.status)
        assertEquals(SourceResultStatus.RESOLVE_ERROR, failure.diagnostics.responseCategory)
    }

    @Test
    fun `host failure is visible to plugins as a classified exception`() {
        val failure = SourcePluginFailure(
            status = SourceResultStatus.BLOCKED_BY_CHALLENGE,
            diagnostics = sourceFailureDiagnostics(
                traceId = "trace-host",
                provider = "provider",
                entryPoint = "PLAY_RESOLVE",
                status = SourceResultStatus.BLOCKED_BY_CHALLENGE,
                statusCode = 403,
            ),
            retryable = false,
            requiresVerification = true,
        )

        val asPluginException: SourcePluginException = failure
        assertEquals(SourceResultStatus.BLOCKED_BY_CHALLENGE, asPluginException.status)
        assertEquals(403, asPluginException.httpStatusCode)
    }

    @Test
    fun `cancellation is never converted into source failure`() {
        assertFailsWith<CancellationException> {
            sourcePluginBoundaryFailure(
                traceId = "trace-cancel",
                provider = "provider",
                entryPoint = "SEARCH_REQUEST",
                fallbackStatus = SourceResultStatus.PARSE_ERROR,
                error = CancellationException("cancelled"),
                url = null,
                retryable = false,
            )
        }
    }
}
