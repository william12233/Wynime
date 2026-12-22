package com.wynime.app.ui.mature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.MatureFavoriteCategory
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureDetailCache
import com.wynime.app.domain.mature.MatureChannel
import com.wynime.app.domain.mature.MatureEpisode
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSyncer
import com.wynime.app.domain.sourceplugin.SourcePluginRegistry
import com.wynime.app.domain.mature.MatureSubjectDetail
import com.wynime.app.domain.mature.SourceDownload
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.IconButton
import com.wynime.app.ui.foundation.WynimeSpacing
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.layout.currentWindowAdaptiveInfo1
import com.wynime.app.ui.foundation.layout.isWidthAtLeastMedium
import com.wynime.app.ui.foundation.navigation.BackHandler
import com.wynime.app.ui.foundation.widgets.BackNavigationIconButton
import com.wynime.app.ui.foundation.theme.WynimeThemeDefaults
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.mature_detail_favorite
import com.wynime.app.ui.lang.mature_main_page_home
import com.wynime.app.ui.lang.mature_remove_favorite
import com.wynime.app.ui.lang.mature_detail_load_failed
import com.wynime.app.ui.lang.media_source_results_click_retry
import com.wynime.app.ui.lang.mature_detail_no_episodes
import com.wynime.app.ui.lang.subject_details_episodes
import com.wynime.app.ui.lang.subject_details_summary
import com.wynime.app.ui.lang.subject_details_view_all
import com.wynime.app.ui.lang.subject_progress_continue_watching
import com.wynime.app.ui.lang.subject_progress_start_watching
import com.wynime.app.ui.lang.mature_detail_open_plugin_store_install
import com.wynime.app.ui.lang.mature_detail_source_not_installed
import com.wynime.app.ui.subject.details.components.SubjectBlurredBackground
import com.wynime.app.ui.subject.details.components.SubjectDetailsHeaderCompact
import com.wynime.app.ui.subject.details.components.SubjectDetailsHeaderWide
import com.wynime.app.ui.subject.details.components.SubjectPlaybackActions
import com.wynime.app.ui.subject.details.sections.EpisodesRow
import com.wynime.app.ui.subject.details.sections.SectionHeader
import com.wynime.app.ui.subject.details.sections.SectionHeaderActionButton
import com.wynime.app.ui.subject.details.sections.SectionHeaderCacheButton
import com.wynime.app.ui.subject.details.sections.SubjectSummarySection
import com.wynime.app.ui.subject.episode.list.EpisodeListDialog
import com.wynime.app.ui.subject.episode.list.EpisodeListItem
import com.wynime.app.ui.subject.episode.list.EpisodeListUiState
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.topic.UnifiedCollectionType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform

data class MatureDetailUiState(
    val isLoading: Boolean = true,
    val detail: MatureSubjectDetail? = null,
    val loadFailed: Boolean = false,
)

/**
 * 成熟模式作品詳情：封面、收藏、線路與選集。
 * 收藏走成熟模式本地儲存並經同步通道上傳；集數由來源插件提供。
 */
