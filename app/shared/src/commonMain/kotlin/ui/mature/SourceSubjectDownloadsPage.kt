package com.wynime.app.ui.mature

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.MatureChannel
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.domain.mature.SourceDownload
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.domain.mature.SourceTransfer
import com.wynime.app.platform.LocalContext
import com.wynime.app.ui.download.components.rememberDownloadSelectionState
import com.wynime.app.ui.download.subject.EpisodeDownloadItem
import com.wynime.app.ui.download.subject.SubjectDownloadActions
import com.wynime.app.ui.download.subject.SubjectDownloadsPage
import com.wynime.app.ui.download.subject.SubjectDownloadsUiState
import com.wynime.app.ui.download.subject.buildSubjectDownloadItems
import com.wynime.app.ui.foundation.widgets.BackNavigationIconButton
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.topic.UnifiedCollectionType

@Composable
internal fun SourceSubjectDownloadsPage(
    card: MatureSubjectCard,
    channel: MatureChannel?,
    loading: Boolean,
    manager: SourceDownloads,
    onBack: () -> Unit,
    onPlay: (SourceDownload) -> Unit,
    modifier: Modifier,
    windowInsets: WindowInsets,
) {
    val context = LocalContext.current
    val transfers by manager.transfers.collectAsStateWithLifecycle(emptyList())
    val episodes = channel?.episodes.orEmpty()
    val currentTransfers = sourceSubjectTransfers(transfers, card, channel)
    val positions = sourceSubjectPositions(channel, currentTransfers)
    val episodeRows = episodes.distinctBy { it.id }.map { episode ->
        val index = positions.getValue(episode.id)
        EpisodeDownloadItem(index, EpisodeSort(index + 1), episode.name, UnifiedCollectionType.NOT_COLLECTED, true)
    }
    val downloadRows = currentTransfers.map { transfer ->
        val index = positions.getValue(transfer.item.episode)
        transfer.toSourceDownloadItem(subjectId = 0, episodeId = index, sort = EpisodeSort(index + 1))
    }
    val byId = currentTransfers.associate { it.item.id.value to it.item }
    val selection = rememberDownloadSelectionState()
    fun start(item: SourceDownload) = supportTransfer(context, manager.enqueue(item))

    SubjectDownloadsPage(
        state = SubjectDownloadsUiState(
            title = card.title,
            items = buildSubjectDownloadItems(episodeRows, downloadRows),
            downloads = downloadRows,
            totalEpisodes = episodeRows.size,
            episodesLoading = loading,
            downloadsLoading = false,
        ),
        selection = selection,
        actions = SubjectDownloadActions(
            download = { index ->
                channel?.let { active ->
                    active.episodes.firstOrNull { positions[it.id] == index }?.let { episode ->
                        start(SourceDownload(card, active.id, episode.id, episode.name))
                    }
                }
            },
            cancelRequest = {},
            pause = { ids -> ids.mapNotNull(byId::get).forEach { manager.pause(it) } },
            resume = { ids -> ids.mapNotNull(byId::get).forEach(::start) },
            delete = { ids -> ids.mapNotNull(byId::get).forEach { manager.delete(it) } },
            pauseAll = { downloadRows.filter { !it.isFinished && !it.isPaused && !it.isFailed }
                .mapNotNull { byId[it.id] }.forEach { manager.pause(it) } },
            resumeAll = { downloadRows.filter { it.isPaused }.mapNotNull { byId[it.id] }.forEach(::start) },
            reload = {},
        ),
        sourceInfoProvider = null,
        onPlay = { entry -> byId[entry.id]?.let(onPlay) },
        onViewDetail = null,
        modifier = modifier,
        windowInsets = windowInsets,
        navigationIcon = { BackNavigationIconButton(onBack) },
    )
}

internal fun sourceSubjectTransfers(
    transfers: List<SourceTransfer>,
    card: MatureSubjectCard,
    channel: MatureChannel?,
): List<SourceTransfer> = transfers.filter {
    it.item.card.ref == card.ref && it.item.channel == channel?.id
}

// The numeric positions are confined to the download UI; operations use the
// original plugin identifier and the immutable SourceDownload identity.
internal fun sourceSubjectPositions(
    channel: MatureChannel?,
    transfers: List<SourceTransfer>,
): Map<String, Int> = (channel?.episodes.orEmpty().map { it.id } + transfers.map { it.item.episode })
    .distinct().withIndex().associate { (index, id) -> id to index }
