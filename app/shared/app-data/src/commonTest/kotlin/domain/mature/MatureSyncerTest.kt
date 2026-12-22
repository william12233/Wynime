package com.wynime.app.domain.mature

import kotlin.coroutines.ContinuationInterceptor
import androidx.datastore.core.DataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import com.wynime.app.data.network.MatureCloudGateway
import com.wynime.app.data.network.WynimeMatureAccepted
import com.wynime.app.data.network.WynimeMatureClearResponse
import com.wynime.app.data.network.WynimeMatureCoverTransform
import com.wynime.app.data.network.WynimeMaturePayload
import com.wynime.app.data.network.WynimeMatureRecord
import com.wynime.app.data.network.WynimeMatureSyncRequest
import com.wynime.app.data.network.WynimeMatureSyncResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MatureSyncerTest {
    private class InMemoryDataStore<T>(initial: T) : DataStore<T> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<T> = state
        override suspend fun updateData(transform: suspend (t: T) -> T): T {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }

    /** 後端 mature endpoint 的最小替身：LWW、cursor、accepted、clear。 */
    private class FakeMatureCloud : MatureCloudGateway {
        val records = mutableMapOf<Triple<String, String, String>, WynimeMatureRecord>()
        val requests = mutableListOf<WynimeMatureSyncRequest>()
        var cursor: Long = 0
        var failNext: Exception? = null
        var dropAccepted: Boolean = false

        fun seed(record: WynimeMatureRecord) {
            cursor += 1
            records[Triple(record.kind, record.pluginId, record.subjectId)] =
                record.copy(revision = cursor)
        }

        override suspend fun syncMatureLibrary(
            accessToken: String,
            request: WynimeMatureSyncRequest,
        ): WynimeMatureSyncResponse {
            requests += request
            failNext?.let {
                failNext = null
                throw it
            }
            val initialCursor = cursor
            val accepted = mutableListOf<WynimeMatureAccepted>()
            val touched = mutableMapOf<Triple<String, String, String>, WynimeMatureRecord>()
            for (change in request.changes) {
                val key = Triple(change.kind, change.pluginId, change.subjectId)
                val existing = records[key]
                val record = if (existing == null || change.modifiedAt > existing.modifiedAt) {
                    cursor += 1
                    WynimeMatureRecord(
                        kind = change.kind,
                        pluginId = change.pluginId,
                        subjectId = change.subjectId,
                        modifiedAt = change.modifiedAt,
                        deleted = change.deleted,
                        revision = cursor,
                        payload = if (change.deleted) null else change.payload,
                    ).also { records[key] = it }
                } else {
                    existing
                }
                touched[key] = record
                if (!dropAccepted) {
                    accepted += WynimeMatureAccepted(change.mutationId, record.revision)
                }
            }
            val result = when {
                request.cursor <= 0 || request.cursor > initialCursor -> records.values.toList()
                else -> records.values.filter { it.revision > request.cursor }
            }
            val merged = (result + touched.values)
                .distinctBy { Triple(it.kind, it.pluginId, it.subjectId) }
                .sortedBy { it.revision }
            return WynimeMatureSyncResponse(cursor = cursor, records = merged, accepted = accepted)
        }

        override suspend fun clearMatureLibrary(accessToken: String): WynimeMatureClearResponse {
            val cleared = records.size
            records.clear()
            cursor = 0
            return WynimeMatureClearResponse(ok = true, cleared = cleared)
        }
    }

    private val ref = MatureSubjectRef("plugin-a", "subject-1")
    private val accountA = MatureAccountIdentity("account-a", "a@example.com")
    private val accountB = MatureAccountIdentity("account-b", "b@example.com")

    private fun favorite(
        updatedAt: Long = 100,
        deleted: Boolean = false,
    ) = MatureFavorite(
        ref = ref,
        title = "作品一",
        coverUrl = "https://example.com/cover.jpg",
        addedAt = 100,
        updatedAt = updatedAt,
        deleted = deleted,
    )

    private fun boundData(
        favorites: List<MatureFavorite> = listOf(favorite()),
        history: List<MatureHistoryEntry> = emptyList(),
        pendingOps: List<MaturePendingOp> = emptyList(),
        syncCursor: Long = 0,
        ownerAccountId: String? = accountA.accountId,
    ) = MatureLibraryData(
        favorites = favorites,
        history = history,
        pendingOps = pendingOps,
        syncCursor = syncCursor,
        ownerAccountId = ownerAccountId,
        syncEnabled = true,
        firstSyncNoticeShown = true,
    )

    private fun syncer(
        store: InMemoryDataStore<MatureLibraryData>,
        cloud: FakeMatureCloud,
        accountFlow: MutableStateFlow<MatureAccountIdentity?>,
        scope: CoroutineScope,
        legacyFlow: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ): MatureSyncer {
        var sequence = 0
        return MatureSyncer(
            store = store,
            cloud = cloud,
            accountFlow = accountFlow,
            accessTokenProvider = { "token" },
            deviceIdProvider = { "device-1" },
            scope = scope,
            legacySessionFlow = legacyFlow,
            ioDispatcher = checkNotNull(scope.coroutineContext[ContinuationInterceptor]),
            now = { 1_000L },
            mutationIdProvider = { "generated-${++sequence}" },
        )
    }

    @Test
    fun `offline pending ops persist and upload after restart`() = runTest {
        val pending = favorite().toPendingOp("mutation-1")
        val store = InMemoryDataStore(
            boundData(
                favorites = listOf(favorite().copy(category = MatureFavoriteCategory.DOING)),
                pendingOps = listOf(pending),
            ),
        )
        val cloud = FakeMatureCloud()
        cloud.failNext = RuntimeException("offline")
        val accountFlow = MutableStateFlow<MatureAccountIdentity?>(null)
        val first = syncer(store, cloud, accountFlow, backgroundScope)
        first.start()
        runCurrent()

        // 登入觸發同步，離線失敗：pending 保留、狀態失敗。
        accountFlow.value = accountA
        runCurrent()
        assertEquals(MatureSyncPhase.FAILED, first.state.value.phase)
        assertEquals(listOf(pending), store.data.first().pendingOps)
        assertTrue(cloud.records.isEmpty())

        // 重開 app（新 syncer、同一個持久化 store）有網後補傳。
        val restarted = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        restarted.start()
        runCurrent()
        assertTrue(store.data.first().pendingOps.isEmpty())
        assertEquals(1, cloud.records.size)
        assertEquals(MatureFavoriteCategory.DOING, store.data.first().favorites.single().category)
        assertEquals(MatureSyncPhase.SYNCED, restarted.state.value.phase)
        assertTrue(store.data.first().syncCursor > 0)
    }

    @Test
    fun `request gate coalesces sync requests within cooldown`() = runTest {
        val store = InMemoryDataStore(boundData(favorites = emptyList()))
        val cloud = FakeMatureCloud()
        val syncer = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        syncer.start()
        runCurrent()
        // 登入觸發第一次同步。
        assertEquals(1, cloud.requests.size)

        repeat(3) { syncer.requestSync() }
        runCurrent()
        assertEquals(1, cloud.requests.size)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, cloud.requests.size)
    }

    @Test
    fun `first merge uploads tombstones and does not resurrect deleted favorites`() = runTest {
        val tombstone = favorite(updatedAt = 300, deleted = true)
        val history = MatureHistoryEntry(
            ref = ref,
            title = "作品一",
            episodeId = "ep-3",
            episodeTitle = "第 3 集",
            positionMs = 754_000,
            durationMs = 1_440_000,
            updatedAt = 200,
        )
        val store = InMemoryDataStore(
            boundData(
                favorites = listOf(tombstone),
                history = listOf(history),
                ownerAccountId = null,
            ),
        )
        val cloud = FakeMatureCloud()
        // 雲端有較舊的未刪除收藏。
        cloud.seed(
            WynimeMatureRecord(
                kind = "favorite",
                pluginId = ref.pluginId,
                subjectId = ref.subjectId,
                modifiedAt = 100,
                deleted = false,
                revision = 0,
                payload = WynimeMaturePayload(title = "作品一", addedAt = 100),
            ),
        )
        val syncer = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()

        val data = store.data.first()
        assertEquals(accountA.accountId, data.ownerAccountId)
        assertTrue(data.favorites.single().deleted)
        val cloudFavorite = cloud.records.getValue(Triple("favorite", ref.pluginId, ref.subjectId))
        assertTrue(cloudFavorite.deleted)
        assertEquals(300, cloudFavorite.modifiedAt)
        // 歷史進度一併上傳。
        val cloudHistory = cloud.records.getValue(Triple("history", ref.pluginId, ref.subjectId))
        assertEquals(754_000, cloudHistory.payload?.positionMs)
        assertEquals("ep-3", cloudHistory.payload?.episodeId)
    }

    @Test
    fun `different account never auto merges`() = runTest {
        val pending = favorite().toPendingOp("mutation-1")
        val store = InMemoryDataStore(boundData(pendingOps = listOf(pending)))
        val cloud = FakeMatureCloud()
        val syncer = syncer(store, cloud, MutableStateFlow(accountB), backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()

        assertTrue(cloud.requests.isEmpty())
        assertEquals(MatureSyncPhase.ACCOUNT_CONFLICT, syncer.state.value.phase)
        assertEquals(listOf(pending), store.data.first().pendingOps)

        // 保留本機、不同步。
        syncer.resolveAccountConflict(mergeIntoCurrent = false)
        runCurrent()
        assertFalse(store.data.first().syncEnabled)
        assertEquals(MatureSyncPhase.DISABLED, syncer.state.value.phase)
        assertEquals(accountA.accountId, store.data.first().ownerAccountId)
    }

    @Test
    fun `account conflict merge uploads local data to current account`() = runTest {
        val store = InMemoryDataStore(boundData())
        val cloud = FakeMatureCloud()
        val syncer = syncer(store, cloud, MutableStateFlow(accountB), backgroundScope)
        syncer.start()
        runCurrent()

        syncer.resolveAccountConflict(mergeIntoCurrent = true)
        runCurrent()
        syncer.syncNow()

        assertEquals(accountB.accountId, store.data.first().ownerAccountId)
        assertEquals(1, cloud.records.size)
        assertTrue(store.data.first().pendingOps.isEmpty())
    }

    @Test
    fun `logout stops sync and keeps local data and pending ops`() = runTest {
        val store = InMemoryDataStore(boundData())
        val cloud = FakeMatureCloud()
        val accountFlow = MutableStateFlow<MatureAccountIdentity?>(accountA)
        val syncer = syncer(store, cloud, accountFlow, backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()
        val requestsBeforeLogout = cloud.requests.size

        accountFlow.value = null
        runCurrent()
        // 登出後本機新變更只入佇列，不送出。
        val pending = favorite(updatedAt = 500).toPendingOp("mutation-after-logout")
        store.updateData { it.copy(pendingOps = listOf(pending)) }
        syncer.syncNow()
        syncer.flushPending()

        assertEquals(requestsBeforeLogout, cloud.requests.size)
        assertEquals(MatureSyncPhase.SIGNED_OUT, syncer.state.value.phase)
        assertEquals(listOf(favorite()), store.data.first().favorites)
        assertEquals(listOf(pending), store.data.first().pendingOps)
    }

    @Test
    fun `unaccepted changes stay pending and surface as failed`() = runTest {
        val pending = favorite().toPendingOp("mutation-1")
        val store = InMemoryDataStore(boundData(pendingOps = listOf(pending)))
        val cloud = FakeMatureCloud()
        cloud.dropAccepted = true
        val syncer = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()

        assertEquals(listOf(pending), store.data.first().pendingOps)
        assertEquals(MatureSyncPhase.FAILED, syncer.state.value.phase)
        assertEquals(MatureSyncError.REJECTED, syncer.state.value.lastError)
    }

    @Test
    fun `clear cloud only keeps local and pauses sync until re-enabled`() = runTest {
        val store = InMemoryDataStore(boundData(pendingOps = listOf(favorite().toPendingOp("initial"))))
        val cloud = FakeMatureCloud()
        val syncer = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()
        assertEquals(1, cloud.records.size)

        val cleared = syncer.clearCloud(alsoClearLocal = false)
        assertEquals(1, cleared)
        assertTrue(cloud.records.isEmpty())
        assertEquals(listOf(favorite()), store.data.first().favorites)
        assertFalse(store.data.first().syncEnabled)

        // 關閉同步期間不把本機推回雲端。
        val requestsBefore = cloud.requests.size
        syncer.syncNow()
        assertEquals(requestsBefore, cloud.requests.size)
        assertTrue(cloud.records.isEmpty())

        // 重新開啟同步：本機全量重新入佇列上傳。
        syncer.setSyncEnabled(true)
        assertTrue(store.data.first().pendingOps.isNotEmpty())
        syncer.syncNow()
        assertEquals(1, cloud.records.size)
    }

    @Test
    fun `clear cloud and local empties both sides`() = runTest {
        val store = InMemoryDataStore(
            boundData(
                history = listOf(
                    MatureHistoryEntry(ref = ref, title = "作品一", updatedAt = 100),
                ),
            ).copy(watchedEpisodes = mapOf(ref.syncKey to setOf("1"))),
        )
        val cloud = FakeMatureCloud()
        val syncer = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()

        syncer.clearCloud(alsoClearLocal = true)

        assertTrue(cloud.records.isEmpty())
        val data = store.data.first()
        assertTrue(data.favorites.isEmpty())
        assertTrue(data.history.isEmpty())
        assertTrue(data.watchedEpisodes.isEmpty())
        assertTrue(data.pendingOps.isEmpty())
        assertEquals(0, data.syncCursor)
    }

    @Test
    fun `remote cloud clear is detected on pull and clears local`() = runTest {
        val store = InMemoryDataStore(boundData(syncCursor = 5))
        val cloud = FakeMatureCloud()
        val syncer = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()

        val data = store.data.first()
        assertTrue(data.favorites.isEmpty())
        assertEquals(0, data.syncCursor)
    }

    @Test
    fun `legacy session surfaces account required and never syncs`() = runTest {
        val store = InMemoryDataStore(boundData(ownerAccountId = null))
        val cloud = FakeMatureCloud()
        val syncer = syncer(
            store,
            cloud,
            MutableStateFlow(null),
            backgroundScope,
            legacyFlow = MutableStateFlow(true),
        )
        syncer.start()
        runCurrent()
        syncer.syncNow()

        assertEquals(MatureSyncPhase.ACCOUNT_REQUIRED, syncer.state.value.phase)
        assertTrue(cloud.requests.isEmpty())
    }

    @Test
    fun `pull applies remote history progress for continue watching`() = runTest {
        val transform = MatureCoverTransform(
            kind = MatureCoverTransform.Kind.AES_128_CBC,
            keyBase64 = "a2V5",
            ivBase64 = "aXY=",
        )
        val store = InMemoryDataStore(boundData(favorites = emptyList()))
        val cloud = FakeMatureCloud()
        cloud.seed(
            WynimeMatureRecord(
                kind = "history",
                pluginId = ref.pluginId,
                subjectId = ref.subjectId,
                modifiedAt = 900,
                deleted = false,
                revision = 0,
                payload = WynimeMaturePayload(
                    title = "作品一",
                    coverUrl = "https://example.com/cover.jpg",
                    coverTransform = WynimeMatureCoverTransform(
                        kind = "AES_128_CBC",
                        keyBase64 = "a2V5",
                        ivBase64 = "aXY=",
                    ),
                    episodeId = "ep-3",
                    episodeTitle = "第 3 集",
                    positionMs = 754_000,
                    durationMs = 1_440_000,
                ),
            ),
        )
        val syncer = syncer(store, cloud, MutableStateFlow(accountA), backgroundScope)
        syncer.start()
        runCurrent()
        syncer.syncNow()

        val entry = store.data.first().history.single()
        assertEquals("ep-3", entry.episodeId)
        assertEquals(754_000, entry.positionMs)
        assertEquals(transform, entry.coverTransform)
        assertEquals("ep-3", entry.toCard().episodeId)
    }

    @Test
    fun `wire payload only carries fields for its kind`() {
        val favoriteOp = MaturePendingOp(
            mutationId = "m1",
            kind = MatureSyncKind.FAVORITE,
            ref = ref,
            modifiedAt = 100,
            deleted = false,
            payload = MatureSyncPayload(
                title = "作品一",
                addedAt = 100,
                episodeId = "ep-1",
                positionMs = 10,
                durationMs = 20,
            ),
        )
        val favoriteWire = favoriteOp.toWireChange()
        assertEquals("favorite", favoriteWire.kind)
        assertEquals(100, favoriteWire.payload?.addedAt)
        assertEquals(null, favoriteWire.payload?.episodeId)
        assertEquals(0, favoriteWire.payload?.positionMs)

        val historyOp = favoriteOp.copy(
            kind = MatureSyncKind.HISTORY,
            payload = favoriteOp.payload?.copy(addedAt = 100),
        )
        val historyWire = historyOp.toWireChange()
        assertEquals("history", historyWire.kind)
        assertEquals(null, historyWire.payload?.addedAt)
        assertEquals("ep-1", historyWire.payload?.episodeId)

        val tombstoneWire = favoriteOp.copy(deleted = true).toWireChange()
        assertEquals(null, tombstoneWire.payload)
        assertTrue(tombstoneWire.deleted)
    }
}
