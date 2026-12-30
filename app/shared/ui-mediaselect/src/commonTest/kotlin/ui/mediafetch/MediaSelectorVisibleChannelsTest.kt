package com.wynime.app.ui.mediafetch

import com.wynime.app.domain.media.playability.PlayabilityState
import com.wynime.app.domain.media.playability.PlayabilityFailureReason
import com.wynime.app.ui.mediaselect.selector.WebSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.wynime.app.domain.media.TestMediaList
import com.wynime.app.domain.media.selector.MatchMetadata
import com.wynime.app.domain.media.selector.MaybeExcludedMedia
import com.wynime.app.domain.media.selector.MediaExclusionReason
import com.wynime.app.domain.media.selector.TestMatchMetadata
import com.wynime.app.domain.media.fetch.MediaSourceFetchState
import com.wynime.app.ui.mediaselect.selector.WebSourceChannel
import com.wynime.app.domain.mediasource.web.PageExpectation
import com.wynime.app.domain.mediasource.web.SolveRequest
import com.wynime.app.domain.mediasource.web.WebCaptchaKind
import com.wynime.source.plugin.api.SourceDiagnostics
import com.wynime.source.plugin.api.SourceResultStatus

class MediaSelectorVisibleChannelsTest {
    @Test
    fun detailsHideFailedMediaAndRestoreAfterRetry() {
        val failed = MaybeExcludedMedia.Included(TestMediaList[0], TestMatchMetadata)
        val other = MaybeExcludedMedia.Included(TestMediaList[1], TestMatchMetadata)
        val candidates = listOf(failed, other)
        val states = mapOf(TestMediaList[0].mediaId to PlayabilityState.Failed(PlayabilityFailureReason.SegmentDead))
        assertEquals(listOf<MaybeExcludedMedia>(other), candidates.withoutFailedMedia(states))
        assertTrue(listOf(failed).withoutFailedMedia(states).isEmpty())
        assertEquals(candidates, candidates.withoutFailedMedia(emptyMap()))
    }

    @Test
    fun simpleModeFiltersLiveFailuresAndNoMatchWithoutLosingOrder() {
        val panel = PanelSources()
        val one = WebSourceChannel("one", TestMediaList.first(), PlayabilityState.Checking)
        val two = WebSourceChannel("two", TestMediaList[1], PlayabilityState.Unknown(PlayabilityFailureReason.Timeout))
        val source = WebSource("a", "a", "", "A", listOf(one, two), false, false, false)
        val failed = PlayabilityState.Failed(PlayabilityFailureReason.SegmentDead)
        val states = mutableMapOf<String, PlayabilityState>()
        fun visible() = simpleWebSources(panel.update(listOf(source), states), states)
        assertEquals(listOf(source), visible())
        states[one.original.mediaId] = failed
        assertEquals(listOf(two), visible().single().channels)
        states[two.original.mediaId] = failed
        assertTrue(visible().isEmpty())
        states.clear()
        assertEquals(listOf(source), visible())
        val noMatch = source.copy(channels = emptyList(), isNoMatch = true, isError = true)
        assertTrue(simpleWebSources(panel.update(listOf(noMatch)), states).isEmpty())
        val loading = source.copy(channels = emptyList(), isLoading = true)
        assertEquals(listOf(loading), simpleWebSources(listOf(loading), states))
    }

    @Test
    fun openPanelKeepsOriginalAndTracksItsOwnStatus() {
        val panel = PanelSources()
        val line = WebSourceChannel("one", TestMediaList.first())
        val source = WebSource("a", "a", "", "A", listOf(line), false, false, false)
        panel.update(listOf(source))
        val replacement = line.copy(original = TestMediaList[1], playability = PlayabilityState.Checking)
        val failed = PlayabilityState.Failed(PlayabilityFailureReason.SegmentDead)
        val updated = panel.update(
            listOf(source.copy(channels = listOf(replacement))),
            mapOf(line.original.mediaId to failed),
        )
        assertEquals(line.copy(playability = failed), updated.single().channels.single())
    }

