package com.wynime.app.domain.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Clock

/**
 * Polls the broker for an OAuth ticket result until it is ready.
 *
 * The browser completes authorization on the broker side; the app collects
 * the outcome here, so no callback URL has to travel through the clipboard
 * or a custom scheme. A platform callback (Android App Link) only wakes the
 * loop up early via [wakeup]; the poll result stays authoritative, which
 * also covers callbacks the OS fails to deliver.
 */
object OAuthTicketPolling {
    const val DEFAULT_TIMEOUT_MILLIS: Long = 5 * 60 * 1000L
    const val DEFAULT_INTERVAL_MILLIS: Long = 2_000L
    private const val WAKEUP_SLICE_MILLIS: Long = 250L

    /**
     * @param poll returns the finished value, or null while authorization is
     *   still pending. Terminal failures throw; transient network/server
     *   failures are retried twice within the deadline.
     * @param wakeup checked between polls; returning true polls immediately.
     *   It may throw [AccountFlowException] to end the flow (e.g. the
     *   callback reported a denial).
     * @throws AccountFlowException classified as Cancelled on [isCancelled],
     *   Timeout at the deadline, or the last transient error if polling
     *   never got through.
     */
    suspend fun <T> awaitResult(
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
        isCancelled: () -> Boolean = { false },
        wakeup: suspend () -> Boolean = { false },
        nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
        sleeper: suspend (Long) -> Unit = { delay(it) },
        poll: suspend () -> T?,
    ): T {
        val deadline = nowMillis() + timeoutMillis
        var lastTransient: AccountError? = null
        var consecutiveFailures = 0
        while (true) {
            if (isCancelled()) {
                throw AccountFlowException(AccountErrorKind.Cancelled, "已取消授權，可重新嘗試。")
            }
            try {
                poll()?.let { return it }
                lastTransient = null
                consecutiveFailures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val classified = classifyAccountError(e)
                if (!classified.isTransientForPolling() || ++consecutiveFailures >= 3) {
                    throw AccountFlowException(classified)
                }
                lastTransient = classified
            }
            val remaining = deadline - nowMillis()
            if (remaining <= 0) break
            // Sleep in slices so cancellation and platform callbacks react
            // quickly without polling the broker more often than the interval.
            var waitMillis = minOf(intervalMillis, remaining)
            while (waitMillis > 0) {
                if (isCancelled()) {
                    throw AccountFlowException(AccountErrorKind.Cancelled, "已取消授權，可重新嘗試。")
                }
                if (wakeup()) break
                val slice = minOf(WAKEUP_SLICE_MILLIS, waitMillis)
                sleeper(slice)
                waitMillis -= slice
            }
            if (nowMillis() >= deadline) break
        }
        lastTransient?.let { throw AccountFlowException(it) }
        throw AccountFlowException(
            AccountErrorKind.Timeout,
            "等待授權結果逾時，請確認瀏覽器已完成授權後重新嘗試。",
        )
    }
}
