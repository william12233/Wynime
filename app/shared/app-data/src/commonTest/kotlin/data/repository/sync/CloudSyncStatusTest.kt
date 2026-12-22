package com.wynime.app.data.repository.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CloudSyncStatusTest {
    @Test
    fun `backoff grows exponentially with jitter and caps`() {
        assertEquals(2_500L, SyncBackoff.delayMillis(1, jitterFraction = 0.0))
        assertEquals(5_000L, SyncBackoff.delayMillis(1, jitterFraction = 1.0))
        assertEquals(10_000L, SyncBackoff.delayMillis(2, jitterFraction = 1.0))
        assertEquals(20_000L, SyncBackoff.delayMillis(3, jitterFraction = 1.0))
        assertTrue(SyncBackoff.delayMillis(30, jitterFraction = 1.0) <= SyncBackoff.MAX_DELAY_MILLIS)
        assertTrue(SyncBackoff.delayMillis(30, jitterFraction = 0.0) >= SyncBackoff.MAX_DELAY_MILLIS / 2)
    }

    @Test
    fun `aggregate prefers syncing then failed then pending`() {
        val synced = CloudSyncParticipantStatus(lastSuccessAtMillis = 100)
        val pending = CloudSyncParticipantStatus(phase = CloudSyncPhase.PENDING, pendingCount = 3)
        val failed = CloudSyncParticipantStatus(phase = CloudSyncPhase.FAILED, lastError = "boom")
        val syncing = CloudSyncParticipantStatus(phase = CloudSyncPhase.SYNCING)

        assertEquals(
            CloudSyncPhase.PENDING,
            CloudSyncStatus.aggregate(listOf(synced, pending), signedIn = true).phase,
        )
        assertEquals(
            CloudSyncPhase.FAILED,
            CloudSyncStatus.aggregate(listOf(pending, failed), signedIn = true).phase,
        )
        assertEquals(
            CloudSyncPhase.SYNCING,
            CloudSyncStatus.aggregate(listOf(failed, syncing), signedIn = true).phase,
        )
        val aggregate = CloudSyncStatus.aggregate(listOf(synced, pending), signedIn = true)
        assertEquals(3, aggregate.pendingCount)
        assertEquals(100L, aggregate.lastSuccessAtMillis)
    }
}
