package com.wynime.app.ui.subject.episode

import androidx.annotation.UiThread
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.paging.cachedIn
import androidx.paging.map
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.wynime.app.data.models.comment.CommentReportTargetType
import com.wynime.app.data.models.episode.displayName
import com.wynime.app.data.models.episode.nameOrNameCn
import com.wynime.app.data.models.episode.renderEpisodeEp
import com.wynime.app.data.models.preference.VideoEnhancementDefaultMode
import com.wynime.app.data.models.preference.VideoScaffoldConfig
import com.wynime.app.data.models.preference.parseMpvOptions
import com.wynime.app.data.models.subject.SubjectInfo
import com.wynime.app.data.models.subject.SubjectProgressInfo
import com.wynime.app.data.models.subject.nameCnOrName
import com.wynime.app.data.models.subject.nameOrNameCn
import com.wynime.app.data.models.player.playProgressByEpisodeId
import com.wynime.app.data.network.WynimeCommentReportService
import com.wynime.app.data.repository.RepositoryException
import com.wynime.app.data.repository.RepositoryNetworkException
import com.wynime.app.data.repository.RepositoryServiceUnavailableException
import com.wynime.app.data.repository.episode.EpisodeCatalogRepository
import com.wynime.app.data.repository.episode.EpisodeCollectionRepository
import com.wynime.app.data.repository.episode.EpisodeCommentRepository
import com.wynime.app.data.repository.player.EpisodePlayHistoryRepository
import com.wynime.app.data.repository.subject.GetEpisodeTypeFiltersUseCase
import com.wynime.app.data.repository.subject.SetSubjectCollectionTypeOrDeleteUseCase
import com.wynime.app.data.repository.user.SettingsRepository
import com.wynime.app.domain.comment.PostCommentUseCase
import com.wynime.app.domain.episode.EpisodeFetchSelectPlayState
import com.wynime.app.domain.episode.EpisodeSession
import com.wynime.app.domain.episode.GetSubjectRecommendationUseCase
import com.wynime.app.domain.episode.SetEpisodeCollectionTypeUseCase
import com.wynime.app.domain.episode.SubjectEpisodeInfoBundle
import com.wynime.app.domain.episode.UnsafeEpisodeSessionApi
import com.wynime.app.domain.episode.episodeIdFlow
import com.wynime.app.domain.episode.getCurrentEpisodeId
import com.wynime.app.domain.episode.infoBundleFlow
import com.wynime.app.domain.episode.mediaSelectorFlow
import com.wynime.app.domain.foundation.LoadError
import com.wynime.app.domain.media.DroppedFileMedia
import com.wynime.app.domain.media.cache.EpisodeCacheStatus
import com.wynime.app.domain.media.cache.GetMediaCacheUseCase
import com.wynime.app.domain.media.cache.MediaCacheState
import com.wynime.app.domain.media.download.MediaDownloadManager
import com.wynime.app.domain.media.download.MediaDownload
import com.wynime.app.domain.media.fetch.MediaSourceManager
import com.wynime.app.domain.media.fetch.MediaSourceResultsFilterer
import com.wynime.app.domain.media.resolver.MediaResolver
import com.wynime.app.domain.mediasource.GetPreferredWebMediaSourceUseCase
import com.wynime.app.domain.mediasource.instance.GetMediaSourceInstancesUseCase
import com.wynime.app.domain.mediasource.web.captcha.WebSessionManager
import com.wynime.app.domain.player.CacheProgressProvider
import com.wynime.app.domain.player.VideoLoadingState
import com.wynime.app.domain.player.extension.AnalyticsExtension
import com.wynime.app.domain.player.extension.AutoSelectExtension
import com.wynime.app.domain.player.extension.MarkAsWatchedExtension
import com.wynime.app.domain.player.extension.ObserveWebMediaSourcePreferenceExtension
import com.wynime.app.domain.player.extension.PlaybackSpeedExtension
import com.wynime.app.domain.player.extension.RememberPlayProgressExtension
import com.wynime.app.domain.player.extension.SaveMediaPreferenceExtension
import com.wynime.app.domain.player.extension.SwitchMediaOnPlayerErrorExtension
import com.wynime.app.domain.player.extension.SwitchNextEpisodeExtension
import com.wynime.app.domain.settings.GetMediaSelectorSettingsUseCase
import com.wynime.app.domain.usecase.GlobalKoin
import com.wynime.app.platform.Context
import com.wynime.app.ui.comment.BangumiCommentSticker
import com.wynime.app.ui.comment.CommentEditorState
import com.wynime.app.ui.comment.CommentMapperContext
import com.wynime.app.ui.comment.CommentMapperContext.parseToUIComment
import com.wynime.app.ui.comment.CommentMapperContext.toCommentVoteValue
import com.wynime.app.ui.comment.CommentReportState
import com.wynime.app.ui.comment.CommentState
import com.wynime.app.ui.comment.EditCommentSticker
import com.wynime.app.ui.comment.UICommentSource
import com.wynime.app.ui.comment.reportSnapshotText
import com.wynime.app.ui.comment.toDataReason
import com.wynime.app.ui.episode.PlayingEpisodeSummary
import com.wynime.app.ui.episode.share.MediaShareData
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.HasBackgroundScope
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.foundation.lists.PaginatedGroup
import com.wynime.app.ui.foundation.stateOf
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.subject_episode_details_refresh_failed
import com.wynime.app.ui.mediafetch.MediaSelectorState
import com.wynime.app.ui.mediafetch.MediaSelectorLocalCacheOption
import com.wynime.app.ui.mediafetch.MediaSourceInfoProvider
import com.wynime.app.ui.mediaselect.summary.MediaSelectorSummary
import com.wynime.app.ui.mediaselect.summary.MediaSelectorSummaryStateProducer
import com.wynime.app.ui.mediaselect.summary.selectedMaybeExcludedMediaFlow
import com.wynime.app.ui.subject.AiringLabelState
import com.wynime.app.ui.subject.collection.components.EditableSubjectCollectionTypeState
import com.wynime.app.ui.subject.details.state.SubjectDetailsStateFactory
import com.wynime.app.ui.subject.details.state.SubjectDetailsStateLoader
import com.wynime.app.ui.subject.episode.details.EpisodeCarouselState
import com.wynime.app.ui.subject.episode.details.EpisodeDetailsState
import com.wynime.app.ui.subject.episode.details.EpisodeRecommendationsState
import com.wynime.app.ui.subject.episode.statistics.VideoStatistics
import com.wynime.app.ui.subject.episode.statistics.VideoStatisticsCollector
import com.wynime.app.ui.subject.episode.video.PlayerSkipOpEdState
import com.wynime.app.ui.subject.episode.video.sidesheet.EpisodeSelectorState
import com.wynime.app.ui.user.SelfInfoStateProducer
import com.wynime.app.ui.user.SelfInfoUiState
import com.wynime.app.videoplayer.player.applyMpvOptions
import com.wynime.app.videoplayer.player.isMpv
import com.wynime.app.videoplayer.ui.ControllerVisibility
import com.wynime.app.videoplayer.ui.PlayerControllerState
import com.wynime.app.videoplayer.videoenhancement.VideoEnhancementMode
import com.wynime.app.videoplayer.videoenhancement.createVideoEnhancementController
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.PackedDate
import com.wynime.datasources.api.source.MediaFetchRequest
import com.wynime.datasources.api.topic.isDoneOrDropped
import com.wynime.utils.coroutines.SingleTaskExecutor
import com.wynime.utils.coroutines.flows.FlowRestarter
import com.wynime.utils.coroutines.flows.combine as combinePageFlows
import com.wynime.utils.coroutines.flows.flowOfEmptyList
import com.wynime.utils.coroutines.flows.flowOfNull
import com.wynime.utils.coroutines.flows.restartable
import com.wynime.utils.coroutines.sampleWithInitial
import com.wynime.utils.io.SystemPath
import com.wynime.utils.logging.info
import com.wynime.utils.logging.warn
import org.koin.core.Koin
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.openani.mediamp.InternalMediampApi
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.MediampPlayerFactory
import org.openani.mediamp.features.PlaybackSpeed
import org.openani.mediamp.features.chapters
import org.openani.mediamp.metadata.Chapter
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import com.wynime.app.data.models.episode.EpisodeInfo

