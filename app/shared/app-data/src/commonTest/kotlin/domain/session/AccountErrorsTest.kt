package com.wynime.app.domain.session

import com.wynime.app.data.network.WynimeApiException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AccountErrorsTest {
    @Test
    fun brokerCodesMapToKinds() {
        assertEquals(
            AccountErrorKind.Denied,
            accountErrorForHttp(400, "access_denied").kind,
        )
        assertEquals(
            AccountErrorKind.ServerNotConfigured,
            accountErrorForHttp(503, "google_not_configured").kind,
        )
        assertEquals(
            AccountErrorKind.ServerNotConfigured,
            accountErrorForHttp(503, "oauth_not_configured").kind,
        )
        assertFalse(accountErrorForHttp(503, "google_not_configured").retryable)
        assertEquals(
            AccountErrorKind.Timeout,
            accountErrorForHttp(410, "ticket_expired").kind,
        )
        assertEquals(
            AccountErrorKind.Denied,
            accountErrorForHttp(403, "pkce_verification_failed").kind,
        )
        assertEquals(
            AccountErrorKind.Server,
            accountErrorForHttp(429, "rate_limited").kind,
        )
    }

    @Test
    fun statusesMapWhenCodeIsMissing() {
        assertEquals(AccountErrorKind.Denied, accountErrorForHttp(401, null).kind)
        assertEquals(AccountErrorKind.Timeout, accountErrorForHttp(410, null).kind)
        assertEquals(AccountErrorKind.Server, accountErrorForHttp(502, null).kind)
        assertEquals(AccountErrorKind.Unknown, accountErrorForHttp(null, null).kind)
    }

    @Test
    fun classifyWrapsApiAndFlowExceptions() {
        assertEquals(
            AccountErrorKind.Denied,
            classifyAccountError(WynimeApiException(400, "access_denied")).kind,
        )
        val flow = AccountFlowException(AccountErrorKind.Cancelled, "已取消授權，可重新嘗試。")
        assertEquals(AccountErrorKind.Cancelled, classifyAccountError(flow).kind)
        assertTrue(classifyAccountError(flow).retryable)
    }

    @Test
    fun classifyNetworkAndTimeoutByTypeName() {
        assertEquals(
            AccountErrorKind.Network,
            classifyAccountError(FakeIOException()).kind,
        )
        assertEquals(
            AccountErrorKind.Timeout,
            classifyAccountError(FakeConnectTimeoutException()).kind,
        )
    }

    @Test
    fun illegalStateMessagePassesThrough() {
        val error = classifyAccountError(IllegalStateException("綁定未完成，請重新登入。"))
        assertEquals("綁定未完成，請重新登入。", error.message)
    }

    private class FakeIOException : Exception("offline")
    private class FakeConnectTimeoutException : Exception("timed out")
}
