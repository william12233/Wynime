package com.wynime.app.ui.mature

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.data.models.preference.VideoScaffoldConfig
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureDetailCache
import com.wynime.app.domain.mature.MatureEpisode
import com.wynime.app.domain.mature.MatureHistoryEntry
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureMediaFormat
import com.wynime.app.domain.mature.MatureSyncer
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.domain.mature.SourceDownload
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.domain.media.hls.HlsPlaybackOptions
import com.wynime.app.domain.media.hls.HlsPlaybackPreparer
import com.wynime.app.domain.media.hls.HlsPlaybackProxySession
import com.wynime.app.domain.player.CacheProgressProvider
import com.wynime.app.domain.media.playability.KtorStreamProber
import com.wynime.app.domain.media.playability.PlayabilityFailureReason
import com.wynime.app.domain.media.playability.ProbeOutcome
import com.wynime.app.domain.media.playability.StreamFormat
import com.wynime.app.domain.media.playability.VerifiedStream
import com.wynime.app.domain.foundation.HttpClientProvider
import com.wynime.app.domain.player.VideoLoadingState
import com.wynime.app.domain.settings.GetVideoScaffoldConfigUseCase
import com.wynime.app.navigation.NavRoutes
import com.wynime.app.platform.Context
import com.wynime.app.platform.LocalContext
import com.wynime.app.platform.features.StreamType
import com.wynime.app.platform.features.getComponentAccessors
import com.wynime.app.ui.episode.share.MediaShareData
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.IconButton
import com.wynime.app.ui.foundation.WynimeSpacing
import com.wynime.app.ui.foundation.LocalPlatform
import com.wynime.app.ui.foundation.effects.ScreenOnEffect
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.foundation.layout.LocalPlatformWindow
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.layout.setRequestFullScreen
import com.wynime.app.ui.foundation.layout.setSystemBarVisible
import com.wynime.app.ui.foundation.navigation.BackHandler
import com.wynime.app.domain.mature.playbackChannel
import com.wynime.app.domain.mature.reachedWatchedThreshold
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.downloads_episode_picker_back
import com.wynime.app.ui.lang.mature_episodes_load_failed
import com.wynime.app.ui.lang.media_source_results_click_retry
import com.wynime.app.ui.lang.subject_episode_close
import com.wynime.app.ui.lang.video_player_select_episode
import com.wynime.app.ui.subject.episode.EpisodePresentation
import com.wynime.app.ui.subject.episode.EpisodeVideoDefaults
import com.wynime.app.ui.subject.episode.EpisodeVideoImpl
import com.wynime.app.ui.subject.episode.takeAndroidPlayerScreenshot
import com.wynime.app.ui.subject.episode.video.components.FloatingFullscreenSwitchButton
import com.wynime.app.ui.subject.episode.video.components.SideSheets
import com.wynime.app.ui.subject.episode.video.topbar.EpisodePlayerTitle
import com.wynime.app.ui.subject.episode.video.settings.SideSheetLayout
import com.wynime.app.ui.subject.episode.video.sidesheet.EpisodeSelectorRow
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.utils.httpdownloader.DownloadStatus
import com.wynime.app.videoplayer.ui.PlaybackSpeedControllerState
import com.wynime.app.videoplayer.ui.VideoAspectRatioControllerState
import com.wynime.app.videoplayer.ui.gesture.NoOpLevelController
import com.wynime.app.videoplayer.ui.gesture.asLevelController
import com.wynime.app.videoplayer.ui.progress.PlayerControllerDefaults
import com.wynime.app.videoplayer.ui.progress.rememberMediaProgressSliderState
import com.wynime.app.videoplayer.ui.rememberPlayerFullscreenState
import com.wynime.app.videoplayer.ui.rememberVideoControllerState
import com.wynime.utils.platform.isAndroid
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.mp.KoinPlatform
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.MediampPlayerFactory
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.features.PlaybackSpeed
import org.openani.mediamp.features.Screenshots
import org.openani.mediamp.features.VideoAspectRatio
import org.openani.mediamp.source.MediaData
import org.openani.mediamp.source.MediaExtraFiles
import org.openani.mediamp.source.UriMediaData

