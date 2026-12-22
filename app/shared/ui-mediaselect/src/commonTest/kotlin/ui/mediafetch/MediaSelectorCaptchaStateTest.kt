package com.wynime.app.ui.mediafetch

import com.wynime.app.domain.media.selector.MediaSelector
import com.wynime.app.domain.media.playability.PlayabilityState
import kotlinx.coroutines.flow.StateFlow
import com.wynime.app.domain.episode.EpisodeMediaSelectionSession
import com.wynime.app.domain.episode.ManualSelectionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.models.preference.MediaPreference
import com.wynime.app.data.models.preference.MediaSelectorSettings
import com.wynime.app.data.models.subject.SubjectInfo
import com.wynime.app.domain.media.TestMediaList
import com.wynime.app.domain.media.fetch.MediaSourceFetchResult
import com.wynime.app.domain.media.fetch.MediaSourceFetchState
import com.wynime.app.domain.media.selector.DefaultMediaSelector
import com.wynime.app.domain.media.selector.MediaSelectorContext
import com.wynime.app.domain.mediasource.web.PageExpectation
import com.wynime.app.domain.mediasource.web.SolveRequest
import com.wynime.app.domain.mediasource.web.WebCaptchaKind
import com.wynime.app.domain.mediasource.web.captcha.createTestWebSessionManager
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.EpisodeType
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.source.MediaSourceInfo
import com.wynime.datasources.api.source.MediaSourceKind
import com.wynime.utils.platform.annotations.TestOnly
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(TestOnly::class)
class MediaSelectorCaptchaStateTest {
    private fun solveRequest(kind: WebCaptchaKind) = SolveRequest(
        mediaSourceId = "source-1",
        pageUrl = "https://example.com/search",
        kind = kind,
        expectation = PageExpectation.AnyContent,
    )

    @Test
    fun `both selector modes expose ready media before a slow source emits any results`() = runTest {
        val media = TestMediaList.first()
        val ready = FakeMediaSourceFetchResult(
            instanceId = media.mediaSourceId,
            initialState = MediaSourceFetchState.Succeed(1),
            initialResults = listOf(media),
        )
        val loading = FakeMediaSourceFetchResult("slow-source", initialState = MediaSourceFetchState.Working)
        val slow = object : MediaSourceFetchResult by loading {
            override val results = flow<List<Media>> { awaitCancellation() }
        }
        val selector = createSelectorFixture(
            sourceResults = listOf(ready, slow),
            backgroundScope = backgroundScope,
            mediaList = listOf(media),
            context = MediaSelectorContext.EmptyForPreview.copy(
                subjectInfo = SubjectInfo.Empty.copy(subjectId = 1, nameCn = "孤独摇滚"),
                episodeInfo = EpisodeInfo(1, EpisodeType.MainStory, sort = EpisodeSort(1)),
            ),
        )
        val presentation = selector.presentationFlow.first { it.preferredCandidates.contains(media) }
        assertEquals(media, presentation.webSources.first { it.instanceId == ready.instanceId }.channels.single().original)
        assertTrue(presentation.groupedMediaListIncluded.isNotEmpty())
        assertTrue(selector.sourceResultsPresentationFlow.first { !it.isPlaceholder }.webSources.any { it.isWorking })
        assertEquals(ManualSelectionResult.Selected, selector.play(media))
        assertEquals(media, selector.presentationFlow.first { it.selected == media }.selected)
    }

