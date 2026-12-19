package com.wynime.app.domain.mature

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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

    private class RecordingSyncGateway : MatureSyncGateway {
        val pushedFavorites = mutableListOf<MatureFavorite>()
        val pushedHistory = mutableListOf<MatureHistoryEntry>()
        var remoteFavorites: List<MatureFavorite> = emptyList()
        var remoteHistory: List<MatureHistoryEntry> = emptyList()

        override suspend fun pushFavorite(favorite: MatureFavorite) {
            pushedFavorites += favorite
        }

        override suspend fun pushHistory(entry: MatureHistoryEntry) {
            pushedHistory += entry
        }

        override suspend fun pullFavorites(): List<MatureFavorite> = remoteFavorites
        override suspend fun pullHistory(): List<MatureHistoryEntry> = remoteHistory
    }

    private val card = MatureSubjectCard(
        ref = MatureSubjectRef("plugin-a", "subject-1"),
        title = "作品一",
        coverUrl = "https://example.com/cover.jpg",
    )

    @Test
    fun `favorite add and remove keeps a tombstone and pushes to sync`() = runTest {
        val store = InMemoryDataStore(MatureLibraryData.Empty)
        val gateway = RecordingSyncGateway()
        var now = 100L
        val repository = DataStoreMatureLibraryRepository(store, gateway) { now }

        repository.addFavorite(card)
        assertTrue(repository.isFavorite(card.ref))
        assertEquals(listOf(card.ref), repository.favorites.first().map { it.ref })
        assertEquals(1, gateway.pushedFavorites.size)
        assertFalse(gateway.pushedFavorites.single().deleted)

        now = 200L
        repository.removeFavorite(card.ref)
        assertFalse(repository.isFavorite(card.ref))
        assertTrue(repository.favorites.first().isEmpty())
        // 墓碑留在本地資料中供同步合併，不直接刪列。
        val tombstone = store.data.first().favorites.single()
        assertTrue(tombstone.deleted)
        assertEquals(200L, tombstone.updatedAt)
        assertTrue(gateway.pushedFavorites.last().deleted)
    }

    @Test
    fun `remote merge uses last write wins and respects tombstones`() = runTest {
        val store = InMemoryDataStore(MatureLibraryData.Empty)
        val gateway = RecordingSyncGateway()
        var now = 100L
        val repository = DataStoreMatureLibraryRepository(store, gateway) { now }

        repository.addFavorite(card)
        now = 300L
        repository.removeFavorite(card.ref)

        // 遠端有一筆較舊的未刪除紀錄，不可把已刪除收藏帶回來。
        gateway.remoteFavorites = listOf(
            MatureFavorite(
                ref = card.ref,
                title = card.title,
                addedAt = 100L,
                updatedAt = 100L,
                deleted = false,
            ),
            MatureFavorite(
                ref = MatureSubjectRef("plugin-a", "subject-2"),
                title = "作品二",
                addedAt = 150L,
                updatedAt = 150L,
            ),
        )
        repository.syncFromRemote()

        val favorites = repository.favorites.first()
        assertEquals(listOf("subject-2"), favorites.map { it.ref.subjectId })
    }

    @Test
    fun `history and search history are stored separately`() = runTest {
        val store = InMemoryDataStore(MatureLibraryData.Empty)
        val repository = DataStoreMatureLibraryRepository(store) { 100L }

        repository.recordHistory(
            MatureHistoryEntry(
                ref = card.ref,
                title = card.title,
                episodeId = "ep-3",
                episodeTitle = "第 3 集",
                positionMs = 30_000,
                durationMs = 60_000,
                updatedAt = 100L,
            ),
        )
        val history = repository.history.first().single()
        assertEquals(0.5f, history.toCard().progress)

        repository.addSearchHistory(" 關鍵字 ")
        repository.addSearchHistory("關鍵字")
        repository.addSearchHistory("另一個")
        assertEquals(listOf("另一個", "關鍵字"), repository.searchHistory.first())

        repository.removeSearchHistory("關鍵字")
        assertEquals(listOf("另一個"), repository.searchHistory.first())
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
}