    @Test
    fun openPanelRetainsSourcesAndLinesAcrossCompletionAndQueryChanges() {
        val panel = PanelSources()
        val line = WebSourceChannel("one", TestMediaList.first())
        val other = WebSourceChannel("two", TestMediaList[1])
        val first = WebSource("a", "a", "", "A", listOf(line), false, false, false)
        val second = first.copy(instanceId = "b", channels = emptyList(), isLoading = true)
        panel.update(listOf(first, second))
        assertEquals(listOf(first, second), panel.update(emptyList()))
        val result = panel.update(listOf(
            second.copy(isLoading = false, isError = true),
            first.copy(channels = listOf(other, line)),
            first.copy(instanceId = "c"),
        ))
        assertEquals(listOf("a", "b", "c"), result.map { it.instanceId })
        assertEquals(listOf(line, other), result.first().channels)
        assertTrue(result[1].isError)
    }

    @Test
    fun `simple mode excludes other season candidates from source channels`() {
        val candidates = listOf(
            MaybeExcludedMedia.Included(TestMediaList[0], TestMatchMetadata),
            MaybeExcludedMedia.Excluded(
                original = TestMediaList[2],
                exclusionReason = MediaExclusionReason.FromSeriesSeason,
            ),
        )

        assertEquals(
            listOf(TestMediaList[0]),
            visibleSourceMedia(candidates, TestMediaList[0].mediaSourceId),
        )
    }

    @Test
    fun `simple mode keeps every current season channel`() {
        val secondChannel = TestMediaList[0].copy(
            mediaId = "${TestMediaList[0].mediaId}-second",
            properties = TestMediaList[0].properties.copy(alliance = "第二線路"),
        )
        val candidates = listOf(
            MaybeExcludedMedia.Included(TestMediaList[0], TestMatchMetadata),
            MaybeExcludedMedia.Included(
                secondChannel,
                TestMatchMetadata.copy(
                    subjectMatchKind = MatchMetadata.SubjectMatchKind.EXACT,
                ),
            ),
        )

        assertEquals(
            listOf(TestMediaList[0], secondChannel),
            visibleSourceMedia(candidates, TestMediaList[0].mediaSourceId),
        )
    }

    @Test
    fun `source result count uses distinct playback lines`() {
        val sameLine = TestMediaList[0].copy(mediaId = "${TestMediaList[0].mediaId}-episode-2")
        val secondLine = TestMediaList[0].copy(
            mediaId = "${TestMediaList[0].mediaId}-second-line",
            properties = TestMediaList[0].properties.copy(alliance = "第二線路"),
        )

        assertEquals(2, listOf(TestMediaList[0], sameLine, secondLine).countPlaybackLines())
    }

    @Test
    fun `simple mode keeps verification and loading states without channels`() {
        val channels = emptyList<WebSourceChannel>()

        assertTrue(
            shouldShowSimpleWebSource(
                MediaSourceFetchState.CaptchaRequired(
                    request = SolveRequest(
                        mediaSourceId = "source",
                        pageUrl = "https://example.com/search",
                        kind = WebCaptchaKind.Cloudflare,
                        expectation = PageExpectation.AnyContent,
                    ),
                    id = 1,
                ),
                channels,
            ),
        )
        assertTrue(shouldShowSimpleWebSource(MediaSourceFetchState.Working, channels))
        assertTrue(shouldShowSimpleWebSource(MediaSourceFetchState.Idle, channels))
    }

    @Test
    fun `simple mode shows source failures even without channels`() {
        val channels = emptyList<WebSourceChannel>()

        assertFalse(shouldShowSimpleWebSource(MediaSourceFetchState.Succeed(1), channels))
        assertFalse(shouldShowSimpleWebSource(MediaSourceFetchState.Disabled, channels))
        assertTrue(
            shouldShowSimpleWebSource(
                MediaSourceFetchState.NoMatch(
                    SourceDiagnostics(
                        traceId = "trace",
                        provider = "source",
                        entryPoint = "search",
                        responseCategory = SourceResultStatus.SUBJECT_NO_MATCH,
                    ),
                    1,
                ),
                channels,
            ),
        )
        assertTrue(shouldShowSimpleWebSource(MediaSourceFetchState.Failed(IllegalStateException(), 1), channels))
        assertTrue(shouldShowSimpleWebSource(MediaSourceFetchState.Abandoned(IllegalStateException(), 1), channels))
        assertTrue(shouldShowSimpleWebSource(MediaSourceFetchState.RateLimited(123L, 1), channels))
        assertTrue(
            shouldShowSimpleWebSource(
                MediaSourceFetchState.Failed(IllegalStateException(), 1),
                listOf(WebSourceChannel("可用線路", TestMediaList.first())),
            ),
        )
    }
}
