package com.wynime.app.domain.mature

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.wynime.utils.platform.Uuid
import kotlin.time.Clock

interface MatureLibraryRepository {
    /** 未刪除的收藏，依加入時間新到舊。 */
    val favorites: Flow<List<MatureFavorite>>

    /** 未刪除的觀看歷史，依最後觀看時間新到舊。 */
    val history: Flow<List<MatureHistoryEntry>>

    val searchHistory: Flow<List<String>>

    suspend fun isFavorite(ref: MatureSubjectRef): Boolean
    suspend fun addFavorite(card: MatureSubjectCard, category: MatureFavoriteCategory = MatureFavoriteCategory.WISH)
    fun watched(ref: MatureSubjectRef): Flow<Set<String>>
    suspend fun setWatched(ref: MatureSubjectRef, episodeId: String, watched: Boolean)
    suspend fun removeFavorite(ref: MatureSubjectRef)
    suspend fun recordHistory(entry: MatureHistoryEntry)
    suspend fun removeHistory(ref: MatureSubjectRef)
    suspend fun addSearchHistory(keyword: String)
    suspend fun removeSearchHistory(keyword: String)
    suspend fun clearSearchHistory()

    /**
     * 詳情頁載入後回填收藏/歷史的顯示快照（標題、封面、transform）。
     * 舊紀錄缺 transform 時靠此補齊再同步；歷史不更動進度與 updatedAt，
     * 避免舊進度蓋掉其他裝置較新的進度。
     */
    suspend fun refreshSnapshotsFromDetail(card: MatureSubjectCard)
}

/**
 * 成熟模式本機儲存：本機寫入是第一寫入點，每次收藏/歷史變更同時
 * 把待傳變更持久化入佇列，再通知同步器請求同步。同步失敗不影響
 * 本機操作；搜尋紀錄只存本機，不入同步佇列。
 */
class DataStoreMatureLibraryRepository(
    private val store: DataStore<MatureLibraryData>,
    private val onLocalChange: () -> Unit = {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val mutationIdProvider: () -> String = { Uuid.randomString() },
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

    override fun watched(ref: MatureSubjectRef): Flow<Set<String>> =
        store.data.map { it.watchedEpisodes[ref.syncKey].orEmpty() }

    override suspend fun setWatched(ref: MatureSubjectRef, episodeId: String, watched: Boolean) {
        store.updateData { data ->
            val bySubject = data.watchedEpisodes
            val episodes = bySubject[ref.syncKey].orEmpty()
            val updated = if (watched) episodes + episodeId else episodes - episodeId
            data.copy(
                watchedEpisodes = if (updated.isEmpty()) bySubject - ref.syncKey
                else bySubject + (ref.syncKey to updated),
            )
        }
    }

    override suspend fun addFavorite(card: MatureSubjectCard, category: MatureFavoriteCategory) {
        val timestamp = now()
        var added = false
        store.updateData { data ->
            val existing = data.favorites.firstOrNull { it.ref == card.ref }
            if (existing != null && !existing.deleted) {
                // 分類只存在本機，不覆寫雲端收藏時間。
                return@updateData data.copy(
                    favorites = data.favorites.map { if (it.ref == card.ref) it.copy(category = category) else it },
                )
            }
            added = true
            val favorite = MatureFavorite(
                ref = card.ref,
                category = category,
                title = card.title,
                coverUrl = card.coverUrl,
                coverTransform = card.coverTransform,
                addedAt = timestamp,
                updatedAt = timestamp,
                deleted = false,
            )
            data.copy(
                favorites = data.favorites.filter { it.ref != card.ref } + favorite,
                pendingOps = data.pendingOps.enqueueMatureOp(
                    favorite.toPendingOp(mutationIdProvider()),
                ),
            )
        }
        if (added) onLocalChange()
    }

    override suspend fun removeFavorite(ref: MatureSubjectRef) {
        val timestamp = now()
        var changed = false
        store.updateData { data ->
            val existing = data.favorites.firstOrNull { it.ref == ref }
            if (existing == null) {
                data
            } else {
                changed = true
                val tombstone = existing.copy(updatedAt = timestamp, deleted = true)
                data.copy(
                    favorites = data.favorites.filter { it.ref != ref } + tombstone,
                    pendingOps = data.pendingOps.enqueueMatureOp(
                        tombstone.toPendingOp(mutationIdProvider()),
                    ),
                )
            }
        }
        if (changed) onLocalChange()
    }

    override suspend fun recordHistory(entry: MatureHistoryEntry) {
        val saved = entry.copy(deleted = false)
        store.updateData { data ->
            data.copy(
                history = data.history.filter { it.ref != entry.ref } + saved,
                pendingOps = data.pendingOps.enqueueMatureOp(
                    saved.toPendingOp(mutationIdProvider()),
                ),
            )
        }
        onLocalChange()
    }

    override suspend fun removeHistory(ref: MatureSubjectRef) {
        val timestamp = now()
        var changed = false
        store.updateData { data ->
            val existing = data.history.firstOrNull { it.ref == ref }
            if (existing == null) {
                data
            } else {
                changed = true
                val tombstone = existing.copy(updatedAt = timestamp, deleted = true)
                data.copy(
                    history = data.history.filter { it.ref != ref } + tombstone,
                    pendingOps = data.pendingOps.enqueueMatureOp(
                        tombstone.toPendingOp(mutationIdProvider()),
                    ),
                )
            }
        }
        if (changed) onLocalChange()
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

    override suspend fun refreshSnapshotsFromDetail(card: MatureSubjectCard) {
        var changed = false
        store.updateData { data ->
            var pendingOps = data.pendingOps
            val favorites = data.favorites.map { favorite ->
                if (favorite.ref != card.ref || favorite.deleted ||
                    (favorite.title == card.title && favorite.coverUrl == card.coverUrl &&
                        favorite.coverTransform == card.coverTransform)
                ) {
                    favorite
                } else {
                    changed = true
                    val updated = favorite.copy(
                        title = card.title,
                        coverUrl = card.coverUrl,
                        coverTransform = card.coverTransform,
                        updatedAt = now(),
                    )
                    pendingOps = pendingOps.enqueueMatureOp(
                        updated.toPendingOp(mutationIdProvider()),
                    )
                    updated
                }
            }
            val history = data.history.map { entry ->
                if (entry.ref != card.ref || entry.deleted ||
                    entry.coverTransform != null || card.coverTransform == null
                ) {
                    entry
                } else {
                    changed = true
                    val updated = entry.copy(
                        title = card.title,
                        coverUrl = card.coverUrl,
                        coverTransform = card.coverTransform,
                    )
                    // updatedAt 不變：待傳變更以原 modifiedAt 入佇列，
                    // 已有較新進度待傳時 enqueue 會保留較新者。
                    pendingOps = pendingOps.enqueueMatureOp(
                        updated.toPendingOp(mutationIdProvider()),
                    )
                    updated
                }
            }
            if (!changed) data else data.copy(
                favorites = favorites,
                history = history,
                pendingOps = pendingOps,
            )
        }
        if (changed) onLocalChange()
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
