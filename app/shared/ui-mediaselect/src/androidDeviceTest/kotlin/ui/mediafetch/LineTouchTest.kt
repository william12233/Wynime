package com.wynime.app.ui.mediafetch

import androidx.compose.ui.test.performTouchInput
import com.wynime.app.domain.media.playability.PlayabilityState
import com.wynime.app.domain.media.playability.PlayabilityFailureReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.models.subject.SubjectInfo
import com.wynime.app.domain.media.TestMediaList
import com.wynime.app.domain.media.fetch.MediaSourceFetchState
import com.wynime.app.domain.media.selector.MediaSelectorContext
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.EpisodeType
import com.wynime.utils.platform.annotations.TestOnly
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, TestOnly::class)
class LineTouchTest {
    @Test
    fun switchWhileVerifierEmits() = runWynimeComposeUiTest {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val media = TestMediaList.first()
        val other = media.copy(mediaId = "second.1", mediaSourceId = "second")
        val candidates = listOf(media, other)
        val results = candidates.map {
            FakeMediaSourceFetchResult(it.mediaSourceId, initialState = MediaSourceFetchState.Succeed(1), initialResults = listOf(it))
        }
        val slow = FakeMediaSourceFetchResult("slow", initialState = MediaSourceFetchState.Working)
        val states = MutableStateFlow<Map<String, PlayabilityState>>(emptyMap())
        val state = createSelectorFixture(
            results + slow, scope, candidates,
            MediaSelectorContext.EmptyForPreview.copy(
                subjectInfo = SubjectInfo.Empty.copy(subjectId = 1, nameCn = "孤独摇滚"),
                episodeInfo = EpisodeInfo(1, EpisodeType.MainStory, sort = EpisodeSort(1)),
            ),
            verifierStates = states,
        )
        var dismissed = 0
        try {
            scope.launch {
                var tick = 0
                while (isActive) {
                    states.value = candidates.associate { candidate ->
                        candidate.mediaId to if ((tick / 15) % 2 == 0) PlayabilityState.Checking
                        else PlayabilityState.Unknown(PlayabilityFailureReason.Timeout)
                    } + ("tick-$tick" to PlayabilityState.Checking)
                    tick++
                    delay(20)
                }
            }
            setContent {
                ProvideCompositionLocalsForPreview {
                    MediaSelectorView(
                        state, null, {}, { error("unexpected retry") },
                        intent = MediaSelectionIntent.Playback({ dismissed++ }, { error("unexpected refresh") }),
                    )
                }
            }
            waitUntil(timeoutMillis = 5000) {
                state.presentationFlow.value.webSources.count { it.channels.isNotEmpty() } == 2
            }
            candidates.forEachIndexed { index, candidate ->
                val chip = onNodeWithTag("line-${candidate.mediaSourceId}-${candidate.properties.alliance}")
                val before = chip.fetchSemanticsNode().boundsInRoot
                val snapshot = state.presentationFlow.value.playability[candidate.mediaId]
                chip.performTouchInput { down(center) }
                waitUntil(timeoutMillis = 3000) { state.presentationFlow.value.playability[candidate.mediaId] != snapshot }
                assertEquals(before, chip.fetchSemanticsNode().boundsInRoot)
                chip.performTouchInput { up() }
                runOnIdle {
                    assertEquals(candidate.mediaId, state.selected.value?.mediaId)
                    assertEquals(index + 1, dismissed)
                }
                slow.state.value = MediaSourceFetchState.Succeed(0)
            }
        } finally {
            scope.cancel()
        }
    }
}
