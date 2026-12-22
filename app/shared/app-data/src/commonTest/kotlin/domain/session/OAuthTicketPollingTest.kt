package com.wynime.app.domain.session

import com.wynime.app.data.network.WynimeApiException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OAuthTicketPollingTest {
    /** Fake clock advanced only by the fake sleeper. */
    private class FakeTime {
        var now: Long = 0
        val sleeper: suspend (Long) -> Unit = { now += it }
    }

    @Test
    fun pendingThenSuccess() = runTest {
        val time = FakeTime()
        var polls = 0
        val result = OAuthTicketPolling.awaitResult(
            timeoutMillis = 10_000,
            intervalMillis = 2_000,
            nowMillis = { time.now },
            sleeper = time.sleeper,
        ) {
            polls++
            if (polls < 3) null else "ticket"
        }
        assertEquals("ticket", result)
        assertEquals(3, polls)
        assertEquals(4_000, time.now)
    }

    @Test
    fun timeoutWhenNeverReady() = runTest {
        val time = FakeTime()
        val error = assertFailsWith<AccountFlowException> {
            OAuthTicketPolling.awaitResult(
                timeoutMillis = 5_000,
                intervalMillis = 2_000,
                nowMillis = { time.now },
                sleeper = time.sleeper,
            ) { null }
        }
        assertEquals(AccountErrorKind.Timeout, error.error.kind)
    }

    @Test
    fun cancellationStopsPolling() = runTest {
        val time = FakeTime()
        var polls = 0
        val error = assertFailsWith<AccountFlowException> {
            OAuthTicketPolling.awaitResult(
                timeoutMillis = 60_000,
                intervalMillis = 2_000,
                isCancelled = { polls >= 2 },
                nowMillis = { time.now },
                sleeper = time.sleeper,
            ) {
                polls++
                null
            }
        }
        assertEquals(AccountErrorKind.Cancelled, error.error.kind)
        assertEquals(2, polls)
    }

    @Test
    fun wakeupPollsImmediately() = runTest {
        val time = FakeTime()
        var polls = 0
        val result = OAuthTicketPolling.awaitResult(
            timeoutMillis = 60_000,
            intervalMillis = 30_000,
            wakeup = { true },
            nowMillis = { time.now },
            sleeper = time.sleeper,
        ) {
            polls++
            if (polls < 2) null else "ticket"
        }
        assertEquals("ticket", result)
        assertEquals(0, time.now)
    }

    @Test
    fun wakeupDenialEndsFlow() = runTest {
        val time = FakeTime()
        val error = assertFailsWith<AccountFlowException> {
            OAuthTicketPolling.awaitResult(
                timeoutMillis = 60_000,
                intervalMillis = 2_000,
                wakeup = {
                    throw AccountFlowException(AccountErrorKind.Denied, "授權被拒絕")
                },
                nowMillis = { time.now },
                sleeper = time.sleeper,
            ) { null }
        }
        assertEquals(AccountErrorKind.Denied, error.error.kind)
    }

    @Test
    fun transientNetworkFailureIsRetried() = runTest {
        val time = FakeTime()
        var polls = 0
        val result = OAuthTicketPolling.awaitResult(
            timeoutMillis = 60_000,
            intervalMillis = 2_000,
            nowMillis = { time.now },
            sleeper = time.sleeper,
        ) {
            polls++
            if (polls == 1) throw WynimeApiException(502, "upstream_unavailable")
            "ticket"
        }
        assertEquals("ticket", result)
        assertEquals(2, polls)
    }

    @Test
    fun terminalDenialIsNotRetried() = runTest {
        val time = FakeTime()
        var polls = 0
        val error = assertFailsWith<AccountFlowException> {
            OAuthTicketPolling.awaitResult(
                timeoutMillis = 60_000,
                intervalMillis = 2_000,
                nowMillis = { time.now },
                sleeper = time.sleeper,
            ) {
                polls++
                throw WynimeApiException(400, "access_denied")
            }
        }
        assertEquals(AccountErrorKind.Denied, error.error.kind)
        assertEquals(1, polls)
    }

    @Test
    fun persistentNetworkFailureSurfacesAsNetworkError() = runTest {
        val time = FakeTime()
        val error = assertFailsWith<AccountFlowException> {
            OAuthTicketPolling.awaitResult(
                timeoutMillis = 3_000,
                intervalMillis = 2_000,
                nowMillis = { time.now },
                sleeper = time.sleeper,
            ) {
                throw WynimeApiException(502, "upstream_unavailable")
            }
        }
        // The last transient failure is reported instead of a plain timeout.
        assertEquals(AccountErrorKind.Server, error.error.kind)
    }
}
