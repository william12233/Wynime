package com.wynime.app.data.repository.episode

import androidx.datastore.core.DataStore
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.repository.RepositoryNetworkException
import com.wynime.app.data.repository.RepositoryRequestError
import com.wynime.datasources.api.paging.Paged
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

@Serializable
data class CachedEpisodeCatalog(
    val episodes: List<EpisodeInfo>,
    val updatedAtMillis: Long,
)

class EpisodeCatalogRepository(
    private val store: DataStore<Map<Int, CachedEpisodeCatalog>>,
    private val loadPage: suspend (subjectId: Int, offset: Int) -> Paged<EpisodeInfo>,
    private val clock: Clock = Clock.System,
) {
    private val refreshLock = SynchronizedObject()
    private val refreshes = mutableMapOf<Int, CompletableDeferred<Unit>>()

    fun catalogFlow(subjectId: Int) = store.data.map { it[subjectId] }.distinctUntilChanged()

    suspend fun refresh(subjectId: Int, force: Boolean = false) {
        while (true) {
            val attempt = CompletableDeferred<Unit>()
            val running = synchronized(refreshLock) {
                refreshes.getOrPut(subjectId) { attempt }
            }
            if (running !== attempt) {
                try {
                    return running.await()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            try {
                val now = clock.now().toEpochMilliseconds()
                val cached = catalogFlow(subjectId).first()
                if (force || cached == null || now - cached.updatedAtMillis >= 1.hours.inWholeMilliseconds) {
                    val episodes = withTimeoutOrNull(15.seconds) { loadCatalog(subjectId) }
                        ?: throw RepositoryNetworkException("Episode list timed out")
                    store.updateData { it + (subjectId to CachedEpisodeCatalog(episodes, now)) }
                }
            } catch (error: Throwable) {
                synchronized(refreshLock) { refreshes.remove(subjectId) }
                attempt.completeExceptionally(error)
                throw error
            }
            synchronized(refreshLock) { refreshes.remove(subjectId) }
            attempt.complete(Unit)
            return
        }
    }

    private suspend fun loadCatalog(subjectId: Int): List<EpisodeInfo> {
        val episodes = mutableMapOf<Int, EpisodeInfo>()
        var offset = 0
        var total: Int? = null
        while (true) {
            val page = loadPage(subjectId, offset)
            if ((total != null && page.total != null && total != page.total) ||
                (page.hasMore && page.page.isEmpty())
            ) {
                throw RepositoryRequestError("Bangumi 集數分頁不完整")
            }
            total = page.total ?: total
            for (episode in page.page) {
                if (episode.episodeId <= 0 || episodes.put(episode.episodeId, episode) != null) {
                    throw RepositoryRequestError("Bangumi 集數資料有無效或重複的集數")
                }
            }
            if (!page.hasMore) {
                if (total != null && episodes.size != total) {
                    throw RepositoryRequestError("Bangumi 集數分頁不完整")
                }
                return episodes.values.sortedBy { it.sort }
            }
            offset += page.page.size
        }
    }
}
