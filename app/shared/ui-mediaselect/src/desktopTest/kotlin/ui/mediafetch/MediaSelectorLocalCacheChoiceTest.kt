package com.wynime.app.ui.mediafetch

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.models.preference.MediaPreference
import com.wynime.app.data.models.preference.MediaSelectorSettings
import com.wynime.app.data.models.subject.SubjectInfo
import com.wynime.app.domain.media.TestMediaList
import com.wynime.app.domain.media.fetch.MediaSourceFetchState
import com.wynime.app.domain.media.selector.DefaultMediaSelector
import com.wynime.app.domain.media.selector.MediaSelectorContext
import com.wynime.app.domain.mediasource.web.captcha.createTestWebSessionManager
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.EpisodeType
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.source.MediaSourceInfo
import com.wynime.datasources.api.source.MediaSourceKind
import com.wynime.utils.platform.annotations.TestOnly
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, TestOnly::class)
class MediaSelectorLocalCacheChoiceTest {
    @Test
    fun `local cache remains selectable until online query is requested`() = runWynimeComposeUiTest {
        var selectedCacheId: String? = null
        var queriedOnlineSources = false

        setContent {
            var onlineQueryEnabled by remember { mutableStateOf(false) }
            MediaSelectorView(
                state = null,
                fetchRequest = null,
                onFetchRequestChange = {},
                onRestartSource = {},
                localCacheOptions = listOf(
                    MediaSelectorLocalCacheOption(
                        id = "cache-9",
                        title = "Series episode 9",
                        description = "Group · 1080P",
                    ),
                ),
                selectedLocalCacheId = "cache-9",
                onlineQueryEnabled = onlineQueryEnabled,
                onSelectLocalCache = { selectedCacheId = it },
                onQueryOnlineSources = {
                    queriedOnlineSources = true
                    onlineQueryEnabled = true
                },
            )
        }

        onNodeWithTag("media-selector-local-cache-cache-9").assertExists()
        onNodeWithText("source1").assertDoesNotExist()
        onNodeWithText("source4").assertDoesNotExist()
        onNodeWithTag("media-selector-query-online").performClick()
        assertTrue(queriedOnlineSources)
        onNodeWithTag("media-selector-local-cache-cache-9").assertExists()

        onNodeWithTag("media-selector-local-cache-cache-9").performClick()
        assertEquals("cache-9", selectedCacheId)
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `first returned line is clickable in both modes while another source is pending`() = runWynimeComposeUiTest {
        val media = TestMediaList.first()
        val ready = FakeMediaSourceFetchResult(
            instanceId = media.mediaSourceId,
            sourceInfo = MediaSourceInfo("Ready source"),
            kind = MediaSourceKind.WEB,
            initialState = MediaSourceFetchState.Succeed(1),
            initialResults = listOf(media),
        )
        val slow = FakeMediaSourceFetchResult(
            instanceId = "slow-source",
            sourceInfo = MediaSourceInfo("Still searching"),
            kind = MediaSourceKind.WEB,
            initialState = MediaSourceFetchState.Working,
        )
        val selections = mutableListOf<Media>()
        setContent {
            ProvideCompositionLocalsForPreview {
                val scope = rememberCoroutineScope()
                val state = remember {
                    MediaSelectorState(
                        mediaSelector = DefaultMediaSelector(
                            mediaSelectorContextNotCached = flowOf(
                                MediaSelectorContext.EmptyForPreview.copy(
                                    subjectInfo = SubjectInfo.Empty.copy(subjectId = 1, nameCn = "孤独摇滚"),
                                    episodeInfo = EpisodeInfo(1, EpisodeType.MainStory, sort = EpisodeSort(1)),
                                ),
                            ),
                            mediaListNotCached = flow {
                                emit(listOf(media))
                                awaitCancellation()
                            },
                            savedUserPreference = flowOf(MediaPreference.Empty),
                            savedDefaultPreference = flowOf(MediaPreference.Empty),
                            mediaSelectorSettings = flowOf(MediaSelectorSettings.AllVisible),
                        ),
                        mediaSourceFetchResults = flowOf(listOf(ready, slow)),
                        mediaSourceInfoProvider = createTestMediaSourceInfoProvider(),
                        preferredWebMediaSource = flowOf(null),
                        backgroundScope = scope,
                        webSessionManager = createTestWebSessionManager(scope),
                    )
                }
                MediaSelectorView(
                    state = state,
                    fetchRequest = null,
                    onFetchRequestChange = {},
                    onRestartSource = {},
                    onClickItem = { selections += it },
                )
            }
        }

        onNodeWithText("Still searching").assertExists()
        onNodeWithText(media.properties.alliance).performClick()
        onNodeWithText("Detailed mode").performClick()
        onNodeWithText(media.originalTitle).performClick()
        assertEquals(listOf<Media>(media, media), selections)
    }

}
