package com.wynime.app.domain.mature

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.time.Clock

/**
 * 成熟模式同步通道，對應帳號同步的 mature.favorite / mature.history 命名空間。
 *
 * 本地儲存是第一寫入點；同步通道把紀錄（含刪除墓碑）推到伺服器並拉回其他裝置的變更。
 * 整合點：後端 mature 命名空間與客戶端同步介面合併後提供實作並在 DI 綁定；
 * 未綁定時收藏與歷史只存在本機。
 */
interface MatureSyncGateway {
    suspend fun pushFavorite(favorite: MatureFavorite)
    suspend fun pushHistory(entry: MatureHistoryEntry)
    suspend fun pullFavorites(): List<MatureFavorite>
    suspend fun pullHistory(): List<MatureHistoryEntry>
}

interface MatureLibraryRepository {
    /** 未刪除的收藏，依加入時間新到舊。 */
    val favorites: Flow<List<MatureFavorite>>

    /** 未刪除的觀看歷史，依最後觀看時間新到舊。 */
    val history: Flow<List<MatureHistoryEntry>>

    val searchHistory: Flow<List<String>>

    suspend fun isFavorite(ref: MatureSubjectRef): Boolean
    suspend fun addFavorite(card: MatureSubjectCard)
    suspend fun removeFavorite(ref: MatureSubjectRef)
    suspend fun recordHistory(entry: MatureHistoryEntry)
    suspend fun removeHistory(ref: MatureSubjectRef)
    suspend fun addSearchHistory(keyword: String)
    suspend fun removeSearchHistory(keyword: String)
    suspend fun clearSearchHistory()

    /** 拉取遠端收藏與歷史並以 updatedAt 做紀錄層級 last-write-wins 合併。無同步通道時不做事。 */
    suspend fun syncFromRemote()
}

class DataStoreMatureLibraryRepository(
    private val store: DataStore<MatureLibraryData>,
    private val syncGateway: MatureSyncGateway? = null,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : MatureLibraryRepository {
    override val favorites: Flow<List<MatureFavorite>> = store.data.map { data ->
        data.favorites.filter { !it.deleted }.sortedByDescending { it.addedAt }
    }

    override val history: Flow<List<MatureHistoryEntry>> = store.data.map { data ->
        data.history.filter { !it.deleted }.sortedByDescending { it.updatedAt }
    }

    override val searchHistory: Flow<List<String>> = store.data.map { it.searchHistory }

    override suspend fun isFavorite(ref: MatureSubjectRef): Boolean =
        store.data.first().favorites.any { it.ref == ref && !it.deleted }

    override suspend fun addFavorite(card: MatureSubjectCard) {
        val timestamp = now()
        var saved: MatureFavorite? = null
        store.updateData { data ->
            val existing = data.favorites.firstOrNull { it.ref == card.ref }
            val favorite = MatureFavorite(
                ref = card.ref,
                title = card.title,
                coverUrl = card.coverUrl,
                coverTransform = card.coverTransform,
                addedAt = existing?.takeIf { !it.deleted }?.addedAt ?: timestamp,
                updatedAt = timestamp,
                deleted = false,
            )
            saved = favorite
            data.copy(
                favorites = data.favorites.filter { it.ref != card.ref } + favorite,
            )
        }
        saved?.let { syncGateway?.pushFavorite(it) }
    }

    override suspend fun removeFavorite(ref: MatureSubjectRef) {
        val timestamp = now()
        var tombstone: MatureFavorite? = null
        store.updateData { data ->
            val existing = data.favorites.firstOrNull { it.ref == ref }
            if (existing == null) {
                data
            } else {
                val updated = existing.copy(updatedAt = timestamp, deleted = true)
                tombstone = updated
                data.copy(
                    favorites = data.favorites.filter { it.ref != ref } + updated,
                )
            }
        }
        tombstone?.let { syncGateway?.pushFavorite(it) }
    }

    override suspend fun recordHistory(entry: MatureHistoryEntry) {
        store.updateData { data ->
            data.copy(
                history = data.history.filter { it.ref != entry.ref } + entry.copy(deleted = false),
            )
        }
        syncGateway?.pushHistory(entry.copy(deleted = false))
    }

    override suspend fun removeHistory(ref: MatureSubjectRef) {
        val timestamp = now()
        var tombstone: MatureHistoryEntry? = null
        store.updateData { data ->
            val existing = data.history.firstOrNull { it.ref == ref }
            if (existing == null) {
                data
            } else {
                val updated = existing.copy(updatedAt = timestamp, deleted = true)
                tombstone = updated
                data.copy(
                    history = data.history.filter { it.ref != ref } + updated,
                )
            }
        }
        tombstone?.let { syncGateway?.pushHistory(it) }
    }

    override suspend fun addSearchHistory(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        store.updateData { data ->
            data.copy(
                searchHistory = (listOf(trimmed) + data.searchHistory.filter { it != trimmed })
                    .take(MAX_SEARCH_HISTORY),
            )
        }
    }

    override suspend fun removeSearchHistory(keyword: String) {
        store.updateData { data ->
            data.copy(searchHistory = data.searchHistory.filter { it != keyword })
        }
    }

    override suspend fun clearSearchHistory() {
        store.updateData { it.copy(searchHistory = emptyList()) }
    }

    override suspend fun syncFromRemote() {
        val gateway = syncGateway ?: return
        val remoteFavorites = gateway.pullFavorites()
        val remoteHistory = gateway.pullHistory()
        store.updateData { data ->
            data.copy(
                favorites = mergeByRef(data.favorites, remoteFavorites, { it.ref }, { it.updatedAt }),
                history = mergeByRef(data.history, remoteHistory, { it.ref }, { it.updatedAt }),
            )
        }
    }

    private companion object {
        const val MAX_SEARCH_HISTORY = 20
    }
}

/** 紀錄層級 last-write-wins：同一身分保留 updatedAt 較新的一筆，墓碑同樣參與比較。 */
internal fun <T> mergeByRef(
    local: List<T>,
    remote: List<T>,
    refOf: (T) -> MatureSubjectRef,
    updatedAtOf: (T) -> Long,
): List<T> {
    val merged = LinkedHashMap<MatureSubjectRef, T>()
    for (item in local + remote) {
        val ref = refOf(item)
        val existing = merged[ref]
        if (existing == null || updatedAtOf(item) >= updatedAtOf(existing)) {
            merged[ref] = item
        }
    }
    return merged.values.toList()
}
