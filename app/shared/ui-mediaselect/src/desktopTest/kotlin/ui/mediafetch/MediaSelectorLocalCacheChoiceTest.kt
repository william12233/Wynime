package com.wynime.app.ui.mediafetch

import androidx.compose.runtime.CompositionLocalProvider
import com.wynime.app.ui.foundation.LocalPlatform
import com.wynime.utils.platform.Platform
import com.wynime.utils.platform.Arch
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.utils.platform.annotations.TestOnly
import com.wynime.app.domain.episode.ManualSelectionResult
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, TestOnly::class)
class MediaSelectorLocalCacheChoiceTest {
    @Test
    fun `local cache remains selectable until online query is requested`() = runWynimeComposeUiTest {
        var selectedCacheId: String? = null
        var queriedOnlineSources = false
        var dismissed = false

        setContent {
            CompositionLocalProvider(LocalPlatform provides Platform.Windows(Arch.X86_64)) {
                ProvideCompositionLocalsForPreview {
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
                                play = { selectedCacheId = "cache-9"; ManualSelectionResult.Selected },
                                description = "Group · 1080P",
                            ),
                        ),
                        selectedLocalCacheId = "cache-9",
                        onlineQueryEnabled = onlineQueryEnabled,
                        intent = MediaSelectionIntent.Playback({ dismissed = true }, { error("unexpected refresh") }),
                        onQueryOnlineSources = {
                            queriedOnlineSources = true
                            onlineQueryEnabled = true
                        },
                    )
                }
            }
        }

        onNodeWithTag("media-selector-local-cache-cache-9").assertExists()
        onNodeWithText("source1").assertDoesNotExist()
        onNodeWithText("source4").assertDoesNotExist()
        onNodeWithTag("media-selector-query-online").performClick()
        assertTrue(queriedOnlineSources)
        onNodeWithTag("media-selector-local-cache-cache-9").assertExists()

        onNodeWithTag("media-selector-local-cache-cache-9").performClick()
        assertEquals("cache-9", selectedCacheId)
        assertTrue(dismissed)
    }
}
