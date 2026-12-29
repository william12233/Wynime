package com.wynime.app.ui.mature

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TransferSummaryTest {
    @Test
    fun pauseResumeAndRemove() = runTest {
        val first = MutableStateFlow(true)
        val second = MutableStateFlow(false)
        val queue = MutableStateFlow(listOf(first, second))
        var count = -1
        backgroundScope.launch { queue.activeTransfers { it }.collect { count = it.size } }
        fun checkCount(expected: Int) {
            testScheduler.runCurrent()
            assertEquals(expected, count)
        }
        checkCount(1)
        second.value = true
        checkCount(2)
        first.value = false
        checkCount(1)
        second.value = false
        checkCount(0)
        first.value = true
        checkCount(1)
        queue.value = emptyList()
        checkCount(0)
    }

    @Test
    fun concurrentQueuesDrainIndependently() {
        assertEquals(TransferSummary(3, 50), summarizeTransfers(listOf(0f, 1f), listOf(.5f)))
        assertEquals(TransferSummary(1, 50), summarizeTransfers(emptyList(), listOf(.5f)))
        assertEquals(TransferSummary(1, 25), summarizeTransfers(listOf(.25f), emptyList()))
        assertEquals(TransferSummary(0, null), summarizeTransfers(emptyList(), emptyList()))
    }

    @Test
    fun resolvingTaskKeepsServiceActiveWithIndeterminateProgress() {
        assertEquals(TransferSummary(2, null), summarizeTransfers(listOf(null), listOf(.5f)))
    }
}
