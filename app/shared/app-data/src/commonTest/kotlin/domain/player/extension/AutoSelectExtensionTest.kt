@file:OptIn(UnsafeEpisodeSessionApi::class)

package com.wynime.app.domain.player.extension

import com.wynime.datasources.api.MediaCacheMetadata
import com.wynime.datasources.api.EpisodeSort
import com.wynime.app.domain.episode.ManualSelectionResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import com.wynime.app.data.models.preference.MediaPreference
import com.wynime.app.data.models.preference.MediaSelectorSettings
import com.wynime.app.domain.episode.EpisodeFetchSelectPlayState
import com.wynime.app.domain.episode.EpisodePlayerTestSuite
import com.wynime.app.domain.episode.UnsafeEpisodeSessionApi
import com.wynime.app.domain.episode.mediaFetchSessionFlow
import com.wynime.app.domain.episode.mediaSelectorFlow
import com.wynime.app.domain.media.resolver.MediaResolver
import com.wynime.app.domain.media.resolver.TestUniversalMediaResolver
import com.wynime.app.domain.media.selector.MediaSelectorAutoSelectUseCase
import com.wynime.app.domain.media.selector.MediaSelectorAutoSelectUseCaseImpl
import com.wynime.app.domain.media.selector.MediaSelectorSourceTiers
import com.wynime.app.domain.mediasource.GetMediaSelectorSourceTiersUseCase
import com.wynime.app.domain.mediasource.GetPreferredWebMediaSourceUseCase
import com.wynime.app.domain.settings.GetMediaSelectorSettingsFlowUseCase
import com.wynime.datasources.api.DefaultMedia
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.source.MediaSourceKind
import com.wynime.utils.coroutines.childScope
import org.openani.mediamp.source.UriMediaData
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoSelectExtensionTest : AbstractPlayerExtensionTest() {
    private val defaultSettings = MediaSelectorSettings.AllVisible.copy(
        preferKind = null,
        autoEnableLastSelected = false,
        fastSelectWebKind = false,
    )

    private val mediaSelectorSettings = MutableStateFlow(
        defaultSettings,
    )
    val preferredWebMediaSource = MutableStateFlow<String?>(null)

    data class Context(
        val scope: CoroutineScope,
        val suite: EpisodePlayerTestSuite,
        val state: EpisodeFetchSelectPlayState,
    )

    private fun TestScope.createCase(
        config: (scope: CoroutineScope, suite: EpisodePlayerTestSuite) -> Unit = { _, _ -> },
    ): Context {
        contract {
            callsInPlace(config, InvocationKind.EXACTLY_ONCE)
        }

        val testScope = this.childScope()
        val suite = EpisodePlayerTestSuite(this, testScope)
        suite.registerComponent<GetMediaSelectorSettingsFlowUseCase> {
            GetMediaSelectorSettingsFlowUseCase { mediaSelectorSettings }
        }
        suite.registerComponent<MediaSelectorAutoSelectUseCase> {
            MediaSelectorAutoSelectUseCaseImpl(koin)
        }
        suite.registerComponent<MediaResolver> {
            TestUniversalMediaResolver
        }
        suite.registerComponent<GetMediaSelectorSourceTiersUseCase> {
            GetMediaSelectorSourceTiersUseCase {
                flowOf(MediaSelectorSourceTiers.Empty)
            }
        }
        suite.registerComponent<GetPreferredWebMediaSourceUseCase> {
            GetPreferredWebMediaSourceUseCase { preferredWebMediaSource }
        }

        preferredWebMediaSource.value = null
        config(testScope, suite)

        val state = suite.createState(
            listOf(
                AutoSelectExtension,
            ),
        )
        state.onUIReady()
        advanceUntilIdle()
        return Context(testScope, suite, state)
    }

    @Test
    fun `auto select default`() = runTest {
        val web1: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            web1 = suite.mediaSelectorTestBuilder.delayedMediaSource("web1")
        }
        val (testScope, suite, state) = context

        initializeTest(suite)
        startMediaFetcher(state, testScope)

        val myMedia = suite.mediaSelectorTestBuilder.createMedia("web1")
        web1.complete(listOf(myMedia))
        advanceUntilIdle()

        state.assertSelected(myMedia, suite)

        testScope.cancel()
    }

    @Test
    fun `manual online query does not auto select over local playback`() = runTest {
        val web: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            web = suite.mediaSelectorTestBuilder.delayedMediaSource("web1", kind = MediaSourceKind.WEB)
        }
        val (testScope, suite, state) = context

        initializeTest(suite)
        state.enableMediaFetch(autoSelect = false)
        startMediaFetcher(state, testScope)

        val candidate = suite.mediaSelectorTestBuilder.createMedia("web1", kind = MediaSourceKind.WEB)
        web.complete(listOf(candidate))
        advanceUntilIdle()

        assertEquals(false, state.mediaAutoSelectInProgressFlow.value)
        assertNull(state.mediaSelectorFlow.filterNotNull().first()!!.selected.value)
        assertEquals(null, suite.player.mediaData.first())

        testScope.cancel()
    }

    @Test
    fun localPlaybackContinuesUntilFirstOnlineLineIsChosen() = runTest {
        val fast: CompletableDeferred<List<Media>>
        val slow: CompletableDeferred<List<Media>>
        val (scope, suite, state) = createCase { _, suite ->
            fast = suite.mediaSelectorTestBuilder.delayedMediaSource("ready")
            slow = suite.mediaSelectorTestBuilder.delayedMediaSource("pending")
        }
        try {
            state.disableMediaFetch()
            val selection = state.episodeSessionFlow.value.selection
            val local = suite.mediaSelectorTestBuilder.createMedia("local")
            val metadata = MediaCacheMetadata(
                subjectId = subjectId.toString(), episodeId = initialEpisodeId.toString(),
                subjectNames = listOf("Example"), episodeName = "First", episodeSort = EpisodeSort(1),
            )
            selection.local(local, metadata, "cache", userInitiated = true)
            advanceUntilIdle()
            val playing = suite.player.mediaData.first()
            assertIs<UriMediaData>(playing)
            state.enableMediaFetch(autoSelect = false)
            startMediaFetcher(state, scope)
            val online = suite.mediaSelectorTestBuilder.createMedia("ready")
            fast.complete(listOf(online))
            advanceUntilIdle()
            assertTrue(playing === suite.player.mediaData.first())
            assertFalse(slow.isCompleted)
            val selector = state.mediaSelectorFlow.filterNotNull().first()
            assertEquals(ManualSelectionResult.Selected, selector.play(online))
            assertNull(selection.choice.value.target?.cacheId)
            advanceUntilIdle()
            assertFalse(playing === suite.player.mediaData.first())
            state.assertSelected(online, suite)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a ready source can play while another source is still searching`() = runTest {
        val fast: CompletableDeferred<List<Media>>
        val slow: CompletableDeferred<List<Media>>
        val (testScope, suite, state) = createCase { _, suite ->
            fast = suite.mediaSelectorTestBuilder.delayedMediaSource("fast", kind = MediaSourceKind.WEB)
            slow = suite.mediaSelectorTestBuilder.delayedMediaSource("slow", kind = MediaSourceKind.WEB)
        }
        try {
            initializeTest(suite)
            startMediaFetcher(state, testScope)
            val ready = suite.mediaSelectorTestBuilder.createMedia("fast", kind = MediaSourceKind.WEB)
            val late = suite.mediaSelectorTestBuilder.createMedia("slow", kind = MediaSourceKind.WEB)
            fast.complete(listOf(ready))
            advanceUntilIdle()

            val fetch = state.mediaFetchSessionFlow.filterNotNull().first()
            assertFalse(fetch.hasCompleted.first().allCompleted())
            val selector = state.mediaSelectorFlow.filterNotNull().first()
            state.disableMediaFetch()
            state.enableMediaFetch(autoSelect = false)
            assertEquals(ManualSelectionResult.Selected, selector.play(ready))
            assertEquals(ready, selector.selected.value)
            assertEquals(ManualSelectionResult.AlreadySelected, selector.play(ready))
            assertNull(selector.selectAutomatically(late, expectedSelection = ready))
            assertTrue(selector === state.mediaSelectorFlow.filterNotNull().first())
            state.assertSelected(ready, suite)

            slow.complete(listOf(late))
            advanceUntilIdle()
            state.assertSelected(ready, suite)

            state.switchEpisode(initialEpisodeId + 1)
            state.enableMediaFetch()
            assertEquals(ManualSelectionResult.EpisodeChanged, selector.play(ready))
            assertNull(state.mediaSelectorFlow.filterNotNull().first().selected.value)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `auto select progress follows active source selection`() = runTest {
        val web: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            web = suite.mediaSelectorTestBuilder.delayedMediaSource("web1", kind = MediaSourceKind.WEB)
        }
        val (testScope, suite, state) = context

        initializeTest(suite)
        startMediaFetcher(state, testScope)
        advanceUntilIdle()

        assertTrue(state.mediaAutoSelectInProgressFlow.value)

        val candidate = suite.mediaSelectorTestBuilder.createMedia("web1", kind = MediaSourceKind.WEB)
        web.complete(listOf(candidate))
        advanceUntilIdle()

        assertEquals(false, state.mediaAutoSelectInProgressFlow.value)
        state.assertSelected(candidate, suite)
        testScope.cancel()
    }

    @Test
    fun `disabling media fetch clears auto select progress`() = runTest {
        val web: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            web = suite.mediaSelectorTestBuilder.delayedMediaSource("web1", kind = MediaSourceKind.WEB)
        }
        val (testScope, suite, state) = context

        initializeTest(suite)
        startMediaFetcher(state, testScope)
        advanceUntilIdle()
        assertTrue(state.mediaAutoSelectInProgressFlow.value)

        state.disableMediaFetch()
        advanceUntilIdle()

        assertFalse(state.mediaAutoSelectInProgressFlow.value)
        assertFalse(state.mediaAutoSelectEnabledFlow.value)
        assertEquals(null, suite.player.mediaData.first())
        testScope.cancel()
    }

    @Test
    fun `auto select cached - control group`() = runTest {
        val cached: CompletableDeferred<List<Media>>
        val web1: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            cached = suite.mediaSelectorTestBuilder.delayedMediaSource("cached")
            web1 = suite.mediaSelectorTestBuilder.delayedMediaSource("web1")
        }
        val (testScope, suite, state) = context

        initializeTest(suite, preference = MediaPreference.Any.copy(alliance = "alliance2"))
        startMediaFetcher(state, testScope)

        val cachedMedia = suite.mediaSelectorTestBuilder.createMedia(
            "cached",
            kind = MediaSourceKind.WEB,
            alliance = "alliance1",
        )
        val myMedia = suite.mediaSelectorTestBuilder.createMedia("web1", alliance = "alliance2")
        cached.complete(listOf(cachedMedia))
        web1.complete(listOf(myMedia))
        advanceUntilIdle()

        state.assertSelected(myMedia, suite)

        testScope.cancel()
    }

    @Test
    fun `auto select cached - test group`() = runTest {
        val cached: CompletableDeferred<List<Media>>
        val web1: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            cached = suite.mediaSelectorTestBuilder.delayedMediaSource("cached")
            web1 = suite.mediaSelectorTestBuilder.delayedMediaSource("web1")
        }
        val (testScope, suite, state) = context

        initializeTest(suite, preference = MediaPreference.Any.copy(alliance = "alliance2"))
        startMediaFetcher(state, testScope)

        val cachedMedia = suite.mediaSelectorTestBuilder.createMedia(
            "cached",
            kind = MediaSourceKind.LocalCache,
            alliance = "alliance1",
        )
        val myMedia = suite.mediaSelectorTestBuilder.createMedia("web1", alliance = "alliance2")
        cached.complete(listOf(cachedMedia))
        web1.complete(listOf(myMedia))
        advanceUntilIdle()

        state.assertSelected(cachedMedia, suite)

        testScope.cancel()
    }

    @Test
    fun `select preferred web source - control group`() = runTest {
        val web1: CompletableDeferred<List<Media>>
        val web2: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            web1 = suite.mediaSelectorTestBuilder.delayedMediaSource("web1", kind = MediaSourceKind.WEB)
            web2 = suite.mediaSelectorTestBuilder.delayedMediaSource("web2", kind = MediaSourceKind.WEB)
        }
        val (testScope, suite, state) = context

        initializeTest(suite)
        startMediaFetcher(state, testScope)

        val media1 = suite.mediaSelectorTestBuilder.createMedia("web1", kind = MediaSourceKind.WEB)
        val media2 = suite.mediaSelectorTestBuilder.createMedia("web2", kind = MediaSourceKind.WEB)
        web1.complete(listOf(media1))
        web2.complete(listOf(media2))
        advanceUntilIdle()

        state.assertSelected(media1, suite)

        testScope.cancel()
    }

    @Test
    fun `select preferred web source - test group`() = runTest {
        val web1: CompletableDeferred<List<Media>>
        val web2: CompletableDeferred<List<Media>>
        val context = createCase { _, suite ->
            web1 = suite.mediaSelectorTestBuilder.delayedMediaSource("web1", kind = MediaSourceKind.WEB)
            web2 = suite.mediaSelectorTestBuilder.delayedMediaSource("web2", kind = MediaSourceKind.WEB)
            preferredWebMediaSource.value = "web2"
        }
        val (testScope, suite, state) = context

        initializeTest(suite)
        startMediaFetcher(state, testScope)

        val media1 = suite.mediaSelectorTestBuilder.createMedia("web1", kind = MediaSourceKind.WEB)
        val media2 = suite.mediaSelectorTestBuilder.createMedia("web2", kind = MediaSourceKind.WEB)
        web1.complete(listOf(media1))
        web2.complete(listOf(media2))
        advanceUntilIdle()

        state.assertSelected(media2, suite)

        testScope.cancel()
    }

    private suspend fun EpisodeFetchSelectPlayState.assertSelected(
        expected: DefaultMedia?,
        suite: EpisodePlayerTestSuite
    ) {
        val mediaSelector = mediaSelectorFlow.first()!!
        assertEquals(expected, mediaSelector.selected.first())
        if (expected == null) {
            assertEquals(null, suite.player.mediaData.first())
        } else {
            assertIs<UriMediaData>(suite.player.mediaData.filterNotNull().first())
            assertEquals(0, suite.player.currentPositionMillis.value)
        }
    }

    private fun startMediaFetcher(
        state: EpisodeFetchSelectPlayState,
        testScope: CoroutineScope
    ) {

        state.mediaFetchSessionFlow.filterNotNull().flatMapLatest { it.cumulativeResults }.launchIn(testScope)
    }

    private suspend fun TestScope.initializeTest(
        suite: EpisodePlayerTestSuite,
        mediaSelectorSettings: MediaSelectorSettings =
            defaultSettings.copy(preferKind = null),
        preference: MediaPreference = MediaPreference.Any,
    ) {
        this@AutoSelectExtensionTest.mediaSelectorSettings.value = mediaSelectorSettings
        suite.mediaSelectorTestBuilder.savedUserPreference.value = preference

        advanceUntilIdle()
        assertEquals(null, suite.player.mediaData.first())
    }
}