    @Test
    fun `captcha state is exposed to simple mode presentation`() = runTest {
        val request = solveRequest(WebCaptchaKind.Cloudflare)
        val stateScope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob())
        val state = createSelectorFixture(
            sourceResults = listOf(
                FakeMediaSourceFetchResult(
                    initialState = MediaSourceFetchState.CaptchaRequired(request, id = 1),
                ),
            ),
            backgroundScope = stateScope,
        )
        try {
            val presentation = state.presentationFlow.first { !it.isPlaceholder }
            val source = presentation.webSources.single()

            assertEquals(request, source.captchaRequest)
            assertEquals(WebCaptchaKind.Cloudflare, source.captchaKind)
            assertTrue(source.isCaptchaRequired)
            assertFalse(source.isError)
        } finally {
            stateScope.cancel()
        }
    }

    @Test
    fun `rate limited source without channels shows status in simple mode`() = runTest {
        val stateScope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob())
        val state = createSelectorFixture(
            sourceResults = listOf(
                FakeMediaSourceFetchResult(
                    initialState = MediaSourceFetchState.RateLimited(retryAt = 4_000_000_000_000, id = 1),
                ),
            ),
            backgroundScope = stateScope,
        )
        try {
            val presentation = state.presentationFlow.first { !it.isPlaceholder }
            assertTrue(presentation.webSources.single().isRateLimited)
        } finally {
            stateScope.cancel()
        }
    }

    @Test
    fun `failed source without channels remains retryable in simple mode`() = runTest {
        val stateScope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob())
        val state = createSelectorFixture(
            sourceResults = listOf(
                FakeMediaSourceFetchResult(
                    initialState = MediaSourceFetchState.Failed(IllegalStateException("offline"), id = 1),
                ),
            ),
            backgroundScope = stateScope,
        )
        try {
            val presentation = state.presentationFlow.first { !it.isPlaceholder }
            assertTrue(presentation.webSources.single().isError)
        } finally {
            stateScope.cancel()
        }
    }

    @Test
    fun `detailed mode presentation keeps captcha action separate from failure`() {
        val request = solveRequest(WebCaptchaKind.Image)

        val presentation = MediaSourceResultPresentation(
            instanceId = "source-1",
            mediaSourceId = "source-1",
            state = MediaSourceFetchState.CaptchaRequired(request, id = 2),
            info = MediaSourceInfo(displayName = "source-1"),
            kind = MediaSourceKind.WEB,
            totalCount = 0,
            isPreferred = false,
        )

        assertTrue(presentation.isCaptchaRequired)
        assertFalse(presentation.isFailedOrAbandoned)
        assertEquals(WebCaptchaKind.Image, presentation.captchaKind)
        assertIs<SolveRequest>(presentation.captchaRequest)
    }

    @Test
    fun `detailed mode presentation exposes rate limited state`() {
        val presentation = MediaSourceResultPresentation(
            instanceId = "source-1",
            mediaSourceId = "source-1",
            state = MediaSourceFetchState.RateLimited(retryAt = 123L, id = 2),
            info = MediaSourceInfo(displayName = "source-1"),
            kind = MediaSourceKind.WEB,
            totalCount = 0,
            isPreferred = false,
        )

        assertTrue(presentation.isRateLimited)
        assertFalse(presentation.isCaptchaRequired)
        assertFalse(presentation.isFailedOrAbandoned)
        assertEquals(123L, presentation.rateLimitedUntilMillis)
    }

}

@OptIn(TestOnly::class)
internal fun createSelectorFixture(
    sourceResults: List<MediaSourceFetchResult>,
    backgroundScope: CoroutineScope,
    mediaList: List<Media> = emptyList(),
    context: MediaSelectorContext = MediaSelectorContext.EmptyForPreview,
    verifierStates: StateFlow<Map<String, PlayabilityState>>? = null,
): MediaSelectorState {
    val selector = DefaultMediaSelector(
        playback = EpisodeMediaSelectionSession(backgroundScope),
        mediaSelectorContextNotCached = flowOf(context),
        mediaListNotCached = MutableStateFlow(mediaList),
        savedUserPreference = flowOf(MediaPreference.Empty),
        savedDefaultPreference = flowOf(MediaPreference.Empty),
        mediaSelectorSettings = flowOf(MediaSelectorSettings.Default),
    )
    return MediaSelectorState(
        mediaSelector = if (verifierStates == null) selector else object : MediaSelector by selector {
            override val playability = requireNotNull(verifierStates)
            override val playabilityEnabled = true
        },
        mediaSourceFetchResults = flowOf(sourceResults),
        mediaSourceInfoProvider = createTestMediaSourceInfoProvider(),
        preferredWebMediaSource = flowOf(null),
        backgroundScope = backgroundScope,
        webSessionManager = createTestWebSessionManager(backgroundScope),
    )
}

internal class FakeMediaSourceFetchResult(
    override val instanceId: String = "source-1",
    override val mediaSourceId: String = instanceId,
    override val sourceInfo: MediaSourceInfo = MediaSourceInfo(displayName = instanceId),
    override val kind: MediaSourceKind = MediaSourceKind.WEB,
    initialState: MediaSourceFetchState,
    initialResults: List<Media> = emptyList(),
) : MediaSourceFetchResult {
    override val state = MutableStateFlow(initialState)
    override val results: Flow<List<Media>> = MutableStateFlow(initialResults)

    override fun restart() {
        state.value = MediaSourceFetchState.Working
    }

    override fun enable() {
        if (state.value is MediaSourceFetchState.Disabled) {
            state.value = MediaSourceFetchState.Idle
        }
    }
}