class MatureDetailViewModel(
    val card: MatureSubjectCard,
    private val browseProvider: MatureBrowseProvider = KoinPlatform.getKoin().get(),
    private val libraryRepository: MatureLibraryRepository = KoinPlatform.getKoin().get(),
    private val syncer: MatureSyncer = KoinPlatform.getKoin().get(),
    pluginRegistry: SourcePluginRegistry = KoinPlatform.getKoin().get(),
) : AbstractViewModel() {
    /** 本機是否裝有此作品的來源插件；同步來的收藏可能來自未安裝的來源。 */
    val isSourceInstalled: StateFlow<Boolean> = pluginRegistry.states
        .map { states ->
            states.any { it.installed.manifest.mature && it.installed.id == card.ref.pluginId }
        }
        .stateInBackground(true)
    val downloads = KoinPlatform.getKoin().get<SourceDownloads>()
    val history = libraryRepository.history
    val favorites = libraryRepository.favorites
    val watched = libraryRepository.watched(card.ref)

    fun setWatched(id: String, value: Boolean) {
        launchInBackground { libraryRepository.setWatched(card.ref, id, value) }
    }

    private val _uiState = MutableStateFlow(
        MatureDetailCache.get(card.ref)?.let { cached ->
            MatureDetailUiState(isLoading = false, detail = cached)
        } ?: MatureDetailUiState(),
    )
    val uiState: StateFlow<MatureDetailUiState> = _uiState.asStateFlow()

    init {
        // 進詳情拉取雲端收藏/歷史，收藏狀態與續播進度以最新為準。
        syncer.requestSync()
        load()
    }

    fun retry() {
        _uiState.value = _uiState.value.copy(
            isLoading = _uiState.value.detail == null,
            loadFailed = false,
        )
        load()
    }

    private fun load() {
        launchInBackground {
            val detail = runCatching { browseProvider.subjectDetail(card.ref) }.getOrNull()
            if (detail != null) {
                // 回填收藏/歷史快照（封面 transform 等）並同步。
                runCatching { libraryRepository.refreshSnapshotsFromDetail(detail.card) }
            }
            _uiState.value = if (detail != null) {
                MatureDetailUiState(isLoading = false, detail = detail, loadFailed = false)
            } else {
                // Keep showing cached detail; only fail when nothing to show.
                _uiState.value.copy(isLoading = false, loadFailed = _uiState.value.detail == null)
            }
        }
    }

    fun setFavorite(category: MatureFavoriteCategory?) {
        launchInBackground {
            if (category == null) libraryRepository.removeFavorite(card.ref)
            else libraryRepository.addFavorite(_uiState.value.detail?.card ?: card, category)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SourceDetailsPage(
    viewModel: MatureDetailViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToPluginStore: () -> Unit = {},
    onNavigateHome: () -> Unit,
    onClickEpisode: (channel: MatureChannel, episode: MatureEpisode) -> Unit,
    onClickDownloadedEpisode: (SourceDownload) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WynimeWindowInsets.forPageContent(),
) {
    val card = viewModel.card
    val history by viewModel.history.collectAsStateWithLifecycle(emptyList())
    val last = history.firstOrNull { it.ref == card.ref }
    val favorites by viewModel.favorites.collectAsStateWithLifecycle(emptyList())
    val category = favorites.firstOrNull { it.ref == card.ref }?.category
    val watched by viewModel.watched.collectAsStateWithLifecycle(emptySet())
    val isSourceInstalled by viewModel.isSourceInstalled.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val subject = state.detail?.card ?: card
    val channels = state.detail?.channels.orEmpty().filter { it.episodes.isNotEmpty() }
    var selectedChannelId by rememberSaveable(card.ref.syncKey) { mutableStateOf<String?>(null) }
    var showDownloads by rememberSaveable(card.ref.syncKey) { mutableStateOf(false) }
    var showEpisodes by rememberSaveable(card.ref.syncKey) { mutableStateOf(false) }
    val selectedChannel = channels.firstOrNull { it.id == selectedChannelId }
        ?: channels.firstOrNull { channel -> channel.episodes.any { it.id == last?.episodeId } }
        ?: channels.firstOrNull()
    val episodes = selectedChannel?.episodes.orEmpty()
    val resume = episodes.firstOrNull { it.id == last?.episodeId }
    val resumeProgress = last?.takeIf { resume != null && it.durationMs > 0 }?.let {
        (it.positionMs.toFloat() / it.durationMs.toFloat()).coerceIn(0f, 1f)
    }
    val toggleWatched: (EpisodeListItem) -> Unit = { item ->
        episodes.getOrNull(item.episodeId)?.let { viewModel.setWatched(it.id, it.id !in watched) }
    }
    val episodeItems = remember(episodes, resume, resumeProgress, watched) {
        episodes.mapIndexed { index, episode ->
            EpisodeListItem(
                episodeId = index,
                sort = EpisodeSort(index + 1),
                ep = null,
                name = episode.name,
                nameCn = "",
                collectionType = if (episode.id in watched) UnifiedCollectionType.DONE else UnifiedCollectionType.NOT_COLLECTED,
                isBroadcast = true,
                playProgress = resumeProgress.takeIf { episode.id == resume?.id },
            )
        }
    }
    val detailsScroll = rememberScrollState()
    val backFromDownloads = { showDownloads = false }
    BackHandler(showDownloads, backFromDownloads)
    if (showDownloads) {
        SourceSubjectDownloadsPage(
            card = subject,
            channel = selectedChannel,
            loading = state.isLoading,
            manager = viewModel.downloads,
            onBack = backFromDownloads,
            onPlay = onClickDownloadedEpisode,
            modifier = modifier,
            windowInsets = windowInsets,
        )
        return
    }
    val playEpisode: (MatureEpisode) -> Unit = { episode ->
        selectedChannel?.let { onClickEpisode(it, episode) }
    }
    if (showEpisodes && episodeItems.isNotEmpty()) {
        EpisodeListDialog(
            state = EpisodeListUiState(subject.title, episodeItems, emptyList()),
            onDismissRequest = { showEpisodes = false },
            onCacheClick = {
                showEpisodes = false
                showDownloads = true
            },
            onEpisodeClick = { item ->
                showEpisodes = false
                episodes.getOrNull(item.episodeId)?.let(playEpisode)
            },
            onCollectionUpdate = toggleWatched,
        )
    }
    val background = WynimeThemeDefaults.pageContentBackgroundColor
    Scaffold(
        modifier = modifier,
        containerColor = background,
        contentWindowInsets = windowInsets,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    Row {
                        BackNavigationIconButton(onNavigateBack)
                        IconButton(onNavigateHome) { Icon(Icons.Rounded.Home, stringResource(Lang.mature_main_page_home)) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().verticalScroll(detailsScroll)) {
            Box {
                SubjectBlurredBackground(
                    coverImageUrl = subject.coverUrl,
                    modifier = Modifier.matchParentSize(),
                    backgroundColor = background,
                    cover = if (subject.coverTransform != null) ({ SourceCover(subject) }) else null,
                )
                val title: @Composable () -> Unit = { Text(subject.title, Modifier.semantics { heading() }) }
                val cover: @Composable () -> Unit = { SourceCover(subject) }
                val tags: @Composable () -> Unit = {
                    state.detail?.tags?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" · ")) }
                }
                val info: @Composable () -> Unit = { subject.episodeText?.let { Text(it) } }
                val favorite: @Composable () -> Unit = {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(
                            onClick = { open = true },
                            modifier = Modifier.testTag("mature_detail_favorite_button"),
                        ) {
                            Icon(if (category != null) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null)
                            Text(category?.label() ?: stringResource(Lang.mature_detail_favorite))
                        }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            MatureFavoriteCategory.entries.forEach { choice ->
                                DropdownMenuItem(
                                    text = { Text(choice.label()) },
                                    onClick = { open = false; viewModel.setFavorite(choice) },
                                    enabled = category != choice,
                                )
                            }
                            if (category != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Lang.mature_remove_favorite)) },
                                    onClick = { open = false; viewModel.setFavorite(null) },
                                )
                            }
                        }
                    }
                }
                val headerModifier = Modifier.padding(
                    start = WynimeSpacing.lg,
                    end = WynimeSpacing.lg,
                    top = padding.calculateTopPadding(),
                )
                if (currentWindowAdaptiveInfo1().isWidthAtLeastMedium) {
                    SubjectDetailsHeaderWide(
                        subject.coverUrl, title, { tags() }, info, favorite, {}, {}, {},
                        modifier = headerModifier, cover = cover,
                    )
                } else {
                    SubjectDetailsHeaderCompact(
                        subject.coverUrl, title, title, tags, info, favorite, {}, {}, {},
                        modifier = headerModifier, cover = cover,
                    )
                }
            }
            if (episodes.isNotEmpty()) {
                SubjectPlaybackActions(
                    onShowEpisodeList = { showEpisodes = true },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = WynimeSpacing.lg, vertical = WynimeSpacing.sm),
                ) {
                    Button(
                        onClick = { playEpisode(resume ?: episodes.first()) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (resume == null) stringResource(Lang.subject_progress_start_watching)
                            else stringResource(Lang.subject_progress_continue_watching, resume.name),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            when {
                state.isLoading -> Box(
                    Modifier.fillMaxWidth().padding(vertical = WynimeSpacing.xxl),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
                state.loadFailed -> Column(Modifier.padding(WynimeSpacing.lg)) {
                    Text(
                        if (isSourceInstalled) {
                            stringResource(Lang.mature_detail_load_failed)
                        } else {
                            stringResource(Lang.mature_detail_source_not_installed)
                        },
                        modifier = Modifier.testTag("mature_detail_load_failed"),
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (isSourceInstalled) {
                        Button(onClick = { viewModel.retry() }) {
                            Text(stringResource(Lang.media_source_results_click_retry))
                        }
                    } else {
                        Button(
                            onClick = onNavigateToPluginStore,
                            modifier = Modifier.testTag("mature_detail_open_plugin_store"),
                        ) {
                            Text(stringResource(Lang.mature_detail_open_plugin_store_install))
                        }
                    }
                }
                else -> {
                    if (channels.size > 1) {
                        FlowRow(
                            Modifier.padding(horizontal = WynimeSpacing.lg),
                            horizontalArrangement = Arrangement.spacedBy(WynimeSpacing.sm),
                        ) {
                            channels.forEach { channel ->
                                FilterChip(
                                    selected = channel.id == selectedChannel?.id,
                                    onClick = { selectedChannelId = channel.id },
                                    label = { Text(channel.name) },
                                    modifier = Modifier.testTag("mature_channel_${channel.id}"),
                                )
                            }
                        }
                    }
                    if (episodeItems.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(WynimeSpacing.md)) {
                            SectionHeader(
                                stringResource(Lang.subject_details_episodes),
                                Modifier.padding(horizontal = WynimeSpacing.lg),
                            ) {
                                SectionHeaderCacheButton({ showDownloads = true }, showLabel = false)
                                SectionHeaderActionButton({ showEpisodes = true }) {
                                    Text(subject.episodeText ?: stringResource(Lang.subject_details_view_all))
                                }
                            }
                            EpisodesRow(
                                episodes = episodeItems,
                                currentEpisodeId = episodeItems.firstOrNull {
                                    episodes[it.episodeId].id == resume?.id
                                }?.episodeId,
                                onEpisodeClick = { episodes.getOrNull(it.episodeId)?.let(playEpisode) },
                                onEpisodeLongClick = toggleWatched,
                                modifier = Modifier.testTag("mature_episode_list"),
                                contentPadding = PaddingValues(horizontal = WynimeSpacing.lg),
                            )
                        }
                    } else {
                        Text(
                            stringResource(Lang.mature_detail_no_episodes),
                            modifier = Modifier.padding(WynimeSpacing.lg).testTag("mature_detail_no_episodes"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.detail?.description?.takeIf { it.isNotBlank() }?.let {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = WynimeSpacing.lg, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(WynimeSpacing.sm),
                        ) {
                            Text(stringResource(Lang.subject_details_summary), style = MaterialTheme.typography.titleMedium)
                            SubjectSummarySection(it)
                        }
                    }
                }
            }
            Spacer(Modifier.height(padding.calculateBottomPadding()))
        }
    }
}