private const val OP_ED_AUTO_SKIP_BASE_SAMPLE_INTERVAL_MILLIS = 1_000L

private enum class CachePlaybackState {
    CHECKING,
    PLAYING,
    LOCAL_ERROR,
    ONLINE_SOURCES,
}

private data class LocalCacheSelectorPageState(
    val options: List<MediaSelectorLocalCacheOption>,
    val selectedCacheId: String?,
    val onlineQueryEnabled: Boolean,
    val isChecking: Boolean,
)

private fun opEdAutoSkipSampleIntervalMillis(playbackSpeed: Float): Long {
    val effectiveSpeed = playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
    return (OP_ED_AUTO_SKIP_BASE_SAMPLE_INTERVAL_MILLIS / effectiveSpeed).toLong().coerceAtLeast(1L)
}

internal fun playerOverlayVideoLoadingState(
    playerState: VideoLoadingState,
    autoSelectInProgress: Boolean,
    onlineSourceMode: Boolean,
): VideoLoadingState =
    if (playerState == VideoLoadingState.Initial && autoSelectInProgress && onlineSourceMode) {
        VideoLoadingState.AutoSelectingSource
    } else {
        playerState
    }

@Stable
data class EpisodePageState(
    val selfInfo: SelfInfoUiState,
    val mediaSelectorState: MediaSelectorState?,
    val localCacheOptions: List<MediaSelectorLocalCacheOption>,
    val selectedLocalCacheId: String?,
    val onlineSourceQueryEnabled: Boolean,
    val isCheckingLocalCache: Boolean,
    val subjectPresentation: SubjectPresentation,
    val episodePresentation: EpisodePresentation,
    val isLoading: Boolean = false,
    val loadError: EpisodePageLoadError? = null,
    val isPlaceholder: Boolean = false,
    val playingEpisodeSummary: PlayingEpisodeSummary?,
    val mediaSelectorSummary: MediaSelectorSummary,
    val fetchRequest: MediaFetchRequest?,
    val shareData: MediaShareData,
)

sealed class EpisodePageLoadError {

    data class SubjectError(
        val loadError: LoadError,
        val isPlayingLocalCache: Boolean = false,
    ) : EpisodePageLoadError()

    data class SeriesError(
        val loadError: LoadError,
    ) : EpisodePageLoadError()
}

