package com.wynime.app.ui.mature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.wynime.app.domain.mature.MatureBrowseProvider
import com.wynime.app.domain.mature.MatureChannel
import com.wynime.app.domain.mature.MatureEpisode
import com.wynime.app.domain.mature.MatureLibraryRepository
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.MatureSubjectDetail
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.foundation.AsyncImage
import com.wynime.app.ui.foundation.layout.WynimeWindowInsets
import com.wynime.app.ui.foundation.launchInBackground
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.mature_detail_favorite
import com.wynime.app.ui.lang.mature_detail_favorited
import com.wynime.app.ui.lang.mature_detail_load_failed
import com.wynime.app.ui.lang.mature_detail_no_episodes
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
fun MatureDetailScreen(
    viewModel: MatureDetailViewModel,
    onNavigateBack: () -> Unit,
    onClickEpisode: (channel: MatureChannel, episode: MatureEpisode) -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WynimeWindowInsets.forPageContent(),
) {
    val card = viewModel.card
    val isFavorite by viewModel.isFavorite.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedChannelId by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }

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
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Surface(
                    modifier = Modifier.width(140.dp).aspectRatio(3f / 4f),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        val coverUrl = state.detail?.card?.coverUrl ?: card.coverUrl
                        if (coverUrl != null) {
                            AsyncImage(
                                model = coverUrl,
                                contentDescription = card.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        state.detail?.card?.title ?: card.title,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    card.episodeText?.let { episodeText ->
                        Text(
                            episodeText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (isFavorite) {
                        OutlinedButton(
                            onClick = viewModel::toggleFavorite,
                            modifier = Modifier.testTag("mature_detail_favorite_button"),
                        ) {
                            Icon(Icons.Rounded.Favorite, null)
                            Text(
                                stringResource(Lang.mature_detail_favorited),
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    } else {
                        Button(
                            onClick = viewModel::toggleFavorite,
                            modifier = Modifier.testTag("mature_detail_favorite_button"),
                        ) {
                            Icon(Icons.Rounded.FavoriteBorder, null)
                            Text(
                                stringResource(Lang.mature_detail_favorite),
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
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
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("mature_episode_list"),
                        ) {
                            episodes.forEach { episode ->
                                OutlinedButton(
                                    onClick = { onClickEpisode(selectedChannel, episode) },
                                    modifier = Modifier.testTag("mature_episode_${episode.id}"),
                                ) {
                                    Text(episode.name)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
