package com.wynime.app.ui.mature

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureHistoryEntry
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectRef
import com.wynime.app.navigation.NavRoutes
import com.wynime.app.platform.Context
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.mature_player_loading
import com.wynime.app.ui.lang.mature_player_resolve_failed
import com.wynime.app.videoplayer.ui.VideoPlayer
import org.jetbrains.compose.resources.stringResource
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.mp.KoinPlatform
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.MediampPlayerFactory
import org.openani.mediamp.source.MediaExtraFiles
import org.openani.mediamp.source.UriMediaData
import kotlin.time.Clock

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
    val route: NavRoutes.MaturePlayer,
    context: Context,
    private val browseProvider: MatureBrowseProvider = KoinPlatform.getKoin().get(),
    private val libraryRepository: MatureLibraryRepository = KoinPlatform.getKoin().get(),
) : AbstractViewModel(), KoinComponent {
    private val playerFactory: MediampPlayerFactory<*> by inject()

    val player: MediampPlayer = playerFactory.create(context, backgroundScope.coroutineContext)

    private val _loadState = MutableStateFlow(MaturePlayerLoadState.Resolving)
    val loadState: StateFlow<MaturePlayerLoadState> = _loadState.asStateFlow()

    val playWhenReady: StateFlow<Boolean> = player.state
        .map { it.playWhenReady }
        .stateInBackground(false)

    /** (目前位置 ms, 總長度 ms) */
    val progress: StateFlow<Pair<Long, Long>> = combine(
        player.currentPositionMillis,
        player.mediaProperties,
    ) { position, properties ->
        position to (properties?.durationMillis ?: 0L)
    }.stateInBackground(0L to 0L)

    init {
        launchInBackground {
            val ref = MatureSubjectRef(route.pluginId, route.subjectId)
            val resolved = runCatching {
                browseProvider.resolve(ref, route.channelId, route.episodeId)
            }.getOrNull()
            if (resolved == null) {
                _loadState.value = MaturePlayerLoadState.Failed
                return@launchInBackground
            }
            runCatching {
                player.setMediaData(
                    UriMediaData(resolved.url, resolved.headers, MediaExtraFiles.EMPTY),
                    playWhenReady = true,
                )
            }.onSuccess {
                _loadState.value = MaturePlayerLoadState.Playing
                recordHistory(positionMs = 0, durationMs = 0)
            }.onFailure {
                _loadState.value = MaturePlayerLoadState.Failed
            }
        }
    }

    fun togglePlayPause() {
        if (playWhenReady.value) player.pause() else player.play()
    }

    fun seekTo(positionMs: Long) {
        player.seekTo(positionMs)
    }

    private fun recordHistory(positionMs: Long, durationMs: Long) {
        launchInBackground {
            libraryRepository.recordHistory(
                MatureHistoryEntry(
                    ref = MatureSubjectRef(route.pluginId, route.subjectId),
                    title = route.title,
                    coverUrl = route.coverUrl,
                    episodeId = route.episodeId,
                    episodeTitle = route.episodeTitle,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    updatedAt = Clock.System.now().toEpochMilliseconds(),
                ),
            )
        }
    }

    override fun onCleared() {
        val (position, duration) = progress.value
        if (position > 0) {
            recordHistory(positionMs = position, durationMs = duration)
        }
        runCatching { player.close() }
        super.onCleared()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaturePlayerScreen(
    viewModel: MaturePlayerViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WynimeWindowInsets.forPageContent(),
) {
    val loadState by viewModel.loadState.collectAsStateWithLifecycle()
    val playWhenReady by viewModel.playWhenReady.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    var seekPreview by remember { mutableStateOf<Float?>(null) }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = windowInsets,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (viewModel.route.episodeTitle.isNotBlank()) {
                            "${viewModel.route.title} · ${viewModel.route.episodeTitle}"
                        } else {
                            viewModel.route.title
                        },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, null)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)
                    .testTag("mature_player_surface"),
                contentAlignment = Alignment.Center,
            ) {
                VideoPlayer(viewModel.player, Modifier.fillMaxSize())
                when (loadState) {
                    MaturePlayerLoadState.Resolving -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(color = Color.White)
                            Text(
                                stringResource(Lang.mature_player_loading),
                                color = Color.White,
                            )
                        }
                    }

                    MaturePlayerLoadState.Failed -> {
                        Text(
                            stringResource(Lang.mature_player_resolve_failed),
                            color = Color.White,
                            modifier = Modifier.testTag("mature_player_failed"),
                        )
                    }

                    MaturePlayerLoadState.Playing -> Unit
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = viewModel::togglePlayPause,
                    enabled = loadState == MaturePlayerLoadState.Playing,
                    modifier = Modifier.testTag("mature_player_play_pause"),
                ) {
                    Icon(
                        if (playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                    )
                }
                val duration = progress.second
                val position = progress.first
                Slider(
                    value = seekPreview
                        ?: if (duration > 0) position.toFloat() / duration.toFloat() else 0f,
                    onValueChange = { seekPreview = it },
                    onValueChangeFinished = {
                        val target = seekPreview
                        seekPreview = null
                        if (target != null && duration > 0) {
                            viewModel.seekTo((target * duration).toLong())
                        }
                    },
                    enabled = duration > 0,
                    modifier = Modifier.weight(1f).testTag("mature_player_seek"),
                )
                Text(
                    "${formatMillis(position)} / ${formatMillis(duration)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private fun formatMillis(millis: Long): String {
    if (millis <= 0) return "00:00"
    val totalSeconds = millis / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    fun pad(value: Long): String = value.toString().padStart(2, '0')
    return if (hours > 0) {
        "$hours:${pad(minutes)}:${pad(seconds)}"
    } else {
        "${pad(minutes)}:${pad(seconds)}"
    }
}
