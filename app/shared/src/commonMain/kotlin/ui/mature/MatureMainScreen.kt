package com.wynime.app.ui.mature

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.navigation.MatureMainPage
import com.wynime.app.navigation.SettingsTab
import com.wynime.app.navigation.getIcon
import com.wynime.app.navigation.getText
import com.wynime.app.ui.adaptive.navigation.WynimeNavigationSuite
import com.wynime.app.ui.adaptive.navigation.WynimeNavigationSuiteDefaults
import com.wynime.app.ui.adaptive.navigation.WynimeNavigationSuiteLayout
import com.wynime.app.ui.foundation.animation.LocalWynimeMotionScheme
import com.wynime.app.ui.foundation.layout.currentWindowAdaptiveInfo1
import com.wynime.app.ui.foundation.layout.desktopTitleBarPadding
import com.wynime.app.ui.foundation.theme.WynimeThemeDefaults
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.exploration_search
import com.wynime.app.ui.lang.mature_category_empty
import com.wynime.app.ui.lang.mature_empty_no_source_description
import com.wynime.app.ui.lang.mature_empty_no_source_title
import com.wynime.app.ui.lang.mature_favorites_empty
import com.wynime.app.ui.lang.mature_favorites_empty_description
import com.wynime.app.ui.lang.mature_home_continue_watching
import com.wynime.app.ui.lang.mature_home_no_sections_description
import com.wynime.app.ui.lang.mature_home_no_sections_title
import com.wynime.app.ui.lang.mature_open_plugin_store
import com.wynime.app.ui.lang.settings
import org.jetbrains.compose.resources.stringResource

/**
 * 成熟模式主畫面：底部欄「首頁/分類/收藏/快取」，與一般模式同皮膚。
 * 快取頁由呼叫端以 [cacheContent] 注入（依模式過濾的下載管理畫面）。
 */
@Composable
fun MatureMainScreen(
    viewModel: MatureMainViewModel,
    page: MatureMainPage,
    onNavigateToPage: (MatureMainPage) -> Unit,
    onNavigateToSearch: () -> Unit,
    onNavigateToSettings: (tab: SettingsTab?) -> Unit,
    onClickSubject: (MatureSubjectCard) -> Unit,
    cacheContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationLayoutType: NavigationSuiteType = WynimeNavigationSuiteDefaults.calculateLayoutType(
        currentWindowAdaptiveInfo1(),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MatureMainContent(
        state = state,
        page = page,
        onNavigateToPage = onNavigateToPage,
        onNavigateToSearch = onNavigateToSearch,
        onNavigateToSettings = onNavigateToSettings,
        onClickSubject = onClickSubject,
        onSelectCategory = viewModel::selectCategory,
        cacheContent = cacheContent,
        modifier = modifier,
        navigationLayoutType = navigationLayoutType,
    )
}

@Composable
fun MatureMainContent(
    state: MatureMainUiState,
    page: MatureMainPage,
    onNavigateToPage: (MatureMainPage) -> Unit,
    onNavigateToSearch: () -> Unit,
    onNavigateToSettings: (tab: SettingsTab?) -> Unit,
    onClickSubject: (MatureSubjectCard) -> Unit,
    onSelectCategory: (String) -> Unit,
    cacheContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationLayoutType: NavigationSuiteType = WynimeNavigationSuiteDefaults.calculateLayoutType(
        currentWindowAdaptiveInfo1(),
    ),
) {
    WynimeNavigationSuiteLayout(
        navigationSuite = {
            WynimeNavigationSuite(
                layoutType = navigationLayoutType,
                colors = NavigationSuiteDefaults.colors(
                    navigationDrawerContainerColor = WynimeThemeDefaults.navigationContainerColor,
                    navigationBarContainerColor = WynimeThemeDefaults.navigationContainerColor,
                    navigationRailContainerColor = WynimeThemeDefaults.navigationContainerColor,
                ),
                navigationRailHeader = {
                    FloatingActionButton(
                        onNavigateToSearch,
                        Modifier.desktopTitleBarPadding(),
                        elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                    ) {
                        Icon(Icons.Rounded.Search, stringResource(Lang.exploration_search))
                    }
                },
                navigationRailFooter = {
                    NavigationRailItem(
                        modifier = Modifier.padding(bottom = itemSpacing),
                        selected = false,
                        onClick = { onNavigateToSettings(null) },
                        icon = { Icon(Icons.Rounded.Settings, null) },
                        enabled = true,
                        label = { Text(stringResource(Lang.settings)) },
                        alwaysShowLabel = true,
                        colors = itemColors,
                    )
                },
                navigationRailItemSpacing = 8.dp,
            ) {
                for (entry in MatureMainPage.visibleEntries) {
                    item(
                        page == entry,
                        onClick = { onNavigateToPage(entry) },
                        icon = { Icon(entry.getIcon(), null) },
                        label = { Text(text = entry.getText()) },
                    )
                }
            }
        },
        modifier,
        layoutType = navigationLayoutType,
    ) {
        Column(Modifier.fillMaxSize()) {
            if (navigationLayoutType == NavigationSuiteType.NavigationBar) {
                MatureTopBar(
                    title = page.getText(),
                    onNavigateToSearch = onNavigateToSearch,
                    onNavigateToSettings = { onNavigateToSettings(null) },
                )
            }
            val motionScheme = LocalWynimeMotionScheme.current
            AnimatedContent(
                page,
                Modifier.fillMaxSize(),
                transitionSpec = { motionScheme.topLevelTransition },
            ) { currentPage ->
                when (currentPage) {
                    MatureMainPage.Home -> MatureHomePage(
                        state = state,
                        onClickSubject = onClickSubject,
                        onOpenPluginStore = { onNavigateToSettings(SettingsTab.MEDIA_SOURCE) },
                    )

                    MatureMainPage.Category -> MatureCategoryPage(
                        state = state,
                        onSelectCategory = onSelectCategory,
                        onClickSubject = onClickSubject,
                        onOpenPluginStore = { onNavigateToSettings(SettingsTab.MEDIA_SOURCE) },
                    )

                    MatureMainPage.Favorites -> MatureFavoritesPage(
                        state = state,
                        onClickSubject = onClickSubject,
                    )

                    MatureMainPage.Cache -> cacheContent()
                }
            }
        }
    }
}

@Composable
private fun MatureTopBar(
    title: String,
    onNavigateToSearch: () -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = onNavigateToSearch,
            modifier = Modifier.testTag("mature_search_button"),
        ) {
            Icon(Icons.Rounded.Search, stringResource(Lang.exploration_search))
        }
        IconButton(
            onClick = onNavigateToSettings,
            modifier = Modifier.testTag("mature_settings_button"),
        ) {
            Icon(Icons.Rounded.Settings, stringResource(Lang.settings))
        }
    }
}

