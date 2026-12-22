package com.wynime.app.domain.mature

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import com.wynime.app.domain.sourceplugin.SourcePluginIndexEntry
import com.wynime.app.mode.AppMode
import com.wynime.source.plugin.api.SourcePluginPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MatureLibraryRepositoryTest {
    private class InMemoryDataStore<T>(initial: T) : DataStore<T> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<T> = state
        override suspend fun updateData(transform: suspend (t: T) -> T): T {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }

    private val card = MatureSubjectCard(
        ref = MatureSubjectRef("plugin-a", "subject-1"),
        title = "作品一",
        coverUrl = "https://example.com/cover.jpg",
    )

    private fun repository(
        store: InMemoryDataStore<MatureLibraryData>,
        now: () -> Long,
        onLocalChange: () -> Unit = {},
    ): DataStoreMatureLibraryRepository {
        var sequence = 0
        return DataStoreMatureLibraryRepository(
            store = store,
            onLocalChange = onLocalChange,
            now = now,
            mutationIdProvider = { "mutation-${++sequence}" },
        )
    }

    @Test
    fun `favorite add and remove keeps a tombstone and queues pending ops`() = runTest {
        val store = InMemoryDataStore(MatureLibraryData.Empty)
        var now = 100L
        var localChanges = 0
        val repository = repository(store, { now }) { localChanges++ }

        repository.addFavorite(card)
        assertTrue(repository.isFavorite(card.ref))
        assertEquals(listOf(card.ref), repository.favorites.first().map { it.ref })
        val added = store.data.first().pendingOps.single()
        assertEquals(MatureSyncKind.FAVORITE, added.kind)
        assertEquals(card.ref, added.ref)
        assertFalse(added.deleted)
        assertEquals(100L, added.modifiedAt)
        assertEquals(card.title, added.payload?.title)

        now = 200L
        repository.removeFavorite(card.ref)
        assertFalse(repository.isFavorite(card.ref))
        assertTrue(repository.favorites.first().isEmpty())
        // 墓碑留在本地資料中供同步合併，不直接刪列。
        val tombstone = store.data.first().favorites.single()
        assertTrue(tombstone.deleted)
        assertEquals(200L, tombstone.updatedAt)
        // 同一作品待傳只留最新一筆（墓碑）。
        val pending = store.data.first().pendingOps.single()
        assertTrue(pending.deleted)
        assertEquals(200L, pending.modifiedAt)
        assertEquals(2, localChanges)
    }

    @Test
    fun `history progress saves coalesce pending ops per subject`() = runTest {
        val store = InMemoryDataStore(MatureLibraryData.Empty)
        val repository = repository(store, now = { 100L })

        repeat(3) { index ->
            repository.recordHistory(
                MatureHistoryEntry(
                    ref = card.ref,
                    title = card.title,
                    episodeId = "ep-3",
                    episodeTitle = "第 3 集",
                    positionMs = (index + 1) * 10_000L,
                    durationMs = 60_000,
                    updatedAt = 100L + index,
                ),
            )
        }

        val pending = store.data.first().pendingOps.single()
        assertEquals(MatureSyncKind.HISTORY, pending.kind)
        assertEquals(30_000L, pending.payload?.positionMs)
        assertEquals(102L, pending.modifiedAt)
        assertEquals(0.5f, repository.history.first().single().toCard().progress)
    }

    @Test
    fun `search history is stored locally and never queued for sync`() = runTest {
        val store = InMemoryDataStore(MatureLibraryData.Empty)
        val repository = repository(store, now = { 100L })

        repository.addSearchHistory(" 關鍵字 ")
        repository.addSearchHistory("關鍵字")
        repository.addSearchHistory("另一個")

        assertEquals(listOf("另一個", "關鍵字"), repository.searchHistory.first())
        assertTrue(store.data.first().pendingOps.isEmpty())
    }

    @Test
    fun `detail snapshot refresh backfills cover transform without moving progress`() = runTest {
        val store = InMemoryDataStore(MatureLibraryData.Empty)
        var now = 100L
        val repository = repository(store, { now })
        repository.addFavorite(card)
        repository.recordHistory(
            MatureHistoryEntry(
                ref = card.ref,
                title = card.title,
                coverUrl = card.coverUrl,
                episodeId = "ep-3",
                positionMs = 30_000,
                durationMs = 60_000,
                updatedAt = 150L,
            ),
        )

        now = 200L
        val transform = MatureCoverTransform(
            kind = MatureCoverTransform.Kind.AES_128_CBC,
            keyBase64 = "a2V5",
            ivBase64 = "aXY=",
        )
        repository.refreshSnapshotsFromDetail(card.copy(coverTransform = transform))

        val data = store.data.first()
        assertEquals(transform, data.favorites.single().coverTransform)
        assertEquals(transform, data.history.single().coverTransform)
        // 歷史進度與 updatedAt 不因快照回填改變。
        assertEquals(30_000L, data.history.single().positionMs)
        assertEquals(150L, data.history.single().updatedAt)
        val historyOp = data.pendingOps.single { it.kind == MatureSyncKind.HISTORY }
        assertEquals(transform, historyOp.payload?.coverTransform)
        assertEquals(150L, historyOp.modifiedAt)
    }

    @Test
    fun `plugins and caches are filtered by mode`() {
        fun entry(id: String, mature: Boolean) = SourcePluginIndexEntry(
            id = id,
            displayName = id,
            version = "1.0.0",
            website = "https://example.com",
            platforms = setOf(SourcePluginPlatform.ANDROID),
            manifest = "manifest.json",
            mature = mature,
        )

        val entries = listOf(entry("general", mature = false), entry("mature", mature = true))
        assertEquals(
            listOf("general"),
            filterPluginsForMode(entries, AppMode.General).map { it.id },
        )
        assertEquals(
            listOf("mature"),
            filterPluginsForMode(entries, AppMode.Mature).map { it.id },
        )

        assertTrue(isCacheVisibleInMode(mature = false, mode = AppMode.General))
        assertFalse(isCacheVisibleInMode(mature = true, mode = AppMode.General))
        assertTrue(isCacheVisibleInMode(mature = true, mode = AppMode.Mature))
        assertFalse(isCacheVisibleInMode(mature = false, mode = AppMode.Mature))
    }

    @Test
    fun watchedThresholdIncludesEightyPercent() {
        assertFalse(reachedWatchedThreshold(79, 100))
        assertTrue(reachedWatchedThreshold(80, 100))
        assertTrue(reachedWatchedThreshold(81, 100))
        assertFalse(reachedWatchedThreshold(80, 101))
        assertFalse(reachedWatchedThreshold(1, 0))
    }

    @Test
    fun localCategoriesAndEpisodeMarksSurviveRestart() = runTest {
        val legacy = Json.decodeFromString<MatureLibraryData>(
            """{"favorites":[{"ref":{"pluginId":"plugin-a","subjectId":"subject-1"},"title":"作品一","addedAt":1,"updatedAt":1}]}""",
        )
        val store = InMemoryDataStore(legacy)
        val repo = repository(store, now = { 2L })
        assertEquals(MatureFavoriteCategory.WISH, repo.favorites.first().single().category)
        repo.addFavorite(card, MatureFavoriteCategory.DOING)
        assertEquals(MatureFavoriteCategory.DOING, repo.favorites.first().single().category)
        repo.addFavorite(card, MatureFavoriteCategory.DONE)
        repo.setWatched(card.ref, "1", true)
        repo.setWatched(card.ref, "2", true)
        repo.setWatched(card.ref, "1", false)
        assertTrue(store.data.first().pendingOps.isEmpty())
        val saved = Json.encodeToString(MatureLibraryData.serializer(), store.data.first())
        val restored = repository(InMemoryDataStore(Json.decodeFromString<MatureLibraryData>(saved)), now = { 3L })
        assertEquals(MatureFavoriteCategory.DONE, restored.favorites.first().single().category)
        assertEquals(setOf("2"), restored.watched(card.ref).first())
        assertTrue(restored.watched(card.ref.copy(pluginId = "plugin-b")).first().isEmpty())
        restored.removeFavorite(card.ref)
        assertTrue(restored.favorites.first().isEmpty())
        assertEquals(setOf("2"), restored.watched(card.ref).first())
    }

    @Test
    fun emptyOrStaleChannelFallsBackToPlayableEpisodes() {
        val empty = MatureChannel("old", "", emptyList())
        val playable = MatureChannel("new", "", listOf(MatureEpisode("current", "1"), MatureEpisode("next", "2")))
        val detail = MatureSubjectDetail(card, listOf(empty, playable))
        assertEquals(playable, detail.playbackChannel("old", "current"))
        assertEquals(playable, detail.playbackChannel("", "unknown"))
        assertEquals(null, detail.copy(channels = listOf(empty)).playbackChannel("old", "current"))
    }
}