@Stable
open class EpisodeViewModel(
    val subjectId: Int,
    private val initialEpisodeId: Int,
    initialIsFullscreen: Boolean = false,
    context: Context,
    private val initialCacheId: String? = null,
    val getCurrentDate: () -> PackedDate = { PackedDate.now() },
    private val koin: Koin = GlobalKoin,
) : KoinComponent, AbstractViewModel(), HasBackgroundScope {

    private val playerStateFactory: MediampPlayerFactory<*> by inject()
    private val episodeCollectionRepository: EpisodeCollectionRepository by inject()
    private val episodeCatalogRepository: EpisodeCatalogRepository by inject()
    private val getEpisodeTypeFilters: GetEpisodeTypeFiltersUseCase by inject()
    private val downloadManager: MediaDownloadManager by inject()
    private val getMediaCacheUseCase: GetMediaCacheUseCase by inject()
    private val initialCachePlaybackStarted = atomic(false)
    private var cachePlaybackJob: Job? = null
    private val cachePlaybackMutex = Mutex()
    private val cachePlaybackState = MutableStateFlow(CachePlaybackState.CHECKING)
    private val localCacheOptions = MutableStateFlow<List<MediaSelectorLocalCacheOption>>(emptyList())
    private val selectedLocalCacheId = MutableStateFlow<String?>(null)
    private val onlineSourceQueryEnabled = MutableStateFlow(false)
    private val downloadPreference = compareByDescending<MediaDownload> { it.id == initialCacheId }
        .thenByDescending { it.metadata.creationTime }
        .thenBy { it.id }
    private val settingsRepository: SettingsRepository by inject()
    private val episodePlayHistoryRepository: EpisodePlayHistoryRepository by inject()
    private val mediaSourceManager: MediaSourceManager by inject()
    private val episodeCommentRepository: EpisodeCommentRepository by inject()
    private val commentReportService: WynimeCommentReportService by inject()
    private val subjectDetailsStateFactory: SubjectDetailsStateFactory by inject()
    private val postCommentUseCase: PostCommentUseCase by inject()
    private val getMediaSelectorSettings: GetMediaSelectorSettingsUseCase by inject()
    private val getMediaSourceInstances: GetMediaSourceInstancesUseCase by inject()
    val setEpisodeCollectionType: SetEpisodeCollectionTypeUseCase by inject()
    private val getSubjectRecommendations: GetSubjectRecommendationUseCase by inject()
    private val setSubjectCollectionTypeOrDeleteUseCase: SetSubjectCollectionTypeOrDeleteUseCase by inject()
    private val getPreferredWebMediaSource: GetPreferredWebMediaSourceUseCase by inject()
    private val webSessionManager: WebSessionManager by inject()

    protected open val isAutoSkipOpEdAllowed: Boolean get() = true

    private val tasker = SingleTaskExecutor(backgroundScope.coroutineContext)

    val player: MediampPlayer = playerStateFactory
        .create(context, backgroundScope.coroutineContext)
        .apply {
            if (!isMpv()) return@apply

            runBlocking { applyCustomOptions() }
        }

    val videoEnhancement = createVideoEnhancementController(
        player,
        settingsRepository.playerKernelConfig.flow,
        backgroundScope.coroutineContext,
    )

    private val playbackSpeedOverride = MutableStateFlow<Float?>(null)

    private val playbackSpeedFlow: Flow<Float> = combine(
        settingsRepository.videoScaffoldConfig.flow,
        playbackSpeedOverride,
    ) { config, override ->
        override ?: config.playbackSpeed
    }.distinctUntilChanged()

    @OptIn(UnsafeEpisodeSessionApi::class)
    protected val fetchPlayState = EpisodeFetchSelectPlayState(
        subjectId, initialEpisodeId, player, backgroundScope,
        extensions = listOf(
            AnalyticsExtension,
            PlaybackSpeedExtension.Factory(playbackSpeedFlow),
            RememberPlayProgressExtension,
            MarkAsWatchedExtension,
            SwitchNextEpisodeExtension.Factory(
                getNextEpisode = { currentEpisodeId -> episodeSelectorState.nextEpisodeAfter(currentEpisodeId)?.episodeId },
            ),
            SwitchMediaOnPlayerErrorExtension,
            AutoSelectExtension,
            SaveMediaPreferenceExtension,
            ObserveWebMediaSourcePreferenceExtension,
        ),
        koin,
        sharingStarted = SharingStarted.WhileSubscribed(5_000),
        analyticsContext = object : EpisodeFetchSelectPlayState.AnalyticsContext {
            override suspend fun isFullscreen(): Boolean? {
                return withContext(Dispatchers.Main) { this@EpisodeViewModel.isFullscreen }
            }
        },
        mediaFetchInitiallyEnabled = false,
    )

    val mediaResolver: MediaResolver get() = fetchPlayState.playerSession.mediaResolver

    @UnsafeEpisodeSessionApi
    private val episodeIdFlow get() = fetchPlayState.episodeIdFlow

    @UnsafeEpisodeSessionApi
    private val subjectEpisodeInfoBundleFlow: Flow<SubjectEpisodeInfoBundle?> get() = fetchPlayState.infoBundleFlow

    @OptIn(UnsafeEpisodeSessionApi::class)
    private val remoteSubject = subjectEpisodeInfoBundleFlow.filterNotNull()
        .map { it.subjectCollectionInfo }
        .distinctUntilChanged()
        .stateIn(backgroundScope, SharingStarted.Eagerly, null)

    @UnsafeEpisodeSessionApi
    protected val subjectCollectionFlow = remoteSubject.filterNotNull()

    @OptIn(UnsafeEpisodeSessionApi::class)
    private val subjectInfoFlow = subjectCollectionFlow.map { it.subjectInfo }.distinctUntilChanged()

    @UnsafeEpisodeSessionApi
    private val episodeCollectionFlow = subjectEpisodeInfoBundleFlow.map { it?.episodeCollectionInfo }
        .distinctUntilChanged()

    private val downloadedEpisodes = downloadManager.downloadsForSubject(subjectId)
        .map { downloads ->
            downloads.filter { it.metadata.episodeId.toIntOrNull() != null }
                .sortedWith(downloadPreference)
        }
        .stateIn(backgroundScope, SharingStarted.Eagerly, emptyList())

    private val cachedEpisodes = downloadedEpisodes.flatMapLatest { downloads ->
        if (downloads.isEmpty()) return@flatMapLatest flowOfEmptyList()
        combine(downloads.map { download ->
            combine(download.cache.state, download.cache.canPlay) { state, canPlay ->
                download.metadata.takeIf { state == MediaCacheState.COMPLETED && canPlay }
            }.catch { error ->
                logger.warn(error) { "Could not read download ${download.id}" }
                emit(null)
            }
        }) { options ->
            options.filterNotNull().distinctBy { it.episodeId.toInt() }
        }
    }.distinctUntilChanged().stateIn(backgroundScope, SharingStarted.Eagerly, emptyList())

    private val publicEpisodeCatalog = episodeCatalogRepository.catalogFlow(subjectId)
    private val localEpisodeCatalog = episodeCollectionRepository.cachedCatalogFlow(subjectId)
    private val episodeCatalogRefresh = MutableStateFlow(EpisodeCatalogStatus(loading = true))
    private val episodeCatalogRefreshMutex = Mutex()

    protected val episodeCollectionsFlow = combine(
        publicEpisodeCatalog, localEpisodeCatalog, cachedEpisodes, getEpisodeTypeFilters(),
    ) { catalog, local, downloads, filters ->
        mergeEpisodeCatalog(local.episodes, catalog?.episodes.orEmpty(), downloads, filters)
    }.stateIn(backgroundScope, SharingStarted.Eagerly, emptyList())

    private val episodeCatalogStatus = combine(
        publicEpisodeCatalog, localEpisodeCatalog, episodeCatalogRefresh,
    ) { public, local, refresh ->
        if (public != null || local.isComplete) {
            refresh.copy(loading = false, hasError = false)
        } else {
            refresh
        }
    }.produceState(EpisodeCatalogStatus(loading = true))

    private fun refreshEpisodeCatalog(force: Boolean = false) {
        launchInBackground {
            if (!episodeCatalogRefreshMutex.tryLock()) return@launchInBackground
            try {
                episodeCatalogRefresh.value = EpisodeCatalogStatus(loading = true)
                episodeCatalogRepository.refresh(subjectId, force)
                episodeCatalogRefresh.value = EpisodeCatalogStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(e) { "Could not refresh the episode catalog for $subjectId" }
                episodeCatalogRefresh.value = EpisodeCatalogStatus(hasError = true)
            } finally {
                episodeCatalogRefreshMutex.unlock()
            }
        }
    }

    private fun retryEpisodeCatalog() = refreshEpisodeCatalog(force = true)

    @UnsafeEpisodeSessionApi
    private val episodeInfoFlow = episodeCollectionFlow.map { it?.episodeInfo }.distinctUntilChanged()

    val playerControllerState = PlayerControllerState(ControllerVisibility.Invisible)
    private val mediaSourceInfoProvider: MediaSourceInfoProvider = MediaSourceInfoProvider(
        getSourceInfoFlow = { mediaSourceManager.infoFlowByMediaSourceId(it) },
    )

    val cacheProgressInfoFlow = CacheProgressProvider(
        player, backgroundScope,
        prefetchProgress = fetchPlayState.playerSession.prefetchController.prefetchProgress,
    ).cacheProgressInfoFlow

    @OptIn(UnsafeEpisodeSessionApi::class)
    val videoStatisticsFlow: Flow<VideoStatistics> = VideoStatisticsCollector(
        fetchPlayState.mediaSelectorFlow,
        fetchPlayState.playerSession.videoLoadingState,
        player,
        mediaSourceInfoProvider,
        mediaSourceLoading = fetchPlayState.episodeSessionFlow.flatMapLatest { it.mediaSourceLoadingFlow },
        backgroundScope,
    ).videoStatisticsFlow

    val episodeVideoLoadingStateFlow: Flow<VideoLoadingState> = combine(
        fetchPlayState.playerSession.videoLoadingState,
        fetchPlayState.mediaAutoSelectInProgressFlow,
        cachePlaybackState,
    ) { playerState, autoSelectInProgress, playbackState ->
        playerOverlayVideoLoadingState(
            playerState,
            autoSelectInProgress = autoSelectInProgress,
            onlineSourceMode = playbackState == CachePlaybackState.ONLINE_SOURCES,
        )
    }.distinctUntilChanged()

    val videoScaffoldConfig: VideoScaffoldConfig by settingsRepository.videoScaffoldConfig
        .flow.produceState(VideoScaffoldConfig.Default)

    val playbackSpeedRange: ClosedFloatingPointRange<Float>
        get() = videoScaffoldConfig.minPlaybackSpeed..videoScaffoldConfig.maxPlaybackSpeed

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeedOverride.value = speed
        launchInBackground {
            if (settingsRepository.videoScaffoldConfig.flow.first().rememberPlaybackSpeed) {
                settingsRepository.videoScaffoldConfig.update {
                    copy(playbackSpeed = speed)
                }
            }
        }
    }

    var desktopAlwaysOnTopSetByPlayer: Boolean = false

    val playerVolumeFlow: Flow<VideoScaffoldConfig.PlayerVolume> =
        settingsRepository.videoScaffoldConfig.flow.map { it.playerVolume }

    private val selfInfoFlow = SelfInfoStateProducer(koin = getKoin()).flow

    private val recommendationRestarter = FlowRestarter()
    private val recommendations = MutableStateFlow(EpisodeRecommendationsState())

    @OptIn(UnsafeEpisodeSessionApi::class)
    private suspend fun loadRecommendations() {
        remoteSubject.map { it?.subjectInfo?.takeIf { info -> info.tags.isNotEmpty() } }
            .distinctUntilChangedBy { it?.tags }
            .restartable(recommendationRestarter)
            .collectLatest { subject ->
                val previous = recommendations.value.items
                recommendations.value = EpisodeRecommendationsState(items = previous)
                try {
                    val items = withTimeoutOrNull(15.seconds) {
                        if (subject == null) getSubjectRecommendations(subjectId) else getSubjectRecommendations(subject)
                    } ?: throw RepositoryNetworkException("Episode recommendations timed out")
                    recommendations.value = EpisodeRecommendationsState(items = items.ifEmpty { previous }, isLoading = false)
                } catch (e: Exception) {
                    val failure = RepositoryException.wrapOrThrowCancellation(e)
                    recommendations.value = EpisodeRecommendationsState(
                        items = previous,
                        isLoading = false,
                        error = LoadError.fromException(failure),
                    )
                }
            }
    }

    @OptIn(UnsafeEpisodeSessionApi::class)
    val episodeDetailsState: EpisodeDetailsState = run {
        EpisodeDetailsState(
            subjectInfo = combine(remoteSubject, downloadedEpisodes) { remote, downloads ->
                remote?.subjectInfo ?: downloads.firstOrNull()?.metadata?.toSubjectInfo(subjectId) ?: SubjectInfo.Empty
            }.produceState(SubjectInfo.Empty),
            airingLabelState = AiringLabelState(
                subjectCollectionFlow.map { it.airingInfo }.produceState(null),
                subjectCollectionFlow.map {
                    SubjectProgressInfo.compute(it.subjectInfo, it.episodes, getCurrentDate(), it.recurrence)
                }
                    .produceState(null),
            ),
            recommendations = recommendations.produceState(),
            subjectDetailsStateLoader = SubjectDetailsStateLoader(subjectDetailsStateFactory, backgroundScope),
            onRetryRecommendations = recommendationRestarter::restart,
            episodeCatalogStatus = episodeCatalogStatus,
            onRetryEpisodeCatalog = ::retryEpisodeCatalog,
        )
    }

    @OptIn(UnsafeEpisodeSessionApi::class)
    val episodeGroups = episodeCollectionsFlow.map { episodes ->
        episodes.chunked(100).mapIndexed { groupIndex, chunk ->
            val startItemIndex = groupIndex * 100
            val startEp = groupIndex * 100 + 1
            val endEp = startEp + chunk.size - 1
            PaginatedGroup(
                title = "第 $startEp-$endEp 话",
                items = chunk,
                startIndex = startItemIndex,
                groupIndex = groupIndex,
            )
        }
    }.produceState(emptyList())

    @OptIn(UnsafeEpisodeSessionApi::class)
    val episodeCarouselState: EpisodeCarouselState = run {
        val episodeCacheStatusListState by episodeCollectionsFlow.flatMapLatest { list ->
            if (list.isEmpty()) {
                return@flatMapLatest flowOfEmptyList()
            }
            combine(
                list.map { collection ->
                    downloadManager.downloadStatusForEpisode(subjectId, collection.episodeId).map {
                        collection.episodeId to it
                    }
                },
            ) {
                it.toList()
            }
        }.produceState(emptyList())

        val playProgressByEpisodeId by episodeCollectionsFlow
            .map { list -> list.map { it.episodeId } }
            .distinctUntilChanged()
            .flatMapLatest { episodeIds -> episodePlayHistoryRepository.flowByEpisodeIds(episodeIds) }
            .map { it.playProgressByEpisodeId() }
            .produceState(emptyMap())

        val collectionButtonEnabled = MutableStateFlow(false)
        EpisodeCarouselState(
            episodes = episodeCollectionsFlow.produceState(emptyList()),
            playProgress = { playProgressByEpisodeId[it.episodeId] },
            playingEpisode = episodeIdFlow.combine(episodeCollectionsFlow) { id, collections ->
                collections.firstOrNull { it.episodeId == id }
            }.produceState(null),
            cacheStatus = {
                episodeCacheStatusListState.firstOrNull { status ->
                    status.first == it.episodeInfo.episodeId
                }?.second ?: EpisodeCacheStatus.NotCached
            },
            onSelect = {
                launchInBackground {
                    switchEpisode(it.episodeInfo.episodeId)
                }
            },
            onChangeCollectionType = { episode, it ->
                collectionButtonEnabled.value = false
                launchInBackground {
                    try {
                        episodeCollectionRepository.changeKnownEpisodeCollectionType(subjectId, episode.episodeInfo, it)
                    } finally {
                        collectionButtonEnabled.value = true
                    }
                }
            },
            backgroundScope = backgroundScope,
            groupsState = episodeGroups,
        )
    }

    @OptIn(UnsafeEpisodeSessionApi::class)
    val editableSubjectCollectionTypeState: EditableSubjectCollectionTypeState =
        EditableSubjectCollectionTypeState(
            selfCollectionTypeFlow = subjectCollectionFlow
                .map { it.collectionType },
            hasAnyUnwatched = {
                val collections =
                    episodeCollectionsFlow.firstOrNull() ?: return@EditableSubjectCollectionTypeState true
                collections.any { !it.collectionType.isDoneOrDropped() }
            },
            onSetSelfCollectionType = { setSubjectCollectionTypeOrDeleteUseCase(subjectId, it) },
            onSetAllEpisodesWatched = {
                episodeCollectionRepository.setAllEpisodesWatched(subjectId)
            },
            backgroundScope = backgroundScope,
            subjectId = subjectId,
        )

    var isFullscreen: Boolean by mutableStateOf(initialIsFullscreen)
    var sidebarVisible: Boolean by mutableStateOf(true)
    val commentLazyGirdState: LazyGridState = LazyGridState()

    @OptIn(UnsafeEpisodeSessionApi::class)
    val episodeSelectorState: EpisodeSelectorState = EpisodeSelectorState(
        itemsFlow = combine(episodeCollectionsFlow, remoteSubject, cachedEpisodes) { episodes, subject, cached ->
            val downloadedIds = cached.mapTo(mutableSetOf()) { it.episodeId.toInt() }
            episodes.map { episode ->
                val downloaded = episode.episodeId in downloadedIds
                val item = episode.toPresentation(subject?.recurrence)
                item.copy(isKnownBroadcast = item.isKnownBroadcast || downloaded, isDownloaded = downloaded)
            }
        },
        onSelect = { item ->
            launchInBackground { switchEpisode(item.episodeId) }
        },
        currentEpisodeId = episodeIdFlow,
        parentCoroutineContext = backgroundScope.coroutineContext,
        catalogStatus = episodeCatalogStatus,
        onRetry = ::retryEpisodeCatalog,
    )

    fun toggleEpisodeWatched(episodeId: Int, onNotCollected: () -> Unit, onError: (LoadError) -> Unit) {
        val episode = episodeCollectionsFlow.value.firstOrNull { it.episodeId == episodeId } ?: return
        launchInBackground {
            try {
                if (!episodeCollectionRepository.toggleEpisodeWatched(subjectId, episode.episodeInfo)) {
                    withContext(Dispatchers.Main) { onNotCollected() }
                }
            } catch (e: Exception) {
                val error = LoadError.fromException(RepositoryException.wrapOrThrowCancellation(e))
                withContext(Dispatchers.Main) { onError(error) }
            }
        }
    }

    private val commentStateRestarter = FlowRestarter()
    private val commentLoadFailureChannel = Channel<Throwable>(Channel.BUFFERED)

    @OptIn(UnsafeEpisodeSessionApi::class)
    val episodeCommentsPager = episodeIdFlow
        .restartable(commentStateRestarter)
        .flatMapLatest { episodeId ->
            episodeCommentRepository.subjectEpisodeCommentsPager(
                episodeId.toLong(),

                onBangumiUnavailable = {
                    commentLoadFailureChannel.trySend(
                        RepositoryServiceUnavailableException("Bangumi episode comments unavailable"),
                    )
                },
            )
        }.cachedIn(backgroundScope)

    @OptIn(UnsafeEpisodeSessionApi::class)
    val episodeCommentState: CommentState = CommentState(
        list = episodeCommentsPager.map { page -> page.map { it.parseToUIComment() } }.cachedIn(backgroundScope),
        countState = stateOf(null),
        onSubmitCommentReaction = { comment, value, selected ->

            if (comment.source == UICommentSource.WYNIME) {
                episodeCommentRepository.submitReaction(

                    episodeId = comment.episodeId ?: episodeIdFlow.first().toLong(),
                    commentId = comment.sourceCommentId,
                    value = value,
                    selected = selected,
                )
            }
        },
        backgroundScope = backgroundScope,
        commentLoadFailures = commentLoadFailureChannel.receiveAsFlow(),
        onSubmitCommentVote = { comment, vote ->

            if (comment.source == UICommentSource.WYNIME) {
                episodeCommentRepository.submitVote(
                    episodeId = comment.episodeId ?: episodeIdFlow.first().toLong(),
                    commentId = comment.sourceCommentId,
                    vote = vote?.toCommentVoteValue(),
                )
            }
        },
    )

    @OptIn(UnsafeEpisodeSessionApi::class)
    val commentReportState: CommentReportState = CommentReportState(
        onSubmitReport = { comment, reason, detail ->
            commentReportService.createReport(
                targetType = CommentReportTargetType.EPISODE_COMMENT,
                targetId = comment.sourceCommentId,
                reason = reason.toDataReason(),
                commentAuthorId = comment.author?.id,
                detail = detail.takeIf { it.isNotEmpty() },
                contentSnapshot = comment.reportSnapshotText(),
                subjectId = subjectId.toLong(),

                episodeId = comment.episodeId ?: episodeIdFlow.first().toLong(),
            )
        },
        backgroundScope = backgroundScope,
    )

    @OptIn(UnsafeEpisodeSessionApi::class)
    val commentEditorState: CommentEditorState = CommentEditorState(
        showExpandEditCommentButton = true,
        initialEditExpanded = false,
        panelTitle = subjectInfoFlow
            .combine(episodeInfoFlow) { sub, epi -> "${sub.displayName} ${epi?.renderEpisodeEp()}" }
            .produceState(null),
        stickers = flowOf(BangumiCommentSticker.map { EditCommentSticker(it.first, it.second) })
            .produceState(emptyList()),
        richTextRenderer = { text ->
            withContext(Dispatchers.Default) {
                with(CommentMapperContext) { parseBBCode(text) }
            }
        },
        onSend = { context, content -> postCommentUseCase(context, content) },
        backgroundScope = backgroundScope,
    )

    private val combinedChaptersFlow: Flow<List<Chapter>> = player.chapters ?: flowOf(emptyList())

    val progressChaptersFlow: Flow<List<Chapter>> = combinedChaptersFlow

    val playerSkipOpEdState: PlayerSkipOpEdState = PlayerSkipOpEdState(
        chapters = combinedChaptersFlow.produceState(emptyList()),
        onSkip = {
            launchInBackground(Dispatchers.Main) {
                player.seekTo(it)
            }
        },
        videoLength = player.mediaProperties.mapNotNull { it?.durationMillis?.milliseconds }
            .produceState(0.milliseconds),
    )

    val pageState = fetchPlayState.episodeSessionFlow.transformLatest { episodeSession ->
        logger.info { "Switching to new episodeSession ${episodeSession.episodeId}" }
        coroutineScope {
            emitAll(createPageStateFlow(episodeSession))
            awaitCancellation()
        }
    }.stateIn(backgroundScope, started = SharingStarted.WhileSubscribed(5_000), null)

    private fun CoroutineScope.createPageStateFlow(episodeSession: EpisodeSession): Flow<EpisodePageState> {

        episodeSession.fetchSelectFlow.flatMapLatest {
            it?.mediaFetchSession?.cumulativeResults ?: flowOfEmptyList()
        }.launchIn(this)

        val filteredSourceResults = MediaSourceResultsFilterer(
            results = episodeSession.fetchSelectFlow.mapNotNull { it?.mediaFetchSession?.mediaSourceResults },
            settings = settingsRepository.mediaSelectorSettings.flow,
            flowScope = this,
        ).filteredSourceResults
            .shareIn(this, started = SharingStarted.Lazily, replay = 1)

        val preparingSources = MediaSelectorSummary.AutoSelecting(emptyList(), estimate = 10.seconds, searchStarted = false)
        val mediaSelectorSummaryStateProducer = MediaSelectorSummaryStateProducer(
            episodeSession.fetchSelectFlow.mapNotNull { it?.mediaSelector }
                .flatMapLatest { it.selectedMaybeExcludedMediaFlow }
                .onStart { emit(null) },
            filteredSourceResults,
            getMediaSelectorSettings(),
            getMediaSourceInstances.getAsMediaSourceInfoWithId(),
        ).flow.stateIn(
            this,
            started = SharingStarted.Lazily,
            initialValue = preparingSources,
        )
        val mediaSelectorSummary = combine(
            mediaSelectorSummaryStateProducer,
            cachePlaybackState,
            episodeSession.fetchSelectFlow,
        ) { summary, cacheState, fetchSelect ->
            when (cacheState) {
                CachePlaybackState.CHECKING -> preparingSources
                CachePlaybackState.ONLINE_SOURCES -> if (fetchSelect == null) preparingSources else summary
                CachePlaybackState.PLAYING, CachePlaybackState.LOCAL_ERROR -> MediaSelectorSummary.LocalCache
            }
        }
        val cacheSelectorPageState = combine(
            localCacheOptions,
            selectedLocalCacheId,
            onlineSourceQueryEnabled,
            cachePlaybackState,
        ) { options, selectedCacheId, queryEnabled, playbackState ->
            LocalCacheSelectorPageState(
                options = options,
                selectedCacheId = selectedCacheId,
                onlineQueryEnabled = queryEnabled,
                isChecking = playbackState == CachePlaybackState.CHECKING,
            )
        }

        val selectedMediaFlow =
            episodeSession.fetchSelectFlow.flatMapLatest { it?.mediaSelector?.selected ?: flowOfNull() }
        return combinePageFlows(
            selfInfoFlow,
            episodeSession.infoBundleFlow.distinctUntilChanged().onStart { emit(null) },
            combine(downloadedEpisodes, episodeSession.localPlaybackMetadata, ::Pair),
            episodeSession.infoLoadErrorStateFlow,
            episodeSession.fetchSelectFlow,
            episodeSession.fetchSelectFlow.map { fetchSelect ->
                fetchSelect?.let { selectedFetch ->
                    MediaSelectorState(
                        selectedFetch.mediaSelector,
                        filteredSourceResults,
                        mediaSourceInfoProvider,
                        getPreferredWebMediaSource(subjectId),
                        backgroundScope,
                        webSessionManager,
                    )
                }
            },
            mediaSelectorSummary,
            cacheSelectorPageState,
            combine(selectedMediaFlow, player.mediaData) { selectedMedia, mediaData ->
                MediaShareData.from(selectedMedia, mediaData)
            },
        ) { authState, subjectEpisodeBundle, local, subjectLoadError, fetchSelect, mediaSelectorState, mediaSelectorSummary, cachePageState, shareData ->
            val (downloads, playingDownload) = local
            val episodeId = episodeSession.episodeId
            val cachedEpisode = playingDownload ?: downloads.firstOrNull { it.metadata.episodeId.toInt() == episodeId }?.metadata
            val cachedSubject = cachedEpisode ?: downloads.firstOrNull()?.metadata
            val remoteInfo = subjectEpisodeBundle?.subjectInfo ?: remoteSubject.value?.subjectInfo
            val subject = (remoteInfo?.takeIf { it.displayName.isNotBlank() } ?: cachedSubject?.toSubjectInfo(subjectId))
                ?.toPresentation() ?: SubjectPresentation.Placeholder
            val localEpisode = cachedEpisode?.toEpisodePresentation()
            val remoteEpisode = subjectEpisodeBundle?.episodeCollectionInfo
                ?.toPresentation(subjectEpisodeBundle.subjectCollectionInfo.recurrence)
            val episode = when {
                remoteEpisode == null -> localEpisode ?: EpisodePresentation.Placeholder.copy(episodeId = episodeId)
                remoteEpisode.title.isBlank() && localEpisode != null -> remoteEpisode.copy(
                    title = localEpisode.title,
                    originalTitle = remoteEpisode.originalTitle.ifBlank { localEpisode.originalTitle },
                )
                else -> remoteEpisode
            }

            if (subjectLoadError != null) {
                logger.warn { "InfoBundle load error: $subjectLoadError" }
            }

            fun getLoadError(): EpisodePageLoadError? {

                subjectLoadError?.let {
                    return EpisodePageLoadError.SubjectError(subjectLoadError, isPlayingLocalCache = playingDownload != null)
                }
                return null
            }

            EpisodePageState(
                selfInfo = authState,
                mediaSelectorState = mediaSelectorState,
                localCacheOptions = cachePageState.options,
                selectedLocalCacheId = cachePageState.selectedCacheId,
                onlineSourceQueryEnabled = cachePageState.onlineQueryEnabled,
                isCheckingLocalCache = cachePageState.isChecking,
                subjectPresentation = subject,
                episodePresentation = episode,
                isLoading = subjectEpisodeBundle == null && subjectLoadError == null,
                loadError = getLoadError(),
                playingEpisodeSummary = if (subjectEpisodeBundle == null) {
                    null
                } else {
                    PlayingEpisodeSummary(
                        episodeSort = subjectEpisodeBundle.episodeInfo.sort,
                        episodeName = subjectEpisodeBundle.episodeInfo.displayName,
                        subjectName = subjectEpisodeBundle.subjectInfo.displayName,
                        episodeOriginalName = subjectEpisodeBundle.episodeInfo.nameOrNameCn,
                        subjectOriginalName = subjectEpisodeBundle.subjectInfo.nameOrNameCn,
                        subjectTags = listOf(),
                        subjectCoverUrl = subjectEpisodeBundle.subjectInfo.imageLarge,
                        rating = subjectEpisodeBundle.subjectInfo.ratingInfo,
                        selfRatingInfo = subjectEpisodeBundle.subjectCollectionInfo.selfRatingInfo,
                    )
                },
                mediaSelectorSummary = if (subjectLoadError != null && fetchSelect == null && cachePageState.onlineQueryEnabled) {
                    MediaSelectorSummary.RequiresManualSelection(emptyList(), Lang.subject_episode_details_refresh_failed)
                } else mediaSelectorSummary,

                fetchRequest = fetchSelect?.mediaFetchSession?.latestRequest?.first()?.let { request ->
                    subjectEpisodeBundle?.episodeInfo?.let { request.withCurrentEpisode(it) } ?: request
                },
                shareData = shareData,
            )
        }
    }

    suspend fun switchEpisode(episodeId: Int) {
        cachePlaybackJob?.cancelAndJoin()
        cachePlaybackJob = null
        cachePlaybackState.value = CachePlaybackState.CHECKING
        localCacheOptions.value = emptyList()
        selectedLocalCacheId.value = null
        onlineSourceQueryEnabled.value = false
        fetchPlayState.disableMediaFetch()
        fetchPlayState.switchEpisode(episodeId)
    }

    fun savePlayerVolume(volume: Float, mute: Boolean) {
        launchInBackground {
            tasker.invoke {
                delay(200)
                settingsRepository.videoScaffoldConfig
                    .update { copy(playerVolume = VideoScaffoldConfig.PlayerVolume(volume, mute)) }
            }
        }
    }

    fun refreshFetch() {
        queryOnlineSources()
        val session = fetchPlayState.episodeSessionFlow.value
        val fetch = session.fetchSelectFlow.replayCache.lastOrNull()?.mediaFetchSession
        if (fetch != null) {
            fetch.restartAll()
        } else if (session.infoLoadErrorStateFlow.value != null) {
            session.restartLoad()
        }
    }

    @OptIn(UnsafeEpisodeSessionApi::class)
    fun onClickSkipOpEd(currentPositionMillis: Long) {
        val skipDuration = videoScaffoldConfig.opEdSkipDuration
        player.skip(skipDuration.inWholeMilliseconds)
    }

    fun restartSource(instanceId: String) {
        queryOnlineSources()
        fetchPlayState.episodeSessionFlow.value.fetchSelectFlow.replayCache.lastOrNull()
            ?.mediaFetchSession?.mediaSourceResults?.find { it.instanceId == instanceId }?.restart()
    }

    fun playDroppedFile(file: SystemPath) {
        useManualPlayback()
        fetchPlayState.enableMediaFetch(autoSelect = false)
        launchInBackground {
            val session = fetchPlayState.episodeSessionFlow.value
            val mediaSelector = fetchPlayState.episodeSessionFlow
                .mapLatest { current ->
                    if (current !== session) return@mapLatest null
                    current.fetchSelectFlow.filterNotNull().first().mediaSelector
                }
                .first()
                ?: return@launchInBackground
            logger.info { "Playing dropped file: $file" }
            mediaSelector.selectTemporarily(DroppedFileMedia.create(file))
        }
    }

    fun onUIReady() {
        fetchPlayState.onUIReady()
        if (initialCachePlaybackStarted.compareAndSet(false, true)) {
            startCachePlayback(initialEpisodeId, initialCacheId)
        }
    }

    fun queryOnlineSources() {
        val keepLocalPlayback = cachePlaybackState.value in setOf(
            CachePlaybackState.PLAYING,
            CachePlaybackState.LOCAL_ERROR,
        )
        onlineSourceQueryEnabled.value = true
        if (!keepLocalPlayback) {
            cachePlaybackState.value = CachePlaybackState.ONLINE_SOURCES
        }
        fetchPlayState.enableMediaFetch(autoSelect = !keepLocalPlayback)
    }

    suspend fun selectOnlineSource(state: MediaSelectorState, media: Media): Boolean {
        val session = fetchPlayState.episodeSessionFlow.value
        val selector = session.fetchSelectFlow.replayCache.lastOrNull()?.mediaSelector ?: return false
        if (!onlineSourceQueryEnabled.value || !state.isFor(selector)) return false

        if (!fetchPlayState.selectOnlineMedia(selector, media)) return false
        useManualPlayback()
        return true
    }

    private fun useManualPlayback() {
        cachePlaybackJob?.cancel()
        cachePlaybackJob = null
        cachePlaybackState.value = CachePlaybackState.ONLINE_SOURCES
        selectedLocalCacheId.value = null
        onlineSourceQueryEnabled.value = true
    }

    fun selectLocalCache(cacheId: String) {
        val episodeId = fetchPlayState.episodeSessionFlow.value.episodeId
        startCachePlayback(episodeId, cacheId)
    }

    private fun startCachePlayback(episodeId: Int, cacheId: String?) {
        cachePlaybackJob?.cancel()
        fetchPlayState.disableMediaFetch()
        cachePlaybackState.value = CachePlaybackState.CHECKING
        localCacheOptions.value = emptyList()
        selectedLocalCacheId.value = cacheId
        onlineSourceQueryEnabled.value = false
        cachePlaybackJob = launchInBackground {
            prepareCachePlayback(episodeId, cacheId)
        }
    }

    private suspend fun prepareCachePlayback(episodeId: Int, cacheId: String?) = cachePlaybackMutex.withLock {
        try {
            val caches = getMediaCacheUseCase(subjectId, episodeId)
            val completedCaches = caches
                .filter {
                    it.state.first() == MediaCacheState.COMPLETED && it.canPlay.first()
                }
                .sortedByDescending { it.metadata.creationTime }
            localCacheOptions.value = completedCaches.map { cache ->
                MediaSelectorLocalCacheOption(
                    id = cache.cacheId,
                    title = cache.origin.originalTitle.ifBlank { cache.metadata.episodeName },
                    description = listOf(cache.origin.properties.alliance, cache.origin.properties.resolution)
                        .filter(String::isNotBlank)
                        .distinct()
                        .joinToString(" · ")
                        .takeIf(String::isNotBlank),
                )
            }
            val cache = if (cacheId == null) {
                completedCaches.firstOrNull()
            } else {
                completedCaches.firstOrNull { it.cacheId == cacheId }
            }
            if (cache == null) {
                selectedLocalCacheId.value = null
                if (cacheId == null) {
                    releaseOnlineSources()
                } else {
                    cachePlaybackState.value = CachePlaybackState.LOCAL_ERROR
                }
                return@withLock
            }

            selectedLocalCacheId.value = cache.cacheId
            val cachedMedia = cache.getCachedMedia()
            val loaded = fetchPlayState.loadLocalPlayback(episodeId, cachedMedia, cache.metadata)
            if (loaded) {
                cachePlaybackState.value = CachePlaybackState.PLAYING
                fetchPlayState.broadcastEvent(EpisodeFetchSelectPlayState.MediaLoadedEvent(episodeId))
            } else if (cacheId == null) {
                selectedLocalCacheId.value = null
                releaseOnlineSources()
            } else {
                cachePlaybackState.value = CachePlaybackState.LOCAL_ERROR
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logger.warn(error) { "Failed to prepare local cache playback" }
            if (cacheId == null) {
                selectedLocalCacheId.value = null
                releaseOnlineSources()
            } else {
                cachePlaybackState.value = CachePlaybackState.LOCAL_ERROR
            }
        }
    }

    private fun releaseOnlineSources() {
        cachePlaybackState.value = CachePlaybackState.ONLINE_SOURCES
        onlineSourceQueryEnabled.value = true
        fetchPlayState.enableMediaFetch(autoSelect = true)
    }

    init {
        refreshEpisodeCatalog()
        launchInBackground { loadRecommendations() }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var isInitialSession = true
            fetchPlayState.episodeSessionFlow.collect { session ->
                if (isInitialSession) {
                    isInitialSession = false
                } else {
                    startCachePlayback(session.episodeId, cacheId = null)
                }
            }
        }

        launchInBackground {
            val defaultMode = settingsRepository.videoScaffoldConfig.flow
                .first()
                .videoEnhancementDefaultMode
            videoEnhancement?.setMode(
                when (defaultMode) {
                    VideoEnhancementDefaultMode.OFF -> VideoEnhancementMode.OFF
                    VideoEnhancementDefaultMode.PERFORMANCE -> VideoEnhancementMode.PERFORMANCE
                    VideoEnhancementDefaultMode.QUALITY -> VideoEnhancementMode.QUALITY
                },
            )
        }

        launchInBackground {
            settingsRepository.videoScaffoldConfig.flow
                .map { it.autoSkipOpEd }
                .distinctUntilChanged()
                .debounce(1000)
                .collectLatest { enabled ->
                    val prefetchController = fetchPlayState.playerSession.prefetchController
                    if (!enabled) {
                        prefetchController.setPrefetchRequest(null)
                        return@collectLatest
                    }

                    val positionSamples = player.features[PlaybackSpeed]?.let { playbackSpeed ->
                        playbackSpeed.valueFlow
                            .onStart { emit(playbackSpeed.value) }
                            .distinctUntilChanged()
                            .flatMapLatest { speed ->
                                player.currentPositionMillis.sampleWithInitial(
                                    opEdAutoSkipSampleIntervalMillis(speed),
                                )
                            }
                    } ?: player.currentPositionMillis.sampleWithInitial(
                        OP_ED_AUTO_SKIP_BASE_SAMPLE_INTERVAL_MILLIS,
                    )
                    @OptIn(UnsafeEpisodeSessionApi::class)
                    combine(
                        positionSamples,
                        episodeIdFlow,
                        episodeCollectionsFlow,
                    ) { pos, id, collections ->

                        val skipAllowed = !(collections.size > 1 && collections.getOrNull(0)?.episodeId == id) &&
                                isAutoSkipOpEdAllowed
                        if (skipAllowed) {
                            playerSkipOpEdState.update(pos)

                            prefetchController.setPrefetchRequest(playerSkipOpEdState.prefetchRequest)
                        } else {
                            prefetchController.setPrefetchRequest(null)
                        }
                    }.collect()
                }
        }
    }

    override fun onCleared() {
        super.onCleared()
        videoEnhancement?.close()
        webSessionManager.cancelAutoSolves()
        backgroundScope.launch(NonCancellable + CoroutineName("EpisodeViewModel#onCleared")) {
            fetchPlayState.onClose()
        }
    }

    override fun getKoin(): Koin = koin

    fun updateFetchRequest(request: MediaFetchRequest) {
        val session = fetchPlayState.episodeSessionFlow.value
        if (request.episodeId != session.episodeId.toString()) return
        session.fetchSelectFlow.replayCache.lastOrNull()?.mediaFetchSession?.setFetchRequest(request)
    }

    fun retryLoad(error: EpisodePageLoadError) {
        when (error) {
            is EpisodePageLoadError.SeriesError, is EpisodePageLoadError.SubjectError -> restartMetadataLoad()
        }
    }

    private fun restartMetadataLoad() {
        launchInBackground { fetchPlayState.restartLoad() }
    }

    private suspend fun MediampPlayer.applyCustomOptions() {
        val config = try {
            settingsRepository.playerKernelConfig.flow.map { it.mpvOptions }.first()
        } catch (e: Exception) {
            if (e !is CancellationException) logger.warn(e) { "Failed to get custom mpv options." }
            return
        }

        applyMpvOptions(parseMpvOptions(config))
    }
}

private fun MediaFetchRequest.withCurrentEpisode(episode: EpisodeInfo): MediaFetchRequest {
    if (episodeId == episode.episodeId.toString()) return this
    return copy(
        episodeId = episode.episodeId.toString(),
        episodeSort = episode.sort,
        episodeName = episode.displayName,
        episodeEp = episode.ep,
    )
}