@Composable
private fun MatureHomePage(
    state: MatureMainUiState,
    onClickSubject: (MatureSubjectCard) -> Unit,
    onOpenPluginStore: () -> Unit,
) {
    if (state.isLoading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    if (!state.hasSource && state.continueWatching.isEmpty()) {
        MatureEmptyState(
            title = stringResource(Lang.mature_empty_no_source_title),
            description = stringResource(Lang.mature_empty_no_source_description),
            actionText = stringResource(Lang.mature_open_plugin_store),
            onAction = onOpenPluginStore,
            modifier = Modifier.testTag("mature_home_empty"),
        )
        return
    }
    if (state.homeSections.isEmpty() && state.continueWatching.isEmpty()) {
        MatureEmptyState(
            title = stringResource(Lang.mature_home_no_sections_title),
            description = stringResource(Lang.mature_home_no_sections_description),
            modifier = Modifier.testTag("mature_home_no_sections"),
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize().testTag("mature_home_sections"),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        if (state.continueWatching.isNotEmpty()) {
            item(key = "continue-watching") {
                MatureSectionRow(
                    title = stringResource(Lang.mature_home_continue_watching),
                    subjects = state.continueWatching,
                    onClickSubject = onClickSubject,
                )
            }
        }
        items(state.homeSections, key = { it.id }) { section ->
            MatureSectionRow(
                title = section.title,
                subjects = section.subjects,
                onClickSubject = onClickSubject,
            )
        }
    }
}

@Composable
private fun MatureSectionRow(
    title: String,
    subjects: List<MatureSubjectCard>,
    onClickSubject: (MatureSubjectCard) -> Unit,
) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(subjects, key = { it.ref.syncKey }) { card ->
                MatureSubjectCardItem(
                    card,
                    onClick = { onClickSubject(card) },
                    modifier = Modifier.width(120.dp),
                )
            }
        }
    }
}

@Composable
private fun MatureCategoryPage(
    state: MatureMainUiState,
    onSelectCategory: (String) -> Unit,
    onClickSubject: (MatureSubjectCard) -> Unit,
    onOpenPluginStore: () -> Unit,
) {
    if (state.isLoading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    if (!state.hasSource) {
        MatureEmptyState(
            title = stringResource(Lang.mature_empty_no_source_title),
            description = stringResource(Lang.mature_empty_no_source_description),
            actionText = stringResource(Lang.mature_open_plugin_store),
            onAction = onOpenPluginStore,
            modifier = Modifier.testTag("mature_category_empty"),
        )
        return
    }
    if (state.categories.isEmpty()) {
        MatureEmptyState(
            title = stringResource(Lang.mature_category_empty),
            modifier = Modifier.testTag("mature_category_empty"),
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.categories, key = { it.id }) { category ->
                FilterChip(
                    selected = state.selectedCategoryId == category.id,
                    onClick = { onSelectCategory(category.id) },
                    label = { Text(category.title) },
                    modifier = Modifier.testTag("mature_category_${category.id}"),
                )
            }
        }
        if (state.selectedCategoryId != null) {
            MatureSubjectGrid(
                subjects = state.categorySubjects,
                onClickSubject = onClickSubject,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun MatureFavoritesPage(
    state: MatureMainUiState,
    onClickSubject: (MatureSubjectCard) -> Unit,
) {
    if (state.favorites.isEmpty()) {
        MatureEmptyState(
            title = stringResource(Lang.mature_favorites_empty),
            description = stringResource(Lang.mature_favorites_empty_description),
            modifier = Modifier.testTag("mature_favorites_empty"),
        )
        return
    }
    MatureSubjectGrid(
        subjects = state.favorites,
        onClickSubject = onClickSubject,
        modifier = Modifier.fillMaxSize().testTag("mature_favorites_grid"),
    )
}
