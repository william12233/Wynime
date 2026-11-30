package com.wynime.app.data.network

import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import com.wynime.app.data.repository.RepositoryNetworkException
import com.wynime.app.data.repository.RepositoryServiceUnavailableException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RecommendationPagingTest {
    @Test
    fun showsTagResultsWhileRelationsArePendingAndRequestsMoreOnAccess() = runTest {
        val relationCancelled = CompletableDeferred<Unit>()
        val searchOffsets = mutableListOf<Int>()
        val presenter = present(
            recommendationPagingFlow(
                2, 5, { it },
                {
                    try {
                        awaitCancellation()
                    } finally {
                        relationCancelled.complete(Unit)
                    }
                },
                { offset ->
                    searchOffsets += offset
                    if (offset == 0) RecommendationPage(listOf(1, 2), 2)
                    else RecommendationPage(listOf(2, 3, 4))
                },
            ),
        )

        runCurrent()
        assertEquals(listOf(1, 2), presenter.snapshot().items)
        assertEquals(listOf(0), searchOffsets)
        assertEquals(false, relationCancelled.isCompleted)

        assertEquals(2, presenter[1])
        runCurrent()
        assertEquals(listOf(1, 2, 3, 4), presenter.snapshot().items)
        assertEquals(listOf(0, 2), searchOffsets)
        assertEquals(false, relationCancelled.isCompleted)

        assertEquals(4, presenter[3])
        advanceTimeBy(15_000)
        runCurrent()
        assertTrue(relationCancelled.isCompleted)
        val error = assertIs<LoadState.Error>(presenter.loadStateFlow.value?.append)
        assertIs<RepositoryNetworkException>(error.error)
        assertEquals(listOf(1, 2, 3, 4), presenter.snapshot().items)
    }

    @Test
    fun failedTrendingDoesNotBlockCalendarAndRetryKeepsExistingCards() = runTest {
        var trendingRequests = 0
        var calendarRequests = 0
        val presenter = present(
            recommendationPagingFlow(
                2, 3, { it },
                {
                    trendingRequests++
                    if (trendingRequests == 1) throw RepositoryServiceUnavailableException("HTTP 502")
                    RecommendationPage(listOf(2, 3, 4))
                },
                {
                    calendarRequests++
                    RecommendationPage(listOf(1, 2))
                },
            ),
        )
        runCurrent()
        assertEquals(listOf(1, 2), presenter.snapshot().items)
        assertIs<LoadState.NotLoading>(presenter.loadStateFlow.value?.refresh)

        assertEquals(2, presenter[1])
        runCurrent()
        val error = assertIs<LoadState.Error>(presenter.loadStateFlow.value?.append)
        assertIs<RepositoryServiceUnavailableException>(error.error)
        assertEquals(listOf(1, 2), presenter.snapshot().items)

        presenter.retry()
        runCurrent()
        assertEquals(listOf(1, 2, 3), presenter.snapshot().items)
        assertEquals(LoadState.NotLoading(endOfPaginationReached = true), presenter.loadStateFlow.value?.append)
        assertEquals(2, trendingRequests)
        assertEquals(1, calendarRequests)
    }

    @Test
    fun showsRelationsWhenTagsFailAndCancelsWorkWhenCollectionEnds() = runTest {
        val relationPresenter = present(
            recommendationPagingFlow(
                2, 5, { it },
                { RecommendationPage(listOf(1)) },
                { throw RepositoryNetworkException("Tag search failed") },
            ),
        )
        runCurrent()
        assertEquals(listOf(1), relationPresenter.snapshot().items)

        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val paging = recommendationPagingFlow<Int>(
            2, 5, { it },
            {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            },
        )
        val probe = Probe<Int>(coroutineContext)
        val collector = backgroundScope.launch { paging.collectLatest(probe::collectFrom) }
        started.await()
        collector.cancel()
        stopped.await()
    }

    @Test
    fun distinguishesARealEmptyResultFromAllAvailableSourcesFailing() = runTest {
        val failed = present(
            recommendationPagingFlow<Int>(
                2, 5, { it },
                { throw RepositoryNetworkException("No network") },
                { null },
            ),
        )
        val empty = present(
            recommendationPagingFlow<Int>(
                2, 5, { it },
                { throw RepositoryNetworkException("No network") },
                { RecommendationPage(emptyList()) },
            ),
        )

        assertIs<LoadState.Error>(failed.loadStateFlow.first { it?.refresh is LoadState.Error }?.refresh)
        assertIs<LoadState.NotLoading>(empty.loadStateFlow.first { it?.refresh is LoadState.NotLoading }?.refresh)
        assertTrue(empty.snapshot().items.isEmpty())
    }

    private fun <T : Any> TestScope.present(flow: Flow<PagingData<T>>): Probe<T> {
        val presenter = Probe<T>(coroutineContext)
        backgroundScope.launch { flow.collectLatest(presenter::collectFrom) }
        return presenter
    }

    private class Probe<T : Any>(context: CoroutineContext) :
        PagingDataPresenter<T>(mainContext = context) {
        override suspend fun presentPagingDataEvent(event: PagingDataEvent<T>) = Unit
    }
}
