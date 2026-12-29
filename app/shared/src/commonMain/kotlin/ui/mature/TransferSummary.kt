package com.wynime.app.ui.mature

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Flow<List<T>>.activeTransfers(isActive: (T) -> Flow<Boolean>): Flow<List<T>> =
    flatMapLatest { entries ->
        if (entries.isEmpty()) return@flatMapLatest flowOf(emptyList<T>())
        // 尚未還原狀態的項目不能阻塞其他下載。
        combine(entries.map { isActive(it).onStart { emit(false) }.distinctUntilChanged() }) { active ->
            entries.filterIndexed { index, _ -> active[index] }
        }
    }.distinctUntilChanged()

internal data class TransferSummary(val count: Int, val percent: Int?)

internal fun summarizeTransfers(media: List<Float?>, sources: List<Float?>): TransferSummary {
    val active = media + sources
    val percent = if (active.isEmpty() || active.any { it == null }) null
    else (active.filterNotNull().average() * 100).toInt().coerceIn(0, 100)
    return TransferSummary(active.size, percent)
}
