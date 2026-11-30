package com.wynime.app.data.network

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.wynime.app.data.repository.RepositoryException
import com.wynime.app.data.repository.RepositoryNetworkException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

data class RecommendationPage<T>(val items: List<T>, val nextOffset: Int? = null)

internal fun <T : Any> recommendationPagingFlow(
    pageSize: Int,
    limit: Int,
    itemId: (T) -> Any,
    vararg sources: suspend (offset: Int) -> RecommendationPage<T>?,
    filter: (T) -> Boolean = { true },
): Flow<PagingData<T>> = flow {
    coroutineScope {
        emitAll(
            Pager(
                PagingConfig(
                    pageSize = pageSize,
                    initialLoadSize = pageSize,
                    prefetchDistance = 1,
                    enablePlaceholders = false,
                ),
            ) {
                val requests = CoroutineScope(coroutineContext + Job(coroutineContext.job))
                RecommendationPagingSource(requests, limit, itemId, filter, sources.map { Source(it) }).also {
                    it.registerInvalidatedCallback { requests.cancel() }
                }
            }.flow,
        )
    }
}

private class Source<T>(
    val fetch: suspend (offset: Int) -> RecommendationPage<T>?,
) {
    val buffer = ArrayDeque<T>()
    var nextOffset: Int? = 0
    var request: Deferred<Result<RecommendationPage<T>?>>? = null
    var failure: RepositoryException? = null
}

private class RecommendationPagingSource<T : Any>(
    private val requests: CoroutineScope,
    private val limit: Int,
    private val itemId: (T) -> Any,
    private val filter: (T) -> Boolean,
    private val sources: List<Source<T>>,
) : PagingSource<Int, T>() {
    private val delivered = HashSet<Any>()
    private var lastSource: Source<T>? = null
    private var receivedResponse = false
    private var retrying = false

    override fun getRefreshKey(state: PagingState<Int, T>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> {
        if (params is LoadParams.Prepend) return LoadResult.Page(emptyList(), null, null)
        if (retrying) {
            sources.forEach { it.failure = null }
            retrying = false
        }

        val batch = ArrayList<T>()
        while (batch.isEmpty() && delivered.size < limit) {
            for (source in sources) {
                while (source.buffer.isNotEmpty() && batch.size < params.loadSize && delivered.size < limit) {
                    val item = source.buffer.removeFirst()
                    if (filter(item) && delivered.add(itemId(item))) batch.add(item)
                }
            }
            if (batch.isNotEmpty()) break

            sources.forEach { source ->
                val offset = source.nextOffset
                if (offset != null && source.request == null && source.failure == null) {
                    source.request = requests.async {
                        try {
                            Result.success(withTimeout(15.seconds) { source.fetch(offset) })
                        } catch (e: TimeoutCancellationException) {
                            Result.failure(RepositoryNetworkException("Recommendation source timed out", e))
                        } catch (e: Exception) {
                            Result.failure(RepositoryException.wrapOrThrowCancellation(e))
                        }
                    }
                }
            }
            val pending = sources.filter { it.request != null }
            if (pending.isEmpty()) break

            // Give other ready sources a turn before making another request from the last source.
            val (source, response) = select {
                for (source in pending.sortedBy { it === lastSource }) {
                    checkNotNull(source.request).onAwait { source to it }
                }
            }
            source.request = null
            response.fold(
                onSuccess = { page ->
                    source.nextOffset = page?.nextOffset?.takeIf { it > checkNotNull(source.nextOffset) }
                    if (page != null) {
                        receivedResponse = true
                        if (page.items.isNotEmpty()) lastSource = source
                        source.buffer.addAll(page.items)
                    }
                },
                onFailure = { source.failure = RepositoryException.wrapOrThrowCancellation(it) },
            )
        }

        val failure = sources.firstNotNullOfOrNull { it.failure }
        if (batch.isEmpty() && failure != null && (sources.size == 1 || !receivedResponse || delivered.isNotEmpty())) {
            retrying = true
            return LoadResult.Error(failure)
        }

        val reachedLimit = delivered.size >= limit
        if (reachedLimit) sources.forEach { it.request?.cancel() }
        val hasMore = !reachedLimit && sources.any { it.buffer.isNotEmpty() || it.nextOffset != null }
        return LoadResult.Page(
            data = batch,
            prevKey = null,
            nextKey = if (batch.isNotEmpty() && hasMore) (params.key ?: 0) + 1 else null,
        )
    }
}
