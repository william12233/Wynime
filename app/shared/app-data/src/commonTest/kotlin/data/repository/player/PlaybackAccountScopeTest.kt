package com.wynime.app.data.repository.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import com.wynime.app.data.persistent.MemoryDataStore
import com.wynime.app.data.persistent.database.dao.createMemoryPlaybackHistoryDao
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackAccountScopeTest {
    @Test
    fun `sync identity maps to stable account key without storing token`() {
        assertEquals("account:abc", playbackAccountKey("account:abc:true"))
        assertEquals("account:abc", playbackAccountKey("account:abc:false"))
        assertTrue(playbackAccountKey("legacy-refresh-token")!!.startsWith("legacy:"))
        assertNull(playbackAccountKey(null))
        assertNull(playbackAccountKey(""))
    }

    @Test
    fun `rows are visible only to their account or before adoption`() {
        assertTrue(isVisibleForAccount(null, "account:a"))
        assertTrue(isVisibleForAccount("account:a", "account:a"))
        assertEquals(false, isVisibleForAccount("account:a", "account:b"))
        assertEquals(false, isVisibleForAccount("account:a", null))
    }

    @Test
    fun `rejected identities are those neither accepted nor returned`() {
        val rejected = rejectedPlaybackIdentities(
            sent = listOf(1 to 10, 1 to 11, 2 to 20),
            accepted = listOf(1 to 10),
            serverChanges = listOf(1 to 11),
        )
        assertEquals(listOf(2 to 20), rejected)
    }

    @Test
    fun `switching account isolates records pending ops and cursor`() = runTest {
        val accountKey = MutableStateFlow<String?>("account:a")
        val repository = EpisodePlayHistoryRepositoryImpl(
            dataStore = MemoryDataStore(EpisodeHistories.Empty),
            playbackHistoryDao = createMemoryPlaybackHistoryDao(),
            nowMillis = { 1_000L },
            accountKeyFlow = accountKey,
        )
        repository.saveOrUpdate(
            episodeId = 1,
            positionMillis = 5_000,
            subjectId = 10,
            durationMillis = 100_000,
        )
        repository.applySyncResult(emptyList(), emptyList(), nextSyncAtMillis = 42)
        assertEquals(1, repository.flow.first().size)
        assertEquals(1, repository.pendingOpsFlow.first().size)
        assertEquals(42L, repository.cursorForAccount("account:a"))

        accountKey.value = "account:b"
        assertTrue(repository.flow.first().isEmpty())
        assertTrue(repository.pendingOpsFlow.first().isEmpty())
        assertEquals(0L, repository.cursorForAccount("account:b"))
        assertNull(repository.getPositionMillisByEpisodeId(1))

        accountKey.value = "account:a"
        assertEquals(1, repository.flow.first().size)
        assertEquals(42L, repository.cursorForAccount("account:a"))
    }

    @Test
    fun `delete without subject does not create a pending op`() = runTest {
        val repository = EpisodePlayHistoryRepositoryImpl(
            dataStore = MemoryDataStore(EpisodeHistories.Empty),
            playbackHistoryDao = createMemoryPlaybackHistoryDao(),
            nowMillis = { 1_000L },
            accountKeyFlow = MutableStateFlow("account:a"),
        )
        repository.saveOrUpdate(episodeId = 1, positionMillis = 5_000, subjectId = null, durationMillis = 100_000)
        repository.remove(1)
        assertTrue(repository.pendingOpsFlow.first().isEmpty())
        assertTrue(repository.flow.first().isEmpty())
    }
}
