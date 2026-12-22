package com.wynime.app.ui.mature

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.MatureFavoriteCategory
import com.wynime.app.domain.mature.MatureHomeSection
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSyncPhase
import com.wynime.app.domain.sourceplugin.SourcePluginRegistry
import com.wynime.app.navigation.MainScreenPage
import com.wynime.app.navigation.SettingsTab
import com.wynime.app.navigation.getText
import com.wynime.app.ui.adaptive.NavTitleHeader
import com.wynime.app.ui.adaptive.WynimeTopAppBar
import com.wynime.app.ui.adaptive.WynimeTopAppBarDefaults
import com.wynime.app.ui.adaptive.navigation.WynimeNavigationSuiteDefaults
import com.wynime.app.ui.foundation.animation.LocalWynimeMotionScheme
import com.wynime.app.ui.exploration.recommend.RecommendationDefaults
import com.wynime.app.ui.foundation.IconButton
import com.wynime.app.ui.foundation.WynimeSpacing
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.layout.currentWindowAdaptiveInfo1
import com.wynime.app.ui.foundation.navigation.BackHandler
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.exploration_search
import com.wynime.app.ui.lang.mature_empty_no_source_description
import com.wynime.app.ui.lang.mature_empty_no_source_title
import com.wynime.app.ui.lang.mature_favorites_empty
import com.wynime.app.ui.lang.mature_favorites_empty_description
import com.wynime.app.ui.lang.mature_home_continue_watching
import com.wynime.app.ui.lang.mature_home_no_sections_description
import com.wynime.app.ui.lang.mature_home_load_failed
import com.wynime.app.ui.lang.mature_home_no_sections_title
import com.wynime.app.ui.lang.media_source_results_click_retry
import com.wynime.app.ui.lang.mature_open_plugin_store
import com.wynime.app.ui.lang.settings
import com.wynime.app.ui.lang.mature_back
import com.wynime.app.ui.lang.mature_clear_history
import com.wynime.app.ui.lang.subject_collection_wish
import com.wynime.app.ui.lang.subject_collection_doing
import com.wynime.app.ui.lang.subject_collection_done
import com.wynime.app.ui.lang.mature_main_page_favorites
import com.wynime.app.ui.lang.mature_view_all
import com.wynime.app.ui.main.MainNavigationFrame
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform

@Composable
fun SourceLibraryPage(
    viewModel: MatureMainViewModel,
    page: MainScreenPage,
    onNavigateToPage: (MainScreenPage) -> Unit,
    onNavigateToSearch: () -> Unit,
    onNavigateToSettings: (tab: SettingsTab?) -> Unit,
    onClickSubject: (MatureSubjectCard) -> Unit,
    cacheContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationLayoutType: NavigationSuiteType = WynimeNavigationSuiteDefaults.calculateLayoutType(
        currentWindowAdaptiveInfo1(),
    ),
    onClickContinueWatching: (MatureSubjectCard) -> Unit = onClickSubject,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val installed by remember { KoinPlatform.getKoin().get<SourcePluginRegistry>() }.states.collectAsStateWithLifecycle()
    LaunchedEffect(installed) { viewModel.refreshIfChanged(installed.filter { it.installed.manifest.mature }) }
    // 進成熟首頁/收藏時拉取雲端變更。
    LaunchedEffect(page) { viewModel.onPageVisible() }
    MatureMainContent(
        state = state,
        page = page,
        onNavigateToPage = onNavigateToPage,
        onNavigateToSearch = onNavigateToSearch,
        onNavigateToSettings = onNavigateToSettings,
        onClickSubject = onClickSubject,
        onClickContinueWatching = onClickContinueWatching,
        onSelectCategory = viewModel::more,
        refresh = viewModel::refresh,
        removeHistory = viewModel::removeHistory,
        onRetrySync = viewModel::retrySync,
        onConfirmFirstSyncNotice = viewModel::confirmFirstSyncNotice,
        onResolveAccountConflict = viewModel::resolveAccountConflict,
        cacheContent = cacheContent,
        modifier = modifier,
        navigationLayoutType = navigationLayoutType,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatureMainContent(
    state: MatureMainUiState,
    page: MainScreenPage,
    onNavigateToPage: (MainScreenPage) -> Unit,
    onNavigateToSearch: () -> Unit,
    onNavigateToSettings: (tab: SettingsTab?) -> Unit,
    onClickSubject: (MatureSubjectCard) -> Unit,
    onSelectCategory: (String) -> Unit,
    refresh: () -> Unit = {},
    removeHistory: (MatureSubjectCard?) -> Unit = {},
    onClickContinueWatching: (MatureSubjectCard) -> Unit = onClickSubject,
    onRetrySync: () -> Unit = {},
    onConfirmFirstSyncNotice: (Boolean) -> Unit = {},
    onResolveAccountConflict: (Boolean) -> Unit = {},
    cacheContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationLayoutType: NavigationSuiteType = WynimeNavigationSuiteDefaults.calculateLayoutType(
        currentWindowAdaptiveInfo1(),
    ),
) {
    var sectionId by rememberSaveable { mutableStateOf<String?>(null) }
    val active = state.homeSections.firstOrNull { it.id == sectionId }
        ?: if (sectionId == "history") MatureHomeSection("history", stringResource(Lang.mature_home_continue_watching), state.continueWatching) else null
    val holder = rememberSaveableStateHolder()
    if (active != null) {
        BackHandler(true) { sectionId = null }
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { sectionId = null }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Lang.mature_back))
                }
                Text(active.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (active.id == "history") {
                    TextButton(onClick = { removeHistory(null); sectionId = null }) { Text(stringResource(Lang.mature_clear_history)) }
                }
            }
            PullToRefreshBox(
                isRefreshing = state.syncState.phase == MatureSyncPhase.SYNCING,
                onRefresh = refresh,
                modifier = Modifier.weight(1f),
            ) {
                MatureSubjectGrid(
                    subjects = active.subjects,
                    onClickSubject = { card ->
                        if (isSourceInstalled(state, card)) {
                            if (active.id == "history") onClickContinueWatching(card)
                            else onClickSubject(card)
                        } else {
                            onNavigateToSettings(SettingsTab.MEDIA_SOURCE)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRemove = if (active.id == "history") removeHistory else null,
                    nextCursor = active.nextCursor,
                    failed = active.failed,
                    loadMore = { onSelectCategory(active.id) },
                    installedPluginIds = state.installedPluginIds,
                )
            }
        }
        return
    }
    MainNavigationFrame(
        page, onNavigateToPage, onNavigateToSettings, onNavigateToSearch,
        modifier, navigationLayoutType, collectionTitle = stringResource(Lang.mature_main_page_favorites),
    ) {
        Column(Modifier.fillMaxSize()) {
            if (page != MainScreenPage.CacheManagement) {
                MatureTopBar(
                    title = if (page == MainScreenPage.Collection) stringResource(Lang.mature_main_page_favorites) else page.getText(),
                    onNavigateToSearch = onNavigateToSearch,
                    onNavigateToSettings = { onNavigateToSettings(null) },
                )
                MatureSyncStatusBar(
                    state = state.syncState,
                    onRetry = onRetrySync,
                    onLogin = { onNavigateToSettings(SettingsTab.PROFILE) },
                    onOpenSettings = { onNavigateToSettings(SettingsTab.PROFILE) },
                )
                MatureSyncDialogs(
                    state = state.syncState,
                    onConfirmFirstSyncNotice = onConfirmFirstSyncNotice,
                    onResolveAccountConflict = onResolveAccountConflict,
                )
            }
            val motionScheme = LocalWynimeMotionScheme.current
            AnimatedContent(
                page,
                Modifier.fillMaxSize(),
                transitionSpec = { motionScheme.topLevelTransition },
            ) { currentPage ->
                when (currentPage) {
                    MainScreenPage.Exploration -> holder.SaveableStateProvider("exploration") {
                        PullToRefreshBox(isRefreshing = state.isLoading, onRefresh = refresh) {
                            MatureHomePage(
                                open = { sectionId = it },
                                state = state,
                                onRetry = refresh,
                                onClickSubject = onClickSubject,
                                onClickContinueWatching = { card ->
                                    if (isSourceInstalled(state, card)) {
                                        onClickContinueWatching(card)
                                    } else {
                                        onNavigateToSettings(SettingsTab.MEDIA_SOURCE)
                                    }
                                },
                                onOpenPluginStore = { onNavigateToSettings(SettingsTab.MEDIA_SOURCE) },
                            )
                        }
                    }

                    MainScreenPage.Collection -> PullToRefreshBox(
                        isRefreshing = state.syncState.phase == MatureSyncPhase.SYNCING,
                        onRefresh = refresh,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        MatureFavoritesPage(
                            state = state,
                            onClickSubject = { card ->
                                if (isSourceInstalled(state, card)) {
                                    onClickSubject(card)
                                } else {
                                    onNavigateToSettings(SettingsTab.MEDIA_SOURCE)
                                }
                            },
                        )
                    }

                    MainScreenPage.CacheManagement -> cacheContent()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatureTopBar(
    title: String,
    onNavigateToSearch: () -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    val search: @Composable () -> Unit = {
        IconButton(onClick = onNavigateToSearch, modifier = Modifier.testTag("mature_search_button")) {
            Icon(Icons.Rounded.Search, stringResource(Lang.exploration_search))
        }
    }
    WynimeTopAppBar(
        title = { WynimeTopAppBarDefaults.Title(title) },
        actions = {
            IconButton(onClick = onNavigateToSettings, modifier = Modifier.testTag("mature_settings_button")) {
                Icon(Icons.Rounded.Settings, stringResource(Lang.settings))
            }
        },
        searchIconButton = search,
        searchBar = search,
        windowInsets = WynimeWindowInsets.forTopAppBarWithoutDesktopTitle(),
    )
}

private fun isSourceInstalled(state: MatureMainUiState, card: MatureSubjectCard): Boolean =
    state.installedPluginIds == null || card.ref.pluginId in state.installedPluginIds

@Composable
private fun MatureHomePage(
    open: (String) -> Unit,
    state: MatureMainUiState,
    onRetry: () -> Unit,
    onClickSubject: (MatureSubjectCard) -> Unit,
    onOpenPluginStore: () -> Unit,
    onClickContinueWatching: (MatureSubjectCard) -> Unit = onClickSubject,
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
    if (state.loadFailed && state.homeSections.isEmpty() && state.continueWatching.isEmpty()) {
        MatureEmptyState(
            title = stringResource(Lang.mature_home_load_failed),
            actionText = stringResource(Lang.media_source_results_click_retry),
            onAction = onRetry,
            modifier = Modifier.testTag("mature_home_load_failed"),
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
        contentPadding = PaddingValues(vertical = WynimeSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(WynimeSpacing.xl),
    ) {
        if (state.continueWatching.isNotEmpty()) {
            item(key = "continue-watching") {
                MatureSectionRow(
                    title = stringResource(Lang.mature_home_continue_watching),
                    subjects = state.continueWatching,
                    open = { open("history") },
                    onClickSubject = onClickContinueWatching,
                    installedPluginIds = state.installedPluginIds,
                )
            }
        }
        items(state.homeSections, key = { it.id }) { section ->
            MatureSectionRow(
                title = section.title,
                subjects = section.subjects.take(12),
                open = { open(section.id) },
                onClickSubject = onClickSubject,
            )
        }
    }
}

@Composable
private fun MatureSectionRow(
    open: () -> Unit,
    title: String,
    subjects: List<MatureSubjectCard>,
    onClickSubject: (MatureSubjectCard) -> Unit,
    installedPluginIds: Set<String>? = null,
) {
    Column {
        NavTitleHeader(
            title = { Text(title) },
            modifier = Modifier.clickable(onClick = open),
            trailingActions = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(Lang.mature_view_all)) },
            contentPadding = PaddingValues(horizontal = WynimeSpacing.lg),
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val layout = RecommendationDefaults.layoutParameters()
            val density = LocalDensity.current
            val available = with(density) { (maxWidth - 32.dp).coerceAtLeast(1.dp).roundToPx() }
            val spacing = with(density) { layout.horizontalArrangement.spacing.roundToPx() }
            val cell = with(layout.gridCells) {
                density.calculateCrossAxisCellSizes(available, spacing).first()
            }
            val width = with(density) { cell.toDp() }
            LazyRow(
                contentPadding = PaddingValues(horizontal = WynimeSpacing.lg, vertical = WynimeSpacing.md),
                horizontalArrangement = layout.horizontalArrangement,
            ) {
                items(subjects, key = { it.ref.pluginId to it.ref.subjectId }) { card ->
                    MatureSubjectCardItem(
                        card,
                        onClick = { onClickSubject(card) },
                        modifier = Modifier.width(width),
                        sourceInstalled = installedPluginIds == null ||
                            card.ref.pluginId in installedPluginIds,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MatureFavoriteCategory.label(): String = stringResource(
    when (this) {
        MatureFavoriteCategory.WISH -> Lang.subject_collection_wish
        MatureFavoriteCategory.DOING -> Lang.subject_collection_doing
        MatureFavoriteCategory.DONE -> Lang.subject_collection_done
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatureFavoritesPage(
    state: MatureMainUiState,
    onClickSubject: (MatureSubjectCard) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(MatureFavoriteCategory.WISH) }
    val subjects = state.favorites.filter {
        (state.favoriteCategories[it.ref] ?: MatureFavoriteCategory.WISH) == selected
    }
    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selected.ordinal) {
            MatureFavoriteCategory.entries.forEach { category ->
                Tab(
                    selected = selected == category,
                    onClick = { selected = category },
                    text = { Text(category.label()) },
                    modifier = Modifier.testTag("mature_favorites_${category.name}"),
                )
            }
        }
        if (subjects.isEmpty()) {
            MatureEmptyState(
                title = stringResource(Lang.mature_favorites_empty),
                description = stringResource(Lang.mature_favorites_empty_description),
                modifier = Modifier.testTag("mature_favorites_empty"),
            )
        } else {
            MatureSubjectGrid(
                subjects = subjects,
                onClickSubject = onClickSubject,
                modifier = Modifier.fillMaxSize().testTag("mature_favorites_grid"),
                installedPluginIds = state.installedPluginIds,
            )
        }
    }
}