enum class MaturePlayerLoadState {
    Resolving,
    Playing,
    Failed,
}

/**
 * 成熟模式播放：以插件解析短期媒體網址（HLS/MP4），交給現有播放器播放。
 * 觀看進度寫入成熟模式歷史（繼續觀看），與一般模式播放歷史分開。
 */
class MaturePlayerViewModel(
    route: NavRoutes.MaturePlayer,
    context: Context,
    private val browseProvider: MatureBrowseProvider = KoinPlatform.getKoin().get(),
    private val libraryRepository: MatureLibraryRepository = KoinPlatform.getKoin().get(),
    private val syncer: MatureSyncer = KoinPlatform.getKoin().get(),
) : AbstractViewModel(Dispatchers.Main.immediate), KoinComponent {
    private val playerFactory: MediampPlayerFactory<*> by inject()
    private val hlsPreparer: HlsPlaybackPreparer by inject()
    private val httpClientProvider: HttpClientProvider by inject()
    private var failureReason: PlayabilityFailureReason? = null

    val player: MediampPlayer = playerFactory.create(context, backgroundScope.coroutineContext)
    val cacheProgressInfoFlow = CacheProgressProvider(player, backgroundScope).cacheProgressInfoFlow

    private val _loadState = MutableStateFlow(MaturePlayerLoadState.Resolving)
    private val loadState: StateFlow<MaturePlayerLoadState> = _loadState.asStateFlow()

    val downloads: SourceDownloads by inject()
    val config = KoinPlatform.getKoin().get<GetVideoScaffoldConfigUseCase>()()
        .stateInBackground(VideoScaffoldConfig.Default)
    private val ref = MatureSubjectRef(route.pluginId, route.subjectId)
    val watched = libraryRepository.watched(ref)

    fun setWatched(id: String, value: Boolean) {
        launchInBackground { libraryRepository.setWatched(ref, id, value) }
    }

    val downloadOnly = route.downloadOnly
    private val cachedDetail = MatureDetailCache.get(ref)
    private val cachedChannel = if (downloadOnly) null else cachedDetail?.playbackChannel(route.channelId, route.episodeId)
    var channel by mutableStateOf(cachedChannel?.id ?: route.channelId)
        private set

    var card by mutableStateOf(cachedDetail?.card ?: MatureSubjectCard(ref, route.title, route.coverUrl))
        private set
    var current by mutableStateOf(MatureEpisode(route.episodeId, route.episodeTitle))
        private set
    var episodes by mutableStateOf(
        cachedChannel?.episodes ?: listOf(current),
    )
        private set
    var episodesLoadFailed by mutableStateOf(false)
        private set
    val next get() = episodes.indexOfFirst { it.id == current.id }.takeIf { it >= 0 }
        ?.let { episodes.getOrNull(it + 1) }
    val item get() = SourceDownload(card, channel, current.id, current.name)
    private var loading: Job? = null
    private var hlsSession: HlsPlaybackProxySession? = null
    private var foreground = false
    private var resumeOnStart = false
    private var leaving = false

    val videoLoadingState = combine(loadState, player.state) { load, state ->
        when (load) {
            MaturePlayerLoadState.Resolving -> VideoLoadingState.ResolvingSource
            MaturePlayerLoadState.Failed -> when {
                downloadOnly -> VideoLoadingState.NoMatchingFile
                failureReason != null -> VideoLoadingState.PlayabilityFailed(failureReason!!)
                else -> VideoLoadingState.NetworkError
            }
            MaturePlayerLoadState.Playing -> when (state.mediaStatus) {
                is MediaStatus.Error -> if (downloadOnly) VideoLoadingState.UnsupportedMedia else VideoLoadingState.NetworkError
                MediaStatus.Ready, MediaStatus.Ended -> VideoLoadingState.Succeed
                else -> VideoLoadingState.DecodingData
            }
        }
    }

    init {
        play(current)
        if (downloadOnly || channel.isNotBlank()) loadEpisodes()
        launchInBackground {
            player.events.collect { event ->
                if (event is PlaybackEvent.MediaEnded && foreground && !leaving &&
                    _loadState.value == MaturePlayerLoadState.Playing &&
                    player.state.value.mediaStatus == MediaStatus.Ended && config.value.autoPlayNext &&
                    (event.durationMillis ?: return@collect) - event.finalPositionMillis < 5000
                ) next?.let { play(it) }
            }
        }
        launchInBackground {
            while (true) {
                delay(5000)
                save()
            }
        }
        launchInBackground {
            // 使用者暫停時立即存進度並推送，其他裝置可馬上續播。
            var wasPlaying = false
            player.state.collect { state ->
                val playing = state.playWhenReady
                if (wasPlaying && !playing && foreground && !leaving &&
                    _loadState.value == MaturePlayerLoadState.Playing
                ) {
                    save(flushAfterSave = true)
                }
                wasPlaying = playing
            }
        }
    }

    /** (Re)load the episode list. Failure keeps any cached episodes and
     *  surfaces a retry state instead of silently staying single-episode. */
    fun loadEpisodes() {
        launchInBackground {
            if (downloadOnly) {
                val local = downloads.completedEpisodes(item)
                if (local.isNotEmpty()) episodes = local
                episodesLoadFailed = local.isEmpty()
            } else {
                refreshEpisodes()
            }
        }
    }

    private suspend fun refreshEpisodes() {
        val detail = browseProvider.subjectDetail(ref)
        val selected = detail?.playbackChannel(channel, current.id)
        if (detail == null || selected == null) {
            episodesLoadFailed = episodes.size <= 1
            return
        }
        card = detail.card
        channel = selected.id
        episodes = selected.episodes
        episodesLoadFailed = false
    }

    fun play(episode: MatureEpisode) {
        if (leaving) return
        // 切集先存上一集進度並推送。
        save(flushAfterSave = true)
        val previous = loading
        previous?.cancel()
        current = episode
        failureReason = null
        _loadState.value = MaturePlayerLoadState.Resolving
        loading = launchInBackground {
            coroutineScope {
                var pendingProxy: HlsPlaybackProxySession? = null
                // 播放前拉取其他裝置最新進度（2 秒逾時），與解析媒體並行。
                val pullJob = async { syncer.pullBeforePlayback() }
                try {
                    previous?.join()
                    player.stopPlayback()
                    closeHlsSession()
                    if (channel.isBlank() && !downloadOnly) refreshEpisodes()
                    val request = item
                    val local = downloads.openLocalMedia(request, backgroundScope)
                    val media: MediaData = local ?: run {
                        check(!downloadOnly)
                        val resolved = checkNotNull(browseProvider.resolve(ref, channel, episode.id))
                        // Same L3 verification layer as general mode: a definitive
                        // failure is classified instead of a generic playback error;
                        // an inconclusive probe still attempts playback.
                        val probe = KtorStreamProber(httpClientProvider).probe(
                            VerifiedStream(
                                uri = resolved.url,
                                headers = resolved.headers,
                                format = when (resolved.format) {
                                    MatureMediaFormat.HLS -> StreamFormat.HLS
                                    MatureMediaFormat.MP4 -> StreamFormat.MP4
                                    else -> StreamFormat.UNKNOWN
                                },
                            ),
                        )
                        if (probe is ProbeOutcome.Failed) {
                            failureReason = probe.reason
                            throw IllegalStateException("stream verification failed: ${probe.reason}")
                        }
                        val data = UriMediaData(resolved.url, resolved.headers, MediaExtraFiles.EMPTY)
                        if (resolved.format == MatureMediaFormat.MP4) data
                        else hlsPreparer.prepare(
                            data,
                            HlsPlaybackOptions(
                                proxySegments = true,
                                prefetchSegments = false,
                                isDeclaredHls = resolved.format == MatureMediaFormat.HLS,
                            ),
                        ).also { pendingProxy = it.session }.data
                    }
                    pullJob.await()
                    val history = libraryRepository.history.first().firstOrNull {
                        it.ref == ref && it.episodeId == episode.id && it.positionMs + 5000 < it.durationMs
                    }
                    currentCoroutineContext().ensureActive()
                    player.setMediaData(media, playWhenReady = foreground)
                    currentCoroutineContext().ensureActive()
                    hlsSession = pendingProxy
                    pendingProxy = null
                    _loadState.value = MaturePlayerLoadState.Playing
                    launch {
                        combine(player.currentPositionMillis, player.mediaProperties, player.state) { position, media, state ->
                            (state.mediaStatus == MediaStatus.Ready || state.mediaStatus == MediaStatus.Ended) &&
                                reachedWatchedThreshold(position, media?.durationMillis ?: 0L)
                        }.first { it }
                        libraryRepository.setWatched(ref, episode.id, true)
                    }
                    if (!foreground) {
                        player.pause()
                        resumeOnStart = true
                    }
                    if (history != null) {
                        withTimeoutOrNull(15_000) {
                            player.state.first { it.mediaStatus == MediaStatus.Ready || it.mediaStatus is MediaStatus.Error }
                            if (player.state.value.mediaStatus == MediaStatus.Ready) player.seekTo(history.positionMs)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _loadState.value = MaturePlayerLoadState.Failed
                } finally {
                    pendingProxy?.close()
                }
            }
        }
    }

    fun onStart() {
        if (foreground || leaving) return
        foreground = true
        if (resumeOnStart && !leaving) player.play()
        resumeOnStart = false
    }

    fun onStop() {
        if (!foreground) return
        foreground = false
        if (leaving) return
        save(flushAfterSave = true)
        resumeOnStart = player.state.value.playWhenReady
        player.pause()
    }

    fun leave() {
        leaving = true
        save(flushAfterSave = true)
        loading?.cancel()
        player.pause()
    }

    fun save(flushAfterSave: Boolean = false) {
        if (_loadState.value != MaturePlayerLoadState.Playing) return
        val status = player.state.value.mediaStatus
        if (status != MediaStatus.Ready && status != MediaStatus.Ended) return
        val position = player.currentPositionMillis.value
        val duration = player.mediaProperties.value?.durationMillis ?: return
        if (position <= 0 || duration <= 0) return
        val entry = MatureHistoryEntry(
            ref, card.title, card.coverUrl, card.coverTransform,
            current.id, current.name, position, duration, Clock.System.now().toEpochMilliseconds(),
        )
        launchInBackground {
            libraryRepository.recordHistory(entry)
            // 本機每 5 秒存一次不變；雲端推送走同步器 gate 節流，
            // 暫停/離開/切集時 flush 立即推送最新進度。
            if (flushAfterSave) syncer.flushPending()
        }
    }

    private fun closeHlsSession() {
        hlsSession?.close()
        hlsSession = null
    }

    override fun onCleared() {
        leaving = true
        super.onCleared()
        player.close()
        closeHlsSession()
    }
}

@Composable
internal fun SourceEpisodePage(
    viewModel: MaturePlayerViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WynimeWindowInsets.forPageContent(),
) {
    val vm = viewModel
    val player = vm.player
    val config by vm.config.collectAsStateWithLifecycle()
    val loading = vm.videoLoadingState
    val load by loading.collectAsStateWithLifecycle(VideoLoadingState.ResolvingSource)
    val properties by player.mediaProperties.collectAsStateWithLifecycle()
    val playerState by player.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val window = LocalPlatformWindow.current
    val android = LocalPlatform.current.isAndroid()
    val components = remember(context) { context.getComponentAccessors() }
    // Not rememberSaveable: restoring fullscreen on entry hides the episode list.
    var expanded by remember { mutableStateOf(false) }
    var sidebar by remember { mutableStateOf(false) }
    val fullscreen = rememberPlayerFullscreenState(
        isFullscreen = { expanded },
        onRequest = { value ->
            expanded = value
            if (!android) scope.launch { context.setRequestFullScreen(window, value) }
        },
    )
    val exitPlayer = {
        if (expanded) fullscreen.request(false)
        else {
            vm.leave()
            onNavigateBack()
        }
    }
    BackHandler { exitPlayer() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.onStart() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.onStop() }
    DisposableEffect(vm) {
        onDispose { vm.onStop() }
    }
    if (android) {
        if (playerState.playWhenReady) ScreenOnEffect()
        LaunchedEffect(expanded, context, window) {
            context.setSystemBarVisible(window, !expanded)
        }
        DisposableEffect(context, window) {
            onDispose { context.setSystemBarVisible(window, true) }
        }
    }
    val controls = rememberVideoControllerState()
    val slider = rememberMediaProgressSliderState(player, onPreview = {}, onPreviewFinished = { player.seekTo(it) })
    val cache = vm.cacheProgressInfoFlow
    val transfers by vm.downloads.transfers.collectAsStateWithLifecycle(emptyList())
    val cached = transfers.filter {
        it.item.card.ref == vm.card.ref && it.item.channel == vm.channel &&
            it.state?.status == DownloadStatus.COMPLETED
    }.map { it.item.episode }.toSet()
    val watched by vm.watched.collectAsStateWithLifecycle(emptySet())
    val width = properties?.videoWidth ?: 0
    val height = properties?.videoHeight ?: 0
    val portrait = width > 0 && height > width
    val episodeRows: @Composable (Modifier, () -> Unit) -> Unit = { rowsModifier, onSelected ->
        LazyColumn(rowsModifier) {
            itemsIndexed(vm.episodes, key = { _, ep -> ep.id }) { index, ep ->
                MatureEpisodeRow(
                    episode = ep,
                    index = index,
                    selected = ep.id == vm.current.id,
                    cached = ep.id in cached,
                    watched = ep.id in watched,
                    onToggleWatched = { vm.setWatched(ep.id, ep.id !in watched) },
                    onClick = {
                        if (ep.id != vm.current.id) vm.play(ep)
                        onSelected()
                    },
                )
            }
        }
    }
    MaturePlaybackLayout(
        portrait = portrait,
        expanded = expanded,
        modifier = modifier.then(if (expanded) Modifier else Modifier.windowInsetsPadding(windowInsets)),
        video = {
            EpisodeVideoImpl(
                playerState = player,
                expanded = expanded,
                hasNextEpisode = vm.next != null,
                onClickNextEpisode = { vm.next?.let { vm.play(it) } },
                playerControllerState = controls,
                opEdSkipDuration = config.opEdSkipDuration,
                doubleTapSeekDuration = config.doubleTapSeekDuration,
                title = { EpisodePlayerTitle(vm.current.id, vm.current.name, vm.card.title) },
                videoLoadingStateFlow = loading,
                fullscreenState = fullscreen,
                onClickScreenshot = {
                    scope.launch {
                        val filename = "snapshot-${Clock.System.now().toEpochMilliseconds()}.png"
                        if (android) takeAndroidPlayerScreenshot(context, player, filename)
                        else player.features[Screenshots]?.takeScreenshot(filename)
                    }
                },
                detachedProgressSlider = {
                    PlayerControllerDefaults.MediaProgressSlider(slider, cacheProgressInfoFlow = cache, enabled = false)
                },
                sidebarVisible = sidebar,
                onToggleSidebar = { sidebar = it },
                progressSliderState = slider,
                cacheProgressInfoFlow = cache,
                audioController = remember { components.audioManager?.asLevelController(StreamType.MUSIC) ?: NoOpLevelController },
                brightnessController = remember { components.brightnessManager?.asLevelController() ?: NoOpLevelController },
                playbackSpeedControllerState = remember {
                    player.features[PlaybackSpeed]?.let {
                        PlaybackSpeedControllerState(it, { config.minPlaybackSpeed..config.maxPlaybackSpeed }, scope = scope)
                    }
                },
                videoAspectRatioControllerState = remember {
                    player.features[VideoAspectRatio]?.let { VideoAspectRatioControllerState(it, scope = scope) }
                },
                leftBottomTips = {},
                fullscreenSwitchButton = {
                    EpisodeVideoDefaults.FloatingFullscreenSwitchButton(config.fullscreenSwitchMode, fullscreen)
                },
                sideSheets = { sheets ->
                    EpisodeVideoDefaults.SideSheets(
                        sheets, controls,
                        mediaSelectorPage = {},
                        episodeSelectorPage = {
                            val close = { goBack() }
                            SideSheetLayout(
                                title = { Text(stringResource(Lang.video_player_select_episode)) },
                                onDismissRequest = close,
                                closeButton = {
                                    IconButton(onClick = close) {
                                        Icon(Icons.Rounded.Close, stringResource(Lang.subject_episode_close))
                                    }
                                },
                            ) {
                                episodeRows(Modifier.fillMaxSize(), close)
                            }
                        },
                    )
                },
                shareData = MediaShareData(null, null),
                onClickCache = { supportTransfer(context, vm.downloads.enqueue(vm.item)) },
                modifier = Modifier.fillMaxSize(),
                maintainAspectRatio = false,
                compactPortraitControls = portrait,
                showCacheAction = !vm.downloadOnly && vm.current.id !in cached,
                contentWindowInsets = if (expanded) windowInsets else WindowInsets(0, 0, 0, 0),
            )
        },
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = exitPlayer) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Lang.downloads_episode_picker_back)) }
            Text(vm.card.title, modifier = Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleMedium)
        }
        if (load is VideoLoadingState.Failed) {
            Button(onClick = { vm.play(vm.current) }) { Text(stringResource(Lang.media_source_results_click_retry)) }
        }
        if (vm.episodesLoadFailed && vm.episodes.size <= 1) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = WynimeSpacing.lg, vertical = WynimeSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(Lang.mature_episodes_load_failed),
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.error,
                )
                Button(onClick = { vm.loadEpisodes() }) {
                    Text(stringResource(Lang.media_source_results_click_retry))
                }
            }
        }
        episodeRows(Modifier.weight(1f).fillMaxWidth()) {}
    }
}

