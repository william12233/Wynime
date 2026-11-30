package com.wynime.app.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.wynime.app.data.models.trending.TrendingSubjectInfo
import com.wynime.app.data.models.trending.TrendsInfo
import com.wynime.app.data.repository.Repository
import com.wynime.app.data.repository.RepositoryException
import com.wynime.app.data.repository.RepositoryNetworkException
import com.wynime.app.data.repository.RepositoryRateLimitedException
import com.wynime.app.data.repository.RepositoryServiceUnavailableException
import com.wynime.utils.coroutines.IO_
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TrendsRepository(
    private val dataSource: BangumiExploreDataSource,
    private val ioDispatcher: CoroutineContext = Dispatchers.IO_,
    private val clock: Clock = Clock.System,
    private val cacheDuration: Duration = 10.minutes,
) : Repository() {
    private val cacheMutex = Mutex()
    private var cachedFirstPage: CachedTrendingPage? = null

    suspend fun getTrendsInfo(forceRefresh: Boolean = false): TrendsInfo {
        return loadFirstPage(forceRefresh).toTrendsInfo()
    }

    internal suspend fun getRecommendationPage(offset: Int): RecommendationPage<TrendingSubjectInfo> {
        val page = if (offset == 0) {
            loadFirstPage(forceRefresh = false)
        } else {
            withContext(ioDispatcher) { requestPage(offset) }
        }
        val end = offset + page.receivedCount
        return RecommendationPage(
            items = page.subjects.map { it.toTrendingSubjectInfo() },
            nextOffset = end.takeIf { page.receivedCount > 0 && end < page.total },
        )
    }

    private suspend fun requestPage(offset: Int): BangumiTrendingPage = try {
        dataSource.getTrendingSubjects(limit = PAGE_SIZE, offset = offset)
    } catch (e: BangumiExploreRequestException) {
        when (e.statusCode) {
            429 -> throw RepositoryRateLimitedException(e.message, e)
            in 500..599 -> throw RepositoryServiceUnavailableException(e.message, e)
            else -> throw e
        }
    }

    private suspend fun loadFirstPage(forceRefresh: Boolean): BangumiTrendingPage = cacheMutex.withLock {
        if (!forceRefresh) {
            cachedFirstPage
                ?.takeIf { clock.now() - it.cachedAt < cacheDuration }
                ?.let { return@withLock it.page }
        }

        val page = try {
            withContext(ioDispatcher) {
                withTimeoutOrNull(15.seconds) { requestPage(offset = 0) }
                    ?: throw RepositoryNetworkException("Bangumi trending timed out")
            }
        } catch (e: Exception) {
            throw RepositoryException.wrapOrThrowCancellation(e)
        }
        cachedFirstPage = CachedTrendingPage(page, clock.now())
        page
    }

    private data class CachedTrendingPage(
        val page: BangumiTrendingPage,
        val cachedAt: Instant,
    )

    private companion object {
        const val PAGE_SIZE = 12
    }
}

internal fun BangumiTrendingPage.toTrendsInfo(): TrendsInfo {
    return TrendsInfo(
        subjects = subjects.map { it.toTrendingSubjectInfo() },
        total = total,
    )
}

internal fun BangumiExploreSubject.toTrendingSubjectInfo(): TrendingSubjectInfo {
    val fallbackName = "Bangumi #$id"
    return TrendingSubjectInfo(
        bangumiId = id,
        nameCn = nameCn.ifBlank { name }.ifBlank { fallbackName },
        name = name.ifBlank { nameCn }.ifBlank { fallbackName },
        imageLarge = imageLarge,
        nsfw = nsfw,
        score = score,
        scoreCount = scoreCount,
        rank = rank,
        tags = tags,
        airDate = airDate,
        trendingCount = trendingCount,
    )
}
