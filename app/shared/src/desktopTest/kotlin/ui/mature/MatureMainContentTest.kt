package com.wynime.app.ui.mature

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import com.wynime.app.domain.mature.MatureEpisode
import androidx.compose.ui.unit.dp
import com.wynime.app.domain.mature.MatureFavoriteCategory
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureHomeSection
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.navigation.MainScreenPage
import com.wynime.app.ui.foundation.LocalPlatform
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.utils.platform.Arch
import com.wynime.utils.platform.Platform
import com.wynime.utils.platform.currentPlatform
import com.wynime.app.navigation.SettingsTab
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.mature_main_page_favorites
import com.wynime.app.ui.lang.mature_empty_no_source_description
import com.wynime.app.ui.lang.mature_empty_no_source_title
import com.wynime.app.ui.lang.mature_open_plugin_store
import org.jetbrains.compose.resources.stringResource
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs

@Composable
private fun TestTheme(content: @Composable () -> Unit) {
    val platform = runCatching { currentPlatform() }.getOrElse { Platform.Windows(Arch.X86_64) }
    CompositionLocalProvider(LocalPlatform provides platform) {
        ProvideCompositionLocalsForPreview { content() }
    }
}

class MatureMainContentTest {
    @Test
    fun sectionOpensAndRequestsAnotherPage() = runWynimeComposeUiTest {
        val item = MatureSubjectCard(MatureSubjectRef("plugin", "one"), "作品一")
        val section = MatureHomeSection("plugin:latest", "最新上線", listOf(item), nextCursor = "2")
        var requested: String? = null
        setContent {
            TestTheme {
                Box(Modifier.size(400.dp, 800.dp)) {
                    MatureMainContent(
                        state = MatureMainUiState(isLoading = false, hasSource = true, homeSections = listOf(section)),
                        page = MainScreenPage.Exploration,
                        onNavigateToPage = {},
                        onNavigateToSearch = {},
                        onNavigateToSettings = {},
                        onClickSubject = {},
                        onSelectCategory = { requested = it },
                        cacheContent = {},
                        navigationLayoutType = NavigationSuiteType.NavigationBar,
                    )
                }
            }
        }
        val card = onNodeWithTag("mature_subject_card_plugin_one", useUnmergedTree = true)
        val homeCardWidth = card.fetchSemanticsNode().boundsInRoot.width
        onNodeWithText("最新上線").performClick()
        waitForIdle()
        assertEquals(section.id, requested)
        onNodeWithText("作品一").assertIsDisplayed()
        val gridCardWidth = card.fetchSemanticsNode().boundsInRoot.width
        assertTrue(abs(homeCardWidth - gridCardWidth) <= 1f, "Home: $homeCardWidth, grid: $gridCardWidth")
    }

    @Test
    fun `home shows empty state without source plugin`() = runWynimeComposeUiTest {
        var destination: SettingsTab? = null
        lateinit var title: String
        lateinit var description: String
        lateinit var action: String
        setContent {
            TestTheme {
                title = stringResource(Lang.mature_empty_no_source_title)
                description = stringResource(Lang.mature_empty_no_source_description)
                action = stringResource(Lang.mature_open_plugin_store)
                Box(Modifier.size(400.dp, 800.dp)) {
                    MatureMainContent(
                        state = MatureMainUiState(isLoading = false, hasSource = false),
                        page = MainScreenPage.Exploration,
                        onNavigateToPage = {},
                        onNavigateToSearch = {},
                        onNavigateToSettings = { destination = it },
                        onClickSubject = {},
                        onSelectCategory = {},
                        cacheContent = {},
                        navigationLayoutType = NavigationSuiteType.NavigationBar,
                    )
                }
            }
        }
        onNodeWithTag("mature_home_empty").assertIsDisplayed()
        onNodeWithText(title).assertIsDisplayed()
        onNodeWithText(description).assertIsDisplayed()
        onNodeWithText(action).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(SettingsTab.MEDIA_SOURCE, destination)
    }

    @Test
    fun `bottom bar switches pages and favorites grid shows cards`() = runWynimeComposeUiTest {
        var page by mutableStateOf(MainScreenPage.Exploration)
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
        lateinit var favoritesLabel: String
        setContent {
            TestTheme {
                favoritesLabel = stringResource(Lang.mature_main_page_favorites)
                Box(Modifier.size(400.dp, 800.dp)) {
                    MatureMainContent(
                        state = MatureMainUiState(
                            isLoading = false,
                            hasSource = true,
                            favorites = favorites,
                            favoriteCategories = mapOf(favorites.last().ref to MatureFavoriteCategory.DOING),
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
        onNodeWithText(favoritesLabel).performClick()
        waitForIdle()
        assertEquals(MainScreenPage.Collection, page)
        onNodeWithTag("mature_favorites_grid").assertIsDisplayed()
        onNodeWithText("作品一").assertIsDisplayed()
        onNodeWithText("作品二").assertDoesNotExist()
        onNodeWithTag("mature_favorites_DOING").performClick()
        onNodeWithText("作品一").assertDoesNotExist()
        onNodeWithText("作品二").assertIsDisplayed()
        onNodeWithTag("mature_favorites_DONE").performClick()
        onNodeWithTag("mature_favorites_empty").assertIsDisplayed()
    }

    @Test
    fun episodePanelSupportsBothOrientationsAndLongPress() = runWynimeComposeUiTest {
        var portrait by mutableStateOf(true)
        var expanded by mutableStateOf(false)
        var watched by mutableStateOf(false)
        var clicks = 0
        setContent {
            TestTheme {
                MaturePlaybackLayout(portrait, expanded, Modifier.size(320.dp, 640.dp), video = {}) {
                    MatureEpisodeRow(
                        episode = MatureEpisode("one", "第一集"),
                        index = 0,
                        selected = false,
                        cached = false,
                        onClick = { clicks++ },
                        watched = watched,
                        onToggleWatched = { watched = !watched },
                    )
                }
            }
        }
        val row = onNodeWithTag("mature_episode_one")
        row.assertIsDisplayed().performTouchInput { longClick() }
        runOnIdle {
            assertTrue(watched)
            assertEquals(0, clicks)
            portrait = false
        }
        row.assertIsDisplayed().performClick()
        runOnIdle {
            assertEquals(1, clicks)
            expanded = true
        }
        onNodeWithTag("mature_episode_panel").assertDoesNotExist()
        runOnIdle { expanded = false }
        row.assertIsDisplayed()
    }
}
