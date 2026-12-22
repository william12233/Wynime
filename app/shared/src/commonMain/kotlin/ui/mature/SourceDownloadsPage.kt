package com.wynime.app.ui.mature

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.domain.mature.SourceTransfer
import com.wynime.app.domain.media.cache.engine.MediaStats
import com.wynime.app.navigation.NavRoutes
import com.wynime.app.platform.LocalContext
import com.wynime.app.tools.toProgress
import com.wynime.app.ui.download.DownloadManagementScreen
import com.wynime.app.ui.download.DownloadManagementUiState
import com.wynime.app.ui.download.components.DownloadItem
import com.wynime.app.ui.download.components.DownloadStatus
import com.wynime.app.ui.download.components.SubjectDownloadGroup
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.topic.FileSize
import com.wynime.datasources.api.topic.FileSize.Companion.bytes
import com.wynime.utils.httpdownloader.DownloadStatus as TransferStatus
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import org.koin.mp.KoinPlatform

@Composable
internal fun SourceDownloadsPage(
    windowInsets: WindowInsets,
    play: (NavRoutes.MaturePlayer) -> Unit,
    detail: (SourceTransfer) -> Unit,
) {
    val context = LocalContext.current
    val manager = remember { KoinPlatform.getKoin().get<SourceDownloads>() }
    val transfers = manager.transfers.collectAsStateWithLifecycle(emptyList())
    var speeds by remember { mutableStateOf(emptyMap<String, Long>()) }
    LaunchedEffect(manager) {
        var previous = emptyMap<String, Long>()
        var start = TimeSource.Monotonic.markNow()
        while (true) {
            delay(1000)
            val elapsed = start.elapsedNow().inWholeMilliseconds.coerceAtLeast(1)
            val now = transfers.value.associate { it.item.id.value to (it.state?.downloadedBytes ?: 0L) }
            speeds = now.mapValues { (id, value) -> (value - (previous[id] ?: value)).coerceAtLeast(0) * 1000 / elapsed }
            start = TimeSource.Monotonic.markNow()
            previous = now
        }
    }
    // Grouping/mapping/summing only reruns when transfers or the per-second
    // speeds actually change, not on every recomposition.
    val model = remember(transfers.value, speeds) {
        buildSourceDownloadsModel(transfers.value, speeds)
    }
    val byId = model.byId
    val groups = model.groups
    val stats = model.stats
    DownloadManagementScreen(
        state = DownloadManagementUiState(stats, groups),
        selfInfo = null,
        groupCover = { group ->
            byId[group.entries.first().id]?.let { SourceCover(it.item.card) }
        },
        onPlay = { entry ->
            byId[entry.id]?.item?.let { item ->
                play(NavRoutes.MaturePlayer(item.card.ref.pluginId, item.card.ref.subjectId, item.channel,
                    item.episode, item.card.title, item.name, item.card.coverUrl, downloadOnly = true))
            }
        },
        onResume = { entry -> byId[entry.id]?.let { supportTransfer(context, manager.enqueue(it.item)) } },
        onPause = { entry -> byId[entry.id]?.let { manager.pause(it.item) } },
        onDelete = { entry -> byId[entry.id]?.let { manager.delete(it.item) } },
        onViewDetail = { entry -> byId[entry.id]?.let(detail) },
        onClickLogin = {},
        windowInsets = windowInsets,
    )
}


internal class SourceDownloadsModel(
    val byId: Map<String, SourceTransfer>,
    val groups: List<SubjectDownloadGroup>,
    val stats: MediaStats,
)

internal fun buildSourceDownloadsModel(
    transfers: List<SourceTransfer>,
    speeds: Map<String, Long>,
): SourceDownloadsModel {
    val groups = transfers.groupBy { it.item.card.ref }.map { (ref, rows) ->
        val entries = rows.map { row ->
            row.toSourceDownloadItem(
                subjectId = ref.subjectId.toIntOrNull() ?: 0,
                episodeId = row.item.episode.toIntOrNull() ?: 0,
                sort = EpisodeSort(row.item.episode),
                speed = speeds[row.item.id.value],
            )
        }
        SubjectDownloadGroup(
            entries.first().subjectId, entries.first().subjectName, entries, null, sourceKey = ref.syncKey,
        )
    }
    return SourceDownloadsModel(
        byId = transfers.associateBy { it.item.id.value },
        groups = groups,
        stats = MediaStats.Zero.copy(
            downloaded = transfers.sumOf { it.state?.downloadedBytes ?: 0L }.bytes,
            downloadSpeed = speeds.values.sum().bytes,
        ),
    )
}

internal fun SourceTransfer.toSourceDownloadItem(
    subjectId: Int,
    episodeId: Int,
    sort: EpisodeSort,
    speed: Long? = null,
): DownloadItem {
    val st = state
    val id = item.id.value
    val status = when {
        failed || st?.status == TransferStatus.FAILED -> DownloadStatus.FAILED
        st == null || st.status == TransferStatus.PAUSED -> DownloadStatus.PAUSED
        st.status == TransferStatus.COMPLETED -> DownloadStatus.COMPLETED
        else -> DownloadStatus.IN_PROGRESS
    }
    val fraction = if (status == DownloadStatus.COMPLETED) 1f else
        st?.takeIf { it.totalSegments > 0 }?.let { (it.segments.count { seg -> seg.isDownloaded }.toFloat() / it.totalSegments).coerceIn(0f, 1f) }
    return DownloadItem(
        subjectId = subjectId,
        episodeId = episodeId,
        id = id,
        sort = sort,
        subjectName = item.card.title,
        displayName = item.name,
        creationTime = st?.timestamp,
        stats = DownloadItem.Stats(
            speed?.bytes ?: FileSize.Unspecified,
            fraction.toProgress(),
            if (status == DownloadStatus.COMPLETED) (st?.downloadedBytes ?: 0L).bytes else FileSize.Unspecified,
        ),
        status = status, engineKey = null, subjectCollectionType = null,
        mediaSourceId = item.card.ref.pluginId,
    )
}
