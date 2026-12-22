package com.wynime.app.ui.main

import com.wynime.app.domain.session.GoogleAccountConfig
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.wynime.app.data.models.subject.SubjectInfo
import com.wynime.app.domain.search.SubjectSearchQuery
import com.wynime.app.domain.session.auth.OAuthPlatform
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.domain.mature.MatureSyncer
import com.wynime.app.mode.AppMode
import com.wynime.app.mode.AppModeController
import com.wynime.app.mode.LocalAppModeController
import com.wynime.app.navigation.WynimeNavigator
import com.wynime.app.navigation.LocalNavigator
import com.wynime.app.navigation.MainScreenPage
import com.wynime.app.navigation.SettingsTab
import com.wynime.app.navigation.NavRoutes
import com.wynime.app.navigation.OverrideNavigation
import com.wynime.app.navigation.SubjectDetailPlaceholder
import com.wynime.app.navigation.rememberWynimeBackStack
import com.wynime.app.platform.LocalContext
import com.wynime.app.platform.navigation.LocalBrowserNavigator
import com.wynime.app.shared.loadOpenSourceLibrariesJsons
import com.wynime.app.ui.adaptive.navigation.WynimeNavigationSuiteDefaults
import com.wynime.app.ui.download.DownloadManagementScreen
import com.wynime.app.ui.download.createDownloadManagementViewModel
import com.wynime.app.ui.download.createSubjectDownloadsViewModel
import com.wynime.app.ui.download.details.MediaCacheDetailsPageViewModel
import com.wynime.app.ui.download.details.MediaCacheDetailsScreen
import com.wynime.app.ui.download.details.MediaDetails
import com.wynime.app.ui.download.details.MediaDetailsLazyGrid
import com.wynime.app.ui.download.subject.SubjectDownloadsScreen
import com.wynime.app.ui.exploration.schedule.ScheduleScreen
import com.wynime.app.ui.exploration.schedule.ScheduleViewModel
import com.wynime.app.ui.foundation.animation.NavigationMotionScheme
import com.wynime.app.ui.foundation.animation.ProvideWynimeMotionCompositionLocals
import com.wynime.app.ui.foundation.layout.currentWindowAdaptiveInfo1
import com.wynime.app.ui.foundation.layout.desktopTitleBar
import com.wynime.app.ui.foundation.widgets.BackNavigationIconButton
import com.wynime.app.ui.foundation.widgets.LocalToaster
import com.wynime.app.ui.foundation.widgets.TopAppBarActionButton
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.main_network_check_failed
import com.wynime.app.ui.lang.mature_main_page_home
import com.wynime.app.ui.mature.SourceDetailsPage
import com.wynime.app.ui.mature.MatureDetailViewModel
import com.wynime.app.ui.mature.SourceLibraryPage
import com.wynime.app.ui.mature.SourceEpisodePage
import com.wynime.app.ui.mature.SourceDownloadsPage
import com.wynime.app.ui.mature.MaturePlayerViewModel
import com.wynime.app.ui.mature.MatureMainViewModel
import com.wynime.app.ui.mature.SourceSearchPage
import com.wynime.app.ui.mature.MatureSearchViewModel
import com.wynime.app.ui.oauth.OAuthAuthorizeScreen
import com.wynime.app.ui.oauth.OAuthAuthorizeViewModel
import com.wynime.app.ui.playback.PlaybackHistoryScreen
import com.wynime.app.ui.playback.PlaybackHistorySyncStatusScreen
import com.wynime.app.ui.playback.PlaybackHistoryViewModel
import com.wynime.app.ui.profile.auth.WynimeContactList
import com.wynime.app.ui.search.SearchScreen
import com.wynime.app.ui.settings.SettingsScreen
import com.wynime.app.ui.settings.SettingsViewModel
import com.wynime.app.ui.subject.details.SubjectDetailsScreen
import com.wynime.app.ui.subject.details.SubjectDetailsViewModel
import com.wynime.app.ui.subject.episode.EpisodeScreen
import com.wynime.app.ui.subject.episode.EpisodeViewModel
import com.wynime.app.ui.subject.person.CharacterDetailsScreen
import com.wynime.app.ui.subject.person.CharacterDetailsViewModel
import com.wynime.app.ui.subject.person.PersonDetailsScreen
import com.wynime.app.ui.subject.person.PersonDetailsViewModel
import com.wynime.app.ui.subject.relations.SubjectRelationGraphScreen
import com.wynime.app.ui.subject.relations.SubjectRelationGraphViewModel
import com.wynime.app.ui.user.SelfInfoStateProducer
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform

