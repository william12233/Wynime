package com.wynime.app.ui.mature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.utils.httpdownloader.DownloadStatus
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureChannel
import com.wynime.app.domain.mature.MatureEpisode
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectDetail
import com.wynime.app.domain.mature.SourceDownload
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.platform.LocalContext
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.layout.currentWindowAdaptiveInfo1
import com.wynime.app.ui.foundation.layout.isWidthAtLeastMedium
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.mature_detail_favorite
import com.wynime.app.ui.lang.mature_detail_favorited
import com.wynime.app.ui.lang.mature_detail_load_failed
import com.wynime.app.ui.lang.mature_detail_no_episodes
import com.wynime.app.ui.subject.details.components.SubjectDetailsHeaderCompact
import com.wynime.app.ui.subject.details.components.SubjectDetailsHeaderWide
import kotlinx.coroutines.flow.MutableStateFlow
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
) : AbstractViewModel() {
    val downloads = KoinPlatform.getKoin().get<SourceDownloads>()
    val history = libraryRepository.history
    private val _isFavorite = MutableStateFlow(false)
    val isFavorite: StateFlow<Boolean> = _isFavorite.asStateFlow()

    private val _uiState = MutableStateFlow(MatureDetailUiState())
    val uiState: StateFlow<MatureDetailUiState> = _uiState.asStateFlow()

    init {
        launchInBackground {
            _isFavorite.value = libraryRepository.isFavorite(card.ref)
        }
        launchInBackground {
            val detail = runCatching { browseProvider.subjectDetail(card.ref) }.getOrNull()
            _uiState.value = MatureDetailUiState(
                isLoading = false,
                detail = detail,
                loadFailed = detail == null,
            )
        }
    }

    fun toggleFavorite() {
        launchInBackground {
            if (_isFavorite.value) {
                libraryRepository.removeFavorite(card.ref)
                _isFavorite.value = false
            } else {
                libraryRepository.addFavorite(_uiState.value.detail?.card ?: card)
                _isFavorite.value = true
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SourceDetailsPage(
    viewModel: MatureDetailViewModel,
    onNavigateBack: () -> Unit,
    onClickEpisode: (channel: MatureChannel, episode: MatureEpisode) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WynimeWindowInsets.forPageContent(),
) {
    val card = viewModel.card
    val context = LocalContext.current
    val history by viewModel.history.collectAsStateWithLifecycle(emptyList())
    val last = history.firstOrNull { it.ref == card.ref }
    val transfers by viewModel.downloads.transfers.collectAsStateWithLifecycle(emptyList())
    val queued = transfers.filter { !it.failed && it.state?.status != DownloadStatus.FAILED }
        .map { Triple(it.item.card.ref, it.item.channel, it.item.episode) }.toSet()
    val cached = transfers.filter { it.state?.status == DownloadStatus.COMPLETED }
        .map { Triple(it.item.card.ref, it.item.channel, it.item.episode) }.toSet()
    val isFavorite by viewModel.isFavorite.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedChannelId by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = windowInsets,
        topBar = {
            TopAppBar(
                title = { Text(state.detail?.card?.title ?: card.title) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, null)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val subject = state.detail?.card ?: card
            val title: @Composable () -> Unit = { Text(subject.title) }
            val cover: @Composable () -> Unit = { SourceCover(subject) }
            val favorite: @Composable () -> Unit = {
                OutlinedButton(onClick = viewModel::toggleFavorite, modifier = Modifier.testTag("mature_detail_favorite_button")) {
                    Icon(if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null)
                    Text(stringResource(if (isFavorite) Lang.mature_detail_favorited else Lang.mature_detail_favorite))
                }
            }
            val info: @Composable () -> Unit = { subject.episodeText?.let { Text(it) } }
            val tags = state.detail?.tags.orEmpty().joinToString(" · ")
            if (currentWindowAdaptiveInfo1().isWidthAtLeastMedium) {
                SubjectDetailsHeaderWide(
                    subject.coverUrl, title, { Text(tags) }, info, favorite, {}, {}, {}, cover = cover,
                )
            } else {
                SubjectDetailsHeaderCompact(
                    subject.coverUrl, title, title, { Text(tags) }, info, favorite, {}, {}, {}, cover = cover,
                )
            }

            when {
                state.isLoading -> {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                state.loadFailed -> {
                    Text(
                        stringResource(Lang.mature_detail_load_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("mature_detail_load_failed"),
                    )
                }

                else -> {
                    state.detail?.description?.takeIf { it.isNotBlank() }?.let { Text(it) }
                    val channels = state.detail?.channels.orEmpty()
                    val selectedChannel = channels.firstOrNull { it.id == selectedChannelId }
                        ?: channels.firstOrNull()
                    if (channels.size > 1) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    val episodes = selectedChannel?.episodes.orEmpty()
                    if (selectedChannel == null || episodes.isEmpty()) {
                        Text(
                            stringResource(Lang.mature_detail_no_episodes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("mature_detail_no_episodes"),
                        )
                    } else {
                        var selecting by remember(selectedChannel.id) { mutableStateOf(false) }
                        var reversed by rememberSaveable { mutableStateOf(false) }
                        var chosen by remember(selectedChannel.id) { mutableStateOf(emptySet<String>()) }
                        fun download(ep: MatureEpisode) = SourceDownload(
                            state.detail?.card ?: card, selectedChannel.id, ep.id, ep.name,
                        )
                        fun queuedEpisode(ep: MatureEpisode) = Triple(card.ref, selectedChannel.id, ep.id) in queued
                        val resume = episodes.firstOrNull { it.id == last?.episodeId }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onClickEpisode(selectedChannel, resume ?: episodes.first()) }) {
                                Text(if (resume == null) "開始播放" else "繼續播放 · ${resume.name}")
                            }
                            OutlinedButton(onClick = { reversed = !reversed }) { Text(if (reversed) "正序" else "倒序") }
                            OutlinedButton(onClick = { selecting = !selecting }) { Text(if (selecting) "取消" else "下載") }
                        }
                        if (selecting) {
                            val available = episodes.filterNot { queuedEpisode(it) }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { chosen = available.map { it.id }.toSet() }) { Text("全選") }
                                Button(enabled = chosen.isNotEmpty(), onClick = {
                                    available.filter { it.id in chosen }.forEach { supportTransfer(context, viewModel.downloads.enqueue(download(it))) }
                                    selecting = false
                                    chosen = emptySet()
                                }) { Text("下載所選 (${chosen.size})") }
                            }
                        }
                        val indexed = episodes.withIndex().toList()
                        Column(modifier = Modifier.testTag("mature_episode_list")) {
                            (if (reversed) indexed.asReversed() else indexed).forEach { (index, episode) ->
                                MatureEpisodeRow(
                                    episode = episode,
                                    index = index,
                                    selected = !selecting && episode.id == last?.episodeId,
                                    checkedForDownload = if (selecting) episode.id in chosen else null,
                                    cached = Triple(card.ref, selectedChannel.id, episode.id) in cached,
                                    enabled = !selecting || !queuedEpisode(episode),
                                    onClick = {
                                        if (!selecting) onClickEpisode(selectedChannel, episode)
                                        else chosen = if (episode.id in chosen) chosen - episode.id else chosen + episode.id
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
