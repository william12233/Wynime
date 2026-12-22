package com.wynime.app.domain.mature

import kotlinx.atomicfu.atomic

/**
 * In-memory handoff of the last loaded mature subject detail, keyed by
 * pluginId + subjectId. The details page loads episodes first; the player
 * page must not depend on a second network fetch to show the episode list.
 * Process death simply misses the cache and falls back to refetching.
 */
object MatureDetailCache {
    private const val MAX_ENTRIES = 20

    private val entries = atomic<Map<MatureSubjectRef, MatureSubjectDetail>>(emptyMap())

    fun get(ref: MatureSubjectRef): MatureSubjectDetail? = entries.value[ref]

    fun put(detail: MatureSubjectDetail) {
        while (true) {
            val current = entries.value
            val merged = current + (detail.card.ref to detail)
            val next = if (merged.size <= MAX_ENTRIES) merged else merged.entries
                .drop(merged.size - MAX_ENTRIES)
                .associate { it.key to it.value }
            if (entries.compareAndSet(current, next)) return
        }
    }
}