@Composable
fun WynimeAppContent(wynimeNavigator: WynimeNavigator) {
    val wynimeAppViewModel = viewModel<WynimeAppViewModel>()
    val appState = wynimeAppViewModel.appState.collectAsStateWithLifecycle(null).value ?: return

    // 模式狀態只在記憶體：重開 App 回到一般模式。兩種模式各有獨立導航堆疊，
    // 同一個程序內重建 Activity 時，保留目前詳情和播放器路由。
    val appModeController = remember {
        KoinPlatform.getKoin().getOrNull<AppModeController>() ?: AppModeController()
    }
    val appMode by appModeController.mode.collectAsStateWithLifecycle()
    val generalBackStack = rememberWynimeBackStack(appState.initialNavRoute)
    val matureBackStack = rememberWynimeBackStack(NavRoutes.MatureMain())
    val backStack = if (appMode == AppMode.Mature) matureBackStack else generalBackStack
    wynimeNavigator.setBackStack(backStack)
    LaunchedEffect(appMode) {
        if (appMode == AppMode.General) {
            matureBackStack.clear()
            matureBackStack.add(NavRoutes.MatureMain())
        } else {
            generalBackStack.clear()
            generalBackStack.add(NavRoutes.Main(MainScreenPage.Exploration))
            // 切入成熟模式拉取雲端收藏/歷史。
            KoinPlatform.getKoin().getOrNull<MatureSyncer>()?.requestSync()
        }
    }
    LaunchedEffect(backStack.lastOrNull()) {
        when (backStack.lastOrNull()) {
            is NavRoutes.SubjectDetail, is NavRoutes.EpisodeDetail -> wynimeAppViewModel.requestCollectionPull()
            else -> Unit
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        CompositionLocalProvider(
            LocalNavigator provides wynimeNavigator,
            LocalAppModeController provides appModeController,
            LocalBrowserNavigator providesDefault wynimeAppViewModel.browserNavigator,
        ) {
            ProvideWynimeMotionCompositionLocals {
                WynimeAppContentImpl(
                    wynimeNavigator,
                    backStack,
                    appState.mainSceneInitialPage,
                    appModeController,
                    Modifier.fillMaxSize(),
                )
                BangumiSessionExpiredPromptHost(
                    viewModel = wynimeAppViewModel,
                    enabled = !GoogleAccountConfig.isConfigured && appMode == AppMode.General && appState.initialNavRoute is NavRoutes.Main,
                    onLogin = {
                        wynimeNavigator.navigateBangumiAuthorize()
                    },
                )
            }
        }
    }
}

@Composable
private fun WynimeAppContentImpl(
    wynimeNavigator: WynimeNavigator,
    backStack: List<NavRoutes>,
    mainSceneInitialPage: MainScreenPage,
    appModeController: AppModeController,
    modifier: Modifier = Modifier,
) {

    val windowInsetsWithoutTitleBar = ScaffoldDefaults.contentWindowInsets
    val windowInsets = ScaffoldDefaults.contentWindowInsets
        .add(WindowInsets.desktopTitleBar())
    val navMotionScheme by rememberUpdatedState(NavigationMotionScheme.current)
    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        onBack = {
            // 成熟模式根頁返回：回到一般模式（堆疊由根層清除）。
            if (backStack.size == 1 && backStack.firstOrNull() is NavRoutes.MatureMain) {
                appModeController.switchTo(AppMode.General)
            } else {
                wynimeNavigator.popBackStack()
            }
        },
        entryDecorators = listOf(

            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        transitionSpec = {
            navMotionScheme.enterTransition togetherWith navMotionScheme.exitTransition
        },
        popTransitionSpec = {
            navMotionScheme.popEnterTransition togetherWith navMotionScheme.popExitTransition
        },
        predictivePopTransitionSpec = {
            navMotionScheme.popEnterTransition togetherWith navMotionScheme.popExitTransition
        },
        entryProvider = entryProvider {
            entry<NavRoutes.EmailLoginStart> { route ->
                LaunchedEffect(route) {
                    wynimeNavigator.popBackStack(route, inclusive = true)
                    wynimeNavigator.navigateBangumiAuthorize()
                }
            }
            entry<NavRoutes.EmailLoginVerify> { route ->
                LaunchedEffect(route) {
                    wynimeNavigator.popBackStack(route, inclusive = true)
                    wynimeNavigator.navigateBangumiAuthorize()
                }
            }
            entry<NavRoutes.OAuthAuthorize> { route ->
                if (GoogleAccountConfig.isConfigured) {
                    LaunchedEffect(route) {
                        wynimeNavigator.popBackStack(route, inclusive = true)
                        wynimeNavigator.navigateLogin()
                    }
                    return@entry
                }
                val platform = OAuthPlatform.BANGUMI
                val vm = viewModel<OAuthAuthorizeViewModel>(key = platform.id) { OAuthAuthorizeViewModel(platform) }
                OAuthAuthorizeScreen(
                    vm,
                    onNavigateBack = {
                        wynimeNavigator.popBackStack(route, true)
                    },
                    onNavigateSettings = {
                        wynimeNavigator.navigateSettings()
                    },
                    contactActions = {
                        WynimeContactList()
                    },
                    onAuthorizeSuccess = {
                        wynimeNavigator.popBackStack(route, true)
                        wynimeNavigator.popBackStack(NavRoutes.EmailLoginVerify, true)
                        wynimeNavigator.popBackStack(NavRoutes.EmailLoginStart, true)
                    },
                )
            }
            entry<NavRoutes.QrLoginScan> { route ->
                LaunchedEffect(route) {
                    wynimeNavigator.popBackStack(route, inclusive = true)
                    wynimeNavigator.navigateBangumiAuthorize()
                }
            }
            entry<NavRoutes.QrLoginConfirm> { route ->
                LaunchedEffect(route) {
                    wynimeNavigator.popBackStack(route, inclusive = true)
                    wynimeNavigator.navigateBangumiAuthorize()
                }
            }
            entry<NavRoutes.BangumiMerge> { route ->
                LaunchedEffect(route) {
                    wynimeNavigator.popBackStack(route, inclusive = true)
                    wynimeNavigator.navigateSettings()
                }
            }
            entry<NavRoutes.Main> { route ->
                val navigationLayoutType =
                    WynimeNavigationSuiteDefaults.calculateLayoutType(
                        currentWindowAdaptiveInfo1(),
                    )

                val vm = viewModel { MainScreenSharedViewModel() }
                var currentPage by rememberSaveable { mutableStateOf(route.initialPage) }

                val toaster = LocalToaster.current
                val networkCheckFailedMessage = stringResource(Lang.main_network_check_failed)
                LaunchedEffect(vm) {
                    vm.networkCheckFailed.collect {
                        toaster.toast(networkCheckFailedMessage)
                    }
                }

                OverrideNavigation(
                    {
                        object : WynimeNavigator by it {
                            override fun navigateMain(page: MainScreenPage, popUpTargetInclusive: NavRoutes?) {
                                currentPage = page
                            }
                        }
                    },
                ) {
                    val selfInfo by vm.selfInfo.collectAsStateWithLifecycle()
                    MainScreen(
                        page = currentPage,
                        selfInfo = selfInfo,
                        onNavigateToPage = { currentPage = it },
                        onNavigateToSettings = { wynimeNavigator.navigateSettings(it) },
                        onNavigateToSearch = { wynimeNavigator.navigateSubjectSearch() },
                        navigationLayoutType = navigationLayoutType,
                    )
                }
            }
            entry<NavRoutes.SubjectSearch> { route ->
                val navigator = LocalNavigator.current
                val vm = viewModel(key = route.toString()) { SearchViewModel(route.toQuery()) }

                SearchScreen(
                    vm,
                    onNavigateBack = {
                        wynimeNavigator.popBackStack()
                    },
                    onNavigateToSubjectDetails = { subjectId, placeholder ->
                        navigator.navigateSubjectDetails(subjectId, placeholder)
                    },
                    onNavigateToEpisodeDetails = { subjectId, episodeId ->
                        navigator.navigateEpisodeDetails(subjectId, episodeId)
                    },
                    windowInsets = windowInsets,
                )
            }
            entry<NavRoutes.SubjectDetail> { route ->
                val vm = viewModel<SubjectDetailsViewModel>(key = route.subjectId.toString()) {
                    val placeholder = route.placeholder?.run {
                        SubjectInfo.createPlaceholder(id, name, coverUrl, nameCN)
                    }
                    SubjectDetailsViewModel(route.subjectId, placeholder)
                }
                SubjectDetailsScreen(
                    vm,
                    onPlay = { wynimeNavigator.navigateEpisodeDetails(route.subjectId, it) },
                    onLoadErrorRetry = { vm.reload() },
                    onClickTag = {
                        wynimeNavigator.navigateSubjectSearch(NavRoutes.SubjectSearch(tags = listOf(it.name)))
                    },
                    windowInsets = windowInsets,
                    navigationIcon = {
                        Row {
                            BackNavigationIconButton(
                                {
                                    wynimeNavigator.popBackStack(route, inclusive = true)
                                },
                            )
                            TopAppBarActionButton(
                                {
                                    wynimeNavigator.popBackOrNavigateToMain(mainSceneInitialPage)
                                },
                            ) {
                                Icon(
                                    Icons.Rounded.Home,
                                    contentDescription = stringResource(Lang.mature_main_page_home),
                                )
                            }
                        }
                    },
                )
            }
            entry<NavRoutes.EpisodeDetail> { route ->
                val context = LocalContext.current
                val vm = viewModel<EpisodeViewModel>(
                    key = route.toString(),
                ) {
                    EpisodeViewModel(
                        subjectId = route.subjectId,
                        initialEpisodeId = route.episodeId,
                        initialIsFullscreen = false,
                        context = context,
                        initialCacheId = route.cacheId,
                    )
                }
                EpisodeScreen(vm, Modifier.fillMaxSize(), windowInsets)
            }
            entry<NavRoutes.Settings> { route ->
                SettingsScreen(
                    viewModel {
                        SettingsViewModel()
                    },
                    onNavigateToOAuth = {
                        if (GoogleAccountConfig.isConfigured) wynimeNavigator.navigateLogin()
                        else wynimeNavigator.navigate(NavRoutes.OAuthAuthorize(it.id))
                    },
                    loadOpenSourceLibrariesJsons = ::loadOpenSourceLibrariesJsons,
                    Modifier.fillMaxSize(),
                    route.tab,
                    navigationIcon = {
                        BackNavigationIconButton(
                            {
                                wynimeNavigator.popBackStack(route, inclusive = true)
                            },
                        )
                    },
                )
            }
            entry<NavRoutes.PlaybackHistory> { route ->
                PlaybackHistoryScreen(
                    vm = viewModel { PlaybackHistoryViewModel() },
                    onNavigateBack = { wynimeNavigator.popBackStack(route, inclusive = true) },
                    onOpenHistory = { history ->
                        val subjectId = history.subjectId
                        if (subjectId != null) {
                            wynimeNavigator.navigateEpisodeDetails(subjectId, history.episodeId)
                        }
                    },
                    onOpenSyncStatus = {
                        wynimeNavigator.navigatePlaybackHistorySyncStatus()
                    },
                    modifier = Modifier.fillMaxSize(),
                    navigationIcon = {
                        BackNavigationIconButton(
                            {
                                wynimeNavigator.popBackStack(route, inclusive = true)
                            },
                        )
                    },
                    windowInsets = windowInsetsWithoutTitleBar,
                )
            }
            entry<NavRoutes.PlaybackHistorySyncStatus> { route ->
                PlaybackHistorySyncStatusScreen(
                    vm = viewModel { PlaybackHistoryViewModel() },
                    onNavigateBack = { wynimeNavigator.popBackStack(route, inclusive = true) },
                    modifier = Modifier.fillMaxSize(),
                    navigationIcon = {
                        BackNavigationIconButton(
                            {
                                wynimeNavigator.popBackStack(route, inclusive = true)
                            },
                        )
                    },
                    windowInsets = windowInsetsWithoutTitleBar,
                )
            }

            entry<NavRoutes.Caches> { route ->
                val selfInfo by remember { SelfInfoStateProducer() }.flow.collectAsStateWithLifecycle(null)
                DownloadManagementScreen(
                    vm = viewModel { createDownloadManagementViewModel() },
                    selfInfo = selfInfo,
                    onPlay = {
                        wynimeNavigator.navigateEpisodeDetails(
                            it.subjectId,
                            it.episodeId,
                            cacheId = it.id,
                        )
                    },
                    onClickLogin = { wynimeNavigator.navigateLogin() },
                    onNavigateCacheDetail = { wynimeNavigator.navigateCacheDetails(it) },
                    modifier = Modifier.fillMaxSize(),
                    navigationIcon = {
                        BackNavigationIconButton(
                            {
                                wynimeNavigator.popBackStack(route, inclusive = true)
                            },
                        )
                    },
                )
            }
            entry<NavRoutes.CacheDetail> { route ->
                MediaCacheDetailsScreen(
                    viewModel(key = route.toString()) { MediaCacheDetailsPageViewModel(route.cacheId) },
                    navigationIcon = {
                        BackNavigationIconButton(
                            {
                                wynimeNavigator.popBackStack(route, inclusive = true)
                            },
                        )
                    },
                    Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                )
            }
            entry<NavRoutes.SubjectRelationGraph> { route ->
                val vm = viewModel<SubjectRelationGraphViewModel>(key = "subject-relation-graph-${route.subjectId}") {
                    SubjectRelationGraphViewModel(route.subjectId)
                }
                SubjectRelationGraphScreen(
                    vm,
                    onClickSubject = {
                        wynimeNavigator.navigateSubjectDetails(
                            it.subjectId,
                            SubjectDetailPlaceholder(it.subjectId, it.name, it.nameCn, it.image),
                        )
                    },
                    Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                    navigationIcon = {
                        BackNavigationIconButton({ wynimeNavigator.popBackStack(route, inclusive = true) })
                    },
                )
            }
            entry<NavRoutes.PersonDetail> { route ->
                val vm = viewModel<PersonDetailsViewModel>(key = "person-${route.personId}") {
                    PersonDetailsViewModel(route.personId)
                }
                PersonDetailsScreen(
                    vm,
                    Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                    navigationIcon = {
                        BackNavigationIconButton({ wynimeNavigator.popBackStack(route, inclusive = true) })
                    },
                )
            }
            entry<NavRoutes.CharacterDetail> { route ->
                val vm = viewModel<CharacterDetailsViewModel>(key = "character-${route.characterId}") {
                    CharacterDetailsViewModel(route.characterId)
                }
                CharacterDetailsScreen(
                    vm,
                    Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                    navigationIcon = {
                        BackNavigationIconButton({ wynimeNavigator.popBackStack(route, inclusive = true) })
                    },
                )
            }
            entry<NavRoutes.SubjectCaches> { route ->
                SubjectDownloadsScreen(
                    vm = viewModel(key = route.toString()) { createSubjectDownloadsViewModel(route.subjectId) },
                    onPlay = {
                        wynimeNavigator.navigateEpisodeDetails(
                            it.subjectId,
                            it.episodeId,
                            cacheId = it.id,
                        )
                    },
                    onNavigateDownloadDetail = { wynimeNavigator.navigateCacheDetails(it) },
                    modifier = Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                    navigationIcon = {
                        BackNavigationIconButton(
                            {
                                wynimeNavigator.popBackStack(route, inclusive = true)
                            },
                        )
                    },
                )
            }
            entry<NavRoutes.MatureMain> { route ->
                val navigationLayoutType =
                    WynimeNavigationSuiteDefaults.calculateLayoutType(
                        currentWindowAdaptiveInfo1(),
                    )
                val vm = viewModel { MatureMainViewModel() }
                var currentPage by rememberSaveable { mutableStateOf(route.initialPage) }
                SourceLibraryPage(
                    viewModel = vm,
                    page = currentPage,
                    onNavigateToPage = { currentPage = it },
                    onNavigateToSearch = { wynimeNavigator.navigateMatureSearch() },
                    onNavigateToSettings = { wynimeNavigator.navigateSettings(it) },
                    onClickSubject = { card ->
                        wynimeNavigator.navigateMatureDetail(
                            card.ref.pluginId,
                            card.ref.subjectId,
                            card.title,
                            card.coverUrl,
                        )
                    },
                    onClickContinueWatching = { card ->
                        // 繼續觀看直接續播該集；channel 由播放頁依詳情解析。
                        val episodeId = card.episodeId
                        if (episodeId != null) {
                            wynimeNavigator.navigateMaturePlayer(
                                NavRoutes.MaturePlayer(
                                    pluginId = card.ref.pluginId,
                                    subjectId = card.ref.subjectId,
                                    channelId = "",
                                    episodeId = episodeId,
                                    title = card.title,
                                    episodeTitle = card.episodeText ?: "",
                                    coverUrl = card.coverUrl,
                                ),
                            )
                        } else {
                            wynimeNavigator.navigateMatureDetail(
                                card.ref.pluginId,
                                card.ref.subjectId,
                                card.title,
                                card.coverUrl,
                            )
                        }
                    },
                    cacheContent = {
                        SourceDownloadsPage(windowInsets, { wynimeNavigator.navigateMaturePlayer(it) }) {
                            val card = it.item.card
                            wynimeNavigator.navigateMatureDetail(card.ref.pluginId, card.ref.subjectId, card.title, card.coverUrl)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    navigationLayoutType = navigationLayoutType,
                )
            }
            entry<NavRoutes.MatureSearch> { route ->
                val vm = viewModel(key = route.toString()) {
                    MatureSearchViewModel(initialKeyword = route.keyword)
                }
                SourceSearchPage(
                    viewModel = vm,
                    onNavigateBack = { wynimeNavigator.popBackStack(route, inclusive = true) },
                    onClickSubject = { card ->
                        wynimeNavigator.navigateMatureDetail(
                            card.ref.pluginId,
                            card.ref.subjectId,
                            card.title,
                            card.coverUrl,
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                )
            }
            entry<NavRoutes.MatureDetail> { route ->
                val vm = viewModel(key = route.toString()) {
                    MatureDetailViewModel(
                        card = MatureSubjectCard(
                            ref = MatureSubjectRef(
                                route.pluginId,
                                route.subjectId,
                            ),
                            title = route.title,
                            coverUrl = route.coverUrl,
                        ),
                    )
                }
                SourceDetailsPage(
                    viewModel = vm,
                    onNavigateToPluginStore = {
                        wynimeNavigator.navigateSettings(SettingsTab.MEDIA_SOURCE)
                    },
                    onNavigateBack = { wynimeNavigator.popBackStack(route, inclusive = true) },
                    onNavigateHome = {
                        backStack.filterIsInstance<NavRoutes.MatureMain>().firstOrNull()?.let {
                            wynimeNavigator.popBackStack(it, inclusive = false)
                        }
                    },
                    onClickEpisode = { channel, episode ->
                        wynimeNavigator.navigateMaturePlayer(
                            NavRoutes.MaturePlayer(
                                pluginId = route.pluginId,
                                subjectId = route.subjectId,
                                channelId = channel.id,
                                episodeId = episode.id,
                                title = route.title,
                                episodeTitle = episode.name,
                                coverUrl = route.coverUrl,
                            ),
                        )
                    },
                    onClickDownloadedEpisode = { item ->
                        wynimeNavigator.navigateMaturePlayer(
                            NavRoutes.MaturePlayer(
                                pluginId = item.card.ref.pluginId,
                                subjectId = item.card.ref.subjectId,
                                channelId = item.channel,
                                episodeId = item.episode,
                                title = item.card.title,
                                episodeTitle = item.name,
                                coverUrl = item.card.coverUrl,
                                downloadOnly = true,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                )
            }
            entry<NavRoutes.MaturePlayer> { route ->
                val context = LocalContext.current
                val vm = viewModel(key = route.toString()) {
                    MaturePlayerViewModel(route = route, context = context)
                }
                SourceEpisodePage(
                    viewModel = vm,
                    onNavigateBack = { wynimeNavigator.popBackStack(route, inclusive = true) },
                    modifier = Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                )
            }
            entry<NavRoutes.Schedule> { route ->
                val vm = viewModel { ScheduleViewModel() }
                val presentation by vm.presentationFlow.collectAsStateWithLifecycle()
                ScheduleScreen(
                    presentation,
                    onRetry = { vm.refresh() },
                    onClickItem = {
                        wynimeNavigator.navigateSubjectDetails(
                            it.subjectId,
                            placeholder = SubjectDetailPlaceholder(
                                id = it.subjectId,
                                name = it.subjectOriginalTitle,
                                nameCN = it.subjectTitle,
                                coverUrl = it.imageUrl,
                            ),
                        )
                    },
                    Modifier.fillMaxSize(),
                    windowInsets = windowInsets,
                    navigationIcon = {
                        BackNavigationIconButton(
                            {
                                wynimeNavigator.popBackStack(route, inclusive = true)
                            },
                        )
                    },
                    state = vm.pageState,
                )
            }
        },
    )
}

private fun NavRoutes.SubjectSearch.toQuery(): SubjectSearchQuery {
    return SubjectSearchQuery(
        keywords = keyword ?: "",
        tags = tags,
    )
}
