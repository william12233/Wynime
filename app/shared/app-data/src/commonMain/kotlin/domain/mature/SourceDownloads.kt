package com.wynime.app.domain.mature

import androidx.datastore.core.DataStore
import com.wynime.app.domain.media.player.data.SystemFileMediaDataProvider
import com.wynime.app.domain.media.player.data.WynimeSystemFileMediaData
import com.wynime.datasources.api.topic.ResourceLocation
import com.wynime.app.domain.sourceplugin.sha256Hex
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.httpdownloader.DownloadId
import com.wynime.utils.httpdownloader.DownloadOptions
import com.wynime.utils.httpdownloader.DownloadState
import com.wynime.utils.httpdownloader.DownloadStatus
import com.wynime.utils.httpdownloader.KtorHttpDownloader
import com.wynime.utils.httpdownloader.MediaType
import com.wynime.utils.io.resolve
import com.wynime.utils.ktor.ScopedHttpClient
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.Serializable
import org.openani.mediamp.source.MediaExtraFiles

@Serializable
data class SourceDownload(
    val card: MatureSubjectCard,
    val channel: String,
    val episode: String,
    val name: String,
) {
    val id: DownloadId get() {
        val key = listOf(card.ref.pluginId, card.ref.subjectId, channel, episode)
            .joinToString("") { "${it.length}:$it" }
        return DownloadId(sha256Hex(key.encodeToByteArray()))
    }
}

@Serializable
data class SourceDownloadStore(
    val items: List<SourceDownload> = emptyList(),
    val states: List<DownloadState> = emptyList(),
)

data class SourceTransfer(val item: SourceDownload, val state: DownloadState?, val failed: Boolean)

private class SourceDownloader(client: ScopedHttpClient, root: Path, scope: CoroutineScope) :
    KtorHttpDownloader(client, SystemFileSystem, root, parentScope = scope) {
    suspend fun restore(states: List<DownloadState>) {
        init()
        _downloadStatesFlow.value = states.associate { state ->
            val restored = when (state.status) {
                DownloadStatus.COMPLETED, DownloadStatus.FAILED -> state
                else -> state.copy(status = DownloadStatus.PAUSED)
            }
            state.downloadId to DownloadEntry(job = null, state = restored)
        }.toPersistentMap()
    }
}

/** 獨立的下載引擎實例與持久化資料。只有此實例可操作專用目錄。 */
class SourceDownloads(
    private val store: DataStore<SourceDownloadStore>,
    private val provider: MatureBrowseProvider,
    client: ScopedHttpClient,
    private val root: Path,
    private val scope: CoroutineScope,
) {
    private val engine = SourceDownloader(client, root, scope)
    private val errors = MutableStateFlow(emptySet<DownloadId>())
    private val actions = Mutex()
    private val ready = scope.async(Dispatchers.IO_) {
        SystemFileSystem.createDirectories(root)
        engine.restore(store.data.first().states)
        scope.launch(Dispatchers.IO_) {
            engine.downloadStatesFlow.collect { states ->
                store.updateData { data ->
                    val ids = data.items.map { it.id }.toSet()
                    data.copy(states = states.filter { it.downloadId in ids })
                }
            }
        }
    }

    val transfers = combine(store.data, engine.downloadStatesFlow, errors) { data, states, failed ->
        val byId = states.associateBy { it.downloadId }
        data.items.map { SourceTransfer(it, byId[it.id], it.id in failed) }
    }

    suspend fun openLocalMedia(item: SourceDownload, cleanup: CoroutineScope): WynimeSystemFileMediaData? {
        ready.await()
        val state = engine.getState(item.id) ?: return null
        if (state.status != DownloadStatus.COMPLETED) return null
        val path = withContext(Dispatchers.IO_) { playablePath(state) } ?: run {
            errors.update { it + item.id }
            return null
        }
        val type = if (state.relativeOutputPath.endsWith(".ts", ignoreCase = true))
            ResourceLocation.LocalFile.FileType.MPTS
        else ResourceLocation.LocalFile.FileType.CONTAINED
        return SystemFileMediaDataProvider(path, MediaExtraFiles.EMPTY, type).open(cleanup)
    }

    private fun playablePath(state: DownloadState): Path? {
        val path = root.resolve(state.relativeOutputPath)
        try {
            val size = SystemFileSystem.metadataOrNull(path)?.size ?: return null
            if (size <= 0L) return null
            // A playlist saved as an MP4 by a URL-only type guess is not an offline video.
            if (size >= 7 && state.mediaType == MediaType.MP4) {
                SystemFileSystem.source(path).buffered().use {
                    if (it.readByteArray(7).decodeToString() == "#EXTM3U") return null
                }
            }
            return path
        } catch (_: IOException) {
            return null
        }
    }

    suspend fun completedEpisodes(item: SourceDownload): List<MatureEpisode> {
        ready.await()
        return store.data.first().items.filter {
            it.card.ref == item.card.ref && it.channel == item.channel &&
                engine.getState(it.id)?.status == DownloadStatus.COMPLETED
        }.map { MatureEpisode(it.episode, it.name) }
    }

    private fun operate(item: SourceDownload, block: suspend (DownloadId) -> Unit) =
        scope.launch(Dispatchers.IO_) {
            val id = item.id
            try {
                ready.await()
                actions.withLock {
                    errors.update { it - id }
                    block(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errors.update { it + id }
            }
        }

    fun enqueue(item: SourceDownload) = operate(item) { id ->
        store.updateData { data ->
            if (data.items.any { it.id == id }) data else data.copy(items = data.items + item)
        }
        var old = engine.getState(id)
        val invalidCompleted = old?.let {
            it.status == DownloadStatus.COMPLETED && playablePath(it) == null
        } == true
        if (!invalidCompleted && old != null && old.status !in listOf(DownloadStatus.PAUSED, DownloadStatus.FAILED)) {
            return@operate
        }
        val source = checkNotNull(provider.resolve(item.card.ref, item.channel, item.episode))
        val format = when (source.format) {
            MatureMediaFormat.HLS -> MediaType.M3U8
            MatureMediaFormat.MP4 -> MediaType.MP4
            MatureMediaFormat.WEB -> error("Download requires a direct media source")
            MatureMediaFormat.UNKNOWN -> null
        }
        val options = DownloadOptions(headers = source.headers, mediaType = format)
        if (invalidCompleted) {
            check(engine.remove(id))
            old = null
        }
        if (old == null) {
            checkNotNull(engine.downloadWithId(id, source.url, options))
        } else {
            if (old.url != source.url || old.requestHeaders != source.headers || format != null && old.mediaType != format) {
                check(engine.replaceSource(id, source.url, options))
            }
            check(engine.resume(id))
        }
    }

    fun pause(item: SourceDownload) = operate(item) { engine.pause(it) }

    fun delete(item: SourceDownload) = operate(item) { id ->
        engine.remove(id)
        store.updateData { data ->
            data.copy(items = data.items.filterNot { it.id == id }, states = data.states.filterNot { it.downloadId == id })
        }
    }
}
