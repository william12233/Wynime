package com.wynime.app.ui.mature

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.data.models.preference.VideoScaffoldConfig
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureEpisode
import com.wynime.app.domain.mature.MatureHistoryEntry
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.domain.mature.SourceDownload
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.domain.media.player.MediaCacheProgressInfo
import com.wynime.app.domain.player.VideoLoadingState
import com.wynime.app.domain.settings.GetVideoScaffoldConfigUseCase
import com.wynime.app.navigation.NavRoutes
import com.wynime.app.platform.Context
import com.wynime.app.platform.LocalContext
import com.wynime.app.platform.features.StreamType
import com.wynime.app.platform.features.getComponentAccessors
import com.wynime.app.ui.episode.share.MediaShareData
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.LocalPlatform
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.foundation.layout.LocalPlatformWindow
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.layout.setRequestFullScreen
import com.wynime.app.ui.foundation.navigation.BackHandler
import com.wynime.app.ui.subject.episode.EpisodeVideoDefaults
import com.wynime.app.ui.subject.episode.EpisodeVideoImpl
import com.wynime.app.ui.subject.episode.takeAndroidPlayerScreenshot
import com.wynime.app.ui.subject.episode.video.components.FloatingFullscreenSwitchButton
import com.wynime.app.ui.subject.episode.video.components.SideSheets
import com.wynime.app.ui.subject.episode.video.topbar.EpisodePlayerTitle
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
) : AbstractViewModel(), KoinComponent {
    private val playerFactory: MediampPlayerFactory<*> by inject()

    val player: MediampPlayer = playerFactory.create(context, backgroundScope.coroutineContext)

    private val _loadState = MutableStateFlow(MaturePlayerLoadState.Resolving)
    val loadState: StateFlow<MaturePlayerLoadState> = _loadState.asStateFlow()

    val downloads: SourceDownloads by inject()
    val config = KoinPlatform.getKoin().get<GetVideoScaffoldConfigUseCase>()()
        .stateInBackground(VideoScaffoldConfig.Default)
    private val ref = MatureSubjectRef(route.pluginId, route.subjectId)
    var card by mutableStateOf(MatureSubjectCard(ref, route.title, route.coverUrl))
        private set
    var current by mutableStateOf(MatureEpisode(route.episodeId, route.episodeTitle))
        private set
    var episodes by mutableStateOf(listOf(current))
        private set
    val channel = route.channelId
    val next get() = episodes.getOrNull(episodes.indexOfFirst { it.id == current.id } + 1)
        ?.takeUnless { it.id == current.id }
    val item get() = SourceDownload(card, channel, current.id, current.name)
    private var loading: Job? = null
    private var retried = false

    init {
        play(current)
        launchInBackground {
            player.state.map { it.mediaStatus is MediaStatus.Error }.distinctUntilChanged().collect { failed ->
                if (failed) {
                    if (retried) _loadState.value = MaturePlayerLoadState.Failed
                    else play(current, retry = true)
                }
            }
        }
        launchInBackground {
            val detail = browseProvider.subjectDetail(ref) ?: return@launchInBackground
            card = detail.card
            episodes = detail.channels.firstOrNull { it.id == channel }?.episodes ?: episodes
        }
        launchInBackground {
            player.events.collect { event ->
                if (event is PlaybackEvent.MediaEnded && config.value.autoPlayNext &&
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
    }

    fun play(episode: MatureEpisode, retry: Boolean = false) {
        retried = retry
        save()
        loading?.cancel()
        player.pause()
        current = episode
        _loadState.value = MaturePlayerLoadState.Resolving
        val request = item
        loading = launchInBackground {
            try {
                val local = if (retry) null else downloads.localUri(request)
                val resolved = if (local == null) browseProvider.resolve(ref, channel, episode.id) else null
                val history = libraryRepository.history.first().firstOrNull {
                    it.ref == ref && it.episodeId == episode.id && it.positionMs + 5000 < it.durationMs
                }
                player.setMediaData(
                    UriMediaData(checkNotNull(local ?: resolved?.url), resolved?.headers.orEmpty(), MediaExtraFiles.EMPTY),
                    playWhenReady = true,
                )
                if (history != null) {
                    withTimeoutOrNull(15_000) {
                        player.state.first { it.isPlaying }
                        player.seekTo(history.positionMs)
                    }
                }
                _loadState.value = MaturePlayerLoadState.Playing
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _loadState.value = MaturePlayerLoadState.Failed
            }
        }
    }

    fun save() {
        if (_loadState.value != MaturePlayerLoadState.Playing) return
        val position = player.currentPositionMillis.value
        val duration = player.mediaProperties.value?.durationMillis ?: return
        if (position <= 0 || duration <= 0) return
        val entry = MatureHistoryEntry(
            ref, card.title, card.coverUrl, card.coverTransform,
            current.id, current.name, position, duration, Clock.System.now().toEpochMilliseconds(),
        )
        launchInBackground { libraryRepository.recordHistory(entry) }
    }

    override fun onCleared() {
        player.close()
        super.onCleared()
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
    val load by vm.loadState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val window = LocalPlatformWindow.current
    val android = LocalPlatform.current.isAndroid()
    val components = remember(context) { context.getComponentAccessors() }
    var expanded by remember { mutableStateOf(false) }
    var sidebar by remember { mutableStateOf(false) }
    val fullscreen = rememberPlayerFullscreenState(
        isFullscreen = { expanded },
        onRequest = { value ->
            expanded = value
            scope.launch { context.setRequestFullScreen(window, value) }
        },
    )
    BackHandler(expanded) { fullscreen.request(false) }
    DisposableEffect(vm) {
        onDispose { vm.save() }
    }
    val controls = rememberVideoControllerState()
    val slider = rememberMediaProgressSliderState(player, onPreview = {}, onPreviewFinished = { player.seekTo(it) })
    val cache = remember { flowOf(MediaCacheProgressInfo.Empty) }
    val loading = remember(load) {
        flowOf(when (load) {
            MaturePlayerLoadState.Resolving -> VideoLoadingState.ResolvingSource
            MaturePlayerLoadState.Playing -> VideoLoadingState.Succeed
            MaturePlayerLoadState.Failed -> VideoLoadingState.NetworkError
        })
    }
    val transfers by vm.downloads.transfers.collectAsStateWithLifecycle(emptyList())
    val currentId = remember(vm.current, vm.channel) { vm.item.id }
    val queued = transfers.any { it.item.id == currentId }
    Column(modifier.then(if (expanded) Modifier else Modifier.statusBarsPadding())) {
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
                    mediaSelectorPage = {
                        TextButton(onClick = { vm.play(vm.current); goBack() }) { Text("重新載入 · ${vm.card.ref.pluginId}") }
                    },
                    episodeSelectorPage = {
                        LazyColumn {
                            items(vm.episodes, key = { it.id }) { ep ->
                                TextButton(onClick = { vm.play(ep); goBack() }) { Text(ep.name) }
                            }
                        }
                    },
                )
            },
            shareData = MediaShareData(null, null),
            onClickCache = { supportTransfer(context, vm.downloads.enqueue(vm.item)) },
            modifier = Modifier.fillMaxWidth().background(Color.Black)
                .then(if (expanded) Modifier.fillMaxSize() else Modifier.aspectRatio(16f / 9)),
        )
        if (!expanded) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onNavigateBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
                Text(vm.card.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { supportTransfer(context, vm.downloads.enqueue(vm.item)) }, enabled = !queued) {
                    Text(if (queued) "已加入下載" else "下載")
                }
            }
            if (load == MaturePlayerLoadState.Failed) {
                Button(onClick = { vm.play(vm.current) }) { Text("播放失敗，重試") }
            }
            LazyColumn {
                items(vm.episodes, key = { it.id }) { ep ->
                    TextButton(onClick = { vm.play(ep) }, enabled = ep.id != vm.current.id) { Text(ep.name) }
                }
            }
        }
    }
}
