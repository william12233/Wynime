package com.wynime.app.domain.episode

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import com.wynime.app.domain.media.TestMediaList
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.MediaCacheMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpisodeMediaSelectionSessionTest {
    private val first = TestMediaList[0]
    private val second = TestMediaList[1]
    private val cache = MediaCacheMetadata(
        subjectId = "1", episodeId = "1", subjectNames = listOf("Example"),
        episodeSort = EpisodeSort(1), episodeName = "Episode one",
    )

    @Test
    fun slowAndFailedWritesCannotBlockOrRollbackLaterCommands() = runTest {
        val selection = EpisodeMediaSelectionSession(backgroundScope)
        val gate = CompletableDeferred<Unit>()
        val saved = mutableListOf<String>()
        assertEquals(ManualSelectionResult.Selected, selection.choose(first) {
            gate.await()
            error("storage failure")
        })
        runCurrent()
        assertEquals(ManualSelectionResult.Selected, selection.choose(second) { saved.add(second.mediaId) })
        assertEquals(second, selection.choice.value.target?.media)
        assertTrue(saved.isEmpty())
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(second.mediaId), saved)
        assertEquals(second, selection.choice.value.target?.media)
    }

    @Test
    fun localOnlineAndLocalAgainUseOneTargetAndIgnoreLateAutomaticSelection() = runTest {
        val selection = EpisodeMediaSelectionSession(backgroundScope)
        selection.local(first, cache, "cache", userInitiated = false)
        assertEquals("cache", selection.choice.value.target?.cacheId)
        assertFalse(selection.automatic(second, first))
        assertEquals(ManualSelectionResult.Selected, selection.choose(second) {})
        assertNull(selection.choice.value.target?.cacheId)
        assertEquals(second, selection.choice.value.target?.media)
        selection.local(first, cache, "cache", userInitiated = false)
        assertEquals(second, selection.choice.value.target?.media)
        assertEquals(
            ManualSelectionResult.MediaUnavailable,
            selection.local(first, cache, "deleted", userInitiated = true, deleted = true),
        )
        assertEquals(second, selection.choice.value.target?.media)
        assertEquals(ManualSelectionResult.Selected, selection.local(first, cache, "cache", userInitiated = true))
        assertEquals("cache", selection.choice.value.target?.cacheId)
        assertFalse(selection.automatic(second, first))
    }

    @Test
    fun confirmingAutomaticChoiceLocksItWithoutReloadingAndExpiresOnSwitch() = runTest {
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job())
        val selection = EpisodeMediaSelectionSession(scope)
        assertTrue(selection.automatic(first, null))
        assertEquals(ManualSelectionResult.AlreadySelected, selection.choose(first) { error("duplicate") })
        assertFalse(selection.automatic(second, first))
        scope.cancel()
        assertEquals(ManualSelectionResult.EpisodeChanged, selection.choose(second) {})
        assertFalse(selection.automatic(second, first))
        val next = EpisodeMediaSelectionSession(backgroundScope)
        assertTrue(next.automatic(second, null))
        assertFalse(next.choice.value.manual)
    }
}
