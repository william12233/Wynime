package com.wynime.app.ui.mature

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.navigation.MatureMainPage
import com.wynime.app.ui.foundation.animation.ProvideWynimeMotionCompositionLocals
import com.wynime.app.ui.framework.assertScreenshot
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MatureMainContentTest {
    @Test
    fun `home shows empty state without source plugin`() = runWynimeComposeUiTest {
        setContent {
            MaterialTheme {
                ProvideWynimeMotionCompositionLocals {
                    Box(Modifier.size(400.dp, 800.dp).testTag("mature_root")) {
                        MatureMainContent(
                            state = MatureMainUiState(isLoading = false, hasSource = false),
                            page = MatureMainPage.Home,
                            onNavigateToPage = {},
                            onNavigateToSearch = {},
                            onNavigateToSettings = {},
                            onClickSubject = {},
                            onSelectCategory = {},
                            cacheContent = {},
                            navigationLayoutType = NavigationSuiteType.NavigationBar,
                        )
                    }
                }
            }
        }
        onNodeWithTag("mature_home_empty").assertIsDisplayed()
        onNodeWithTag("mature_root").assertScreenshot("/screenshots/mature-main/home-empty.png")
    }

    @Test
    fun `bottom bar switches pages and favorites grid shows cards`() = runWynimeComposeUiTest {
        var page by mutableStateOf(MatureMainPage.Home)
        val favorites = listOf(
            MatureSubjectCard(
                ref = MatureSubjectRef("plugin-a", "subject-1"),
                title = "作品一",
                episodeText = "全 12 集",
            ),
            MatureSubjectCard(
                ref = MatureSubjectRef("plugin-a", "subject-2"),
                title = "作品二",
                episodeText = "更新至第 5 集",
                progress = 0.4f,
            ),
        )
        setContent {
            MaterialTheme {
                ProvideWynimeMotionCompositionLocals {
                    Box(Modifier.size(400.dp, 800.dp)) {
                        MatureMainContent(
                            state = MatureMainUiState(
                                isLoading = false,
                                hasSource = true,
                                favorites = favorites,
                            ),
                            page = page,
                            onNavigateToPage = { page = it },
                            onNavigateToSearch = {},
                            onNavigateToSettings = {},
                            onClickSubject = {},
                            onSelectCategory = {},
                            cacheContent = {},
                            navigationLayoutType = NavigationSuiteType.NavigationBar,
                        )
                    }
                }
            }
        }
        onNodeWithText("收藏").performClick()
        waitForIdle()
        assertEquals(MatureMainPage.Favorites, page)
        onNodeWithTag("mature_favorites_grid").assertIsDisplayed()
        onNodeWithText("作品一").assertIsDisplayed()
        onNodeWithText("作品二").assertIsDisplayed()
    }
}