@Composable
internal fun MaturePlaybackLayout(
    portrait: Boolean,
    expanded: Boolean,
    modifier: Modifier,
    video: @Composable () -> Unit,
    panel: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier) {
        val maxVideoHeight = maxHeight * 0.56f
        val videoHeight = if (portrait) maxVideoHeight else minOf(maxVideoHeight, maxWidth * 9 / 16)
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxWidth()
                    .then(if (expanded) Modifier.fillMaxSize() else Modifier.height(videoHeight))
                    .clipToBounds().background(Color.Black),
            ) {
                video()
            }
            if (!expanded) {
                Surface(Modifier.weight(1f).fillMaxWidth().testTag("mature_episode_panel")) {
                    Column(content = panel)
                }
            }
        }
    }
}

@Composable
internal fun MatureEpisodeRow(
    episode: MatureEpisode,
    index: Int,
    selected: Boolean,
    cached: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    checkedForDownload: Boolean? = null,
    watched: Boolean = false,
    onToggleWatched: (() -> Unit)? = null,
) {
    val number = (index + 1).toString()
    EpisodeSelectorRow(
        item = EpisodePresentation(
            episodeId = index,
            title = episode.name,
            ep = number,
            sort = number,
            collectionType = if (watched) UnifiedCollectionType.DONE else UnifiedCollectionType.NOT_COLLECTED,
            isKnownBroadcast = true,
            isDownloaded = cached,
        ),
        selected = selected,
        onClick = onClick,
        onToggleWatched = onToggleWatched,
        modifier = Modifier.testTag("mature_episode_${episode.id}"),
        enabled = enabled,
        checkedForDownload = checkedForDownload,
    )
}
