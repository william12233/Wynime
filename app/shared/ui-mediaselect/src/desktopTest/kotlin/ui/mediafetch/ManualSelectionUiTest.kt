package com.wynime.app.ui.mediafetch

import androidx.compose.runtime.CompositionLocalProvider
import com.wynime.app.ui.foundation.LocalPlatform
import com.wynime.utils.platform.Platform
import com.wynime.utils.platform.Arch
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import com.wynime.datasources.api.Media
import com.wynime.utils.platform.annotations.TestOnly
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class, TestOnly::class)
class ManualSelectionUiTest {
    @Test
    fun partialResultsDismissImmediately() = click(detailed = false, download = false)

    @Test
    fun detailedSourcePlaysBestCandidate() = click(detailed = true, download = false)

    @Test
    fun downloadOnlyReturnsTheCandidate() = click(detailed = true, download = true)

    private fun click(detailed: Boolean, download: Boolean) = runWynimeComposeUiTest {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val media = TestMediaList.first()
        val ready = FakeMediaSourceFetchResult(
            media.mediaSourceId, initialState = MediaSourceFetchState.Succeed(1), initialResults = listOf(media),
        )
        val slow = FakeMediaSourceFetchResult("slow", initialState = MediaSourceFetchState.Working)
        val state = createSelectorFixture(
            listOf(ready, slow), scope, listOf(media),
            MediaSelectorContext.EmptyForPreview.copy(
                subjectInfo = SubjectInfo.Empty.copy(subjectId = 1, nameCn = "孤独摇滚"),
                episodeInfo = EpisodeInfo(1, EpisodeType.MainStory, sort = EpisodeSort(1)),
            ),
        )
        var dismissed = 0
        var picked: Media? = null
        try {
            setContent {
                CompositionLocalProvider(LocalPlatform provides Platform.Windows(Arch.X86_64)) {
                    ProvideCompositionLocalsForPreview {
                        MediaSelectorView(
                            state, null, {}, { error("unexpected retry") },
                            intent = if (download) MediaSelectionIntent.Download { picked = it }
                            else MediaSelectionIntent.Playback({ dismissed++ }, { error("unexpected refresh") }),
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5000) {
                state.presentationFlow.value.webSources.any { it.channels.isNotEmpty() } &&
                    state.sourceResultsPresentationFlow.value.anyLoading
            }
            waitForIdle()
            val tag = if (detailed) {
                onNodeWithTag("media-selector-detailed").performClick()
                "source-${ready.instanceId}"
            } else {
                "line-${ready.instanceId}-${media.properties.alliance}"
            }
            onNodeWithTag(tag).performClick()
            assertEquals(MediaSourceFetchState.Working, slow.state.value)
            if (download) {
                assertEquals(media, picked)
                assertEquals(0, dismissed)
                assertNull(state.presentationFlow.value.selected)
            } else {
                assertEquals(1, dismissed)
                waitUntil(timeoutMillis = 5000) { state.presentationFlow.value.selected == media }
                onNodeWithTag(tag).performClick()
                assertEquals(2, dismissed)
            }
        } finally {
            scope.cancel()
        }
    }
}
