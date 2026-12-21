package com.wynime.app.domain.episode

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.MediaCacheMetadata
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn

enum class ManualSelectionResult { Selected, AlreadySelected, EpisodeChanged, MediaUnavailable }

/** The episode owns the command queue and the playback target, including local playback before search starts. */
class EpisodeMediaSelectionSession(internal val scope: CoroutineScope) {
    data class Target(val media: Media, val cache: MediaCacheMetadata? = null, val cacheId: String? = null)

    private val lock = SynchronizedObject()
    data class Choice(val target: Target? = null, val manual: Boolean = false)

    private val current = MutableStateFlow(Choice())
    val choice = current.asStateFlow()
    private val effects = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val log = logger<EpisodeMediaSelectionSession>()

    init {
        scope.launch {
            for (effect in effects) {
                try {
                    effect()
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                    log.warn(e) { "Selection preference write cancelled" }
                } catch (e: Exception) {
                    log.warn(e) { "Could not save media selection preferences" }
                }
            }
        }
    }

    fun dropFile(media: Media): ManualSelectionResult = choose(media) {}

    internal fun automatic(media: Media, expected: Media?): Boolean = synchronized(lock) {
        if (!scope.isActive || current.value.manual || current.value.target?.media != expected || current.value.target?.cache != null) {
            return@synchronized false
        }
        current.value = Choice(Target(media))
        true
    }

    fun local(
        media: Media,
        metadata: MediaCacheMetadata,
        cacheId: String,
        userInitiated: Boolean,
        deleted: Boolean = false,
    ): ManualSelectionResult = synchronized(lock) {
        if (!scope.isActive) return@synchronized ManualSelectionResult.EpisodeChanged
        if (deleted) return@synchronized ManualSelectionResult.MediaUnavailable
        if (!userInitiated && (current.value.manual || current.value.target != null)) return@synchronized ManualSelectionResult.AlreadySelected
        if (current.value.target?.cacheId == cacheId) {
            current.value = current.value.copy(manual = true)
            return@synchronized ManualSelectionResult.AlreadySelected
        }
        current.value = Choice(Target(media, metadata, cacheId), manual = userInitiated)
        ManualSelectionResult.Selected
    }

    internal fun clearFailedInitialCache(): Boolean = synchronized(lock) {
        if (current.value.manual || current.value.target?.cache == null) return@synchronized false
        current.value = Choice()
        true
    }

    internal fun choose(media: Media, afterCommit: suspend (Media?) -> Unit): ManualSelectionResult = synchronized(lock) {
        if (!scope.isActive) return@synchronized ManualSelectionResult.EpisodeChanged
        val previous = current.value.target
        if (previous != null && previous.cache == null && previous.media.mediaId == media.mediaId &&
            previous.media.mediaSourceId == media.mediaSourceId
        ) {
            current.value = Choice(previous, manual = true)
            return@synchronized ManualSelectionResult.AlreadySelected
        }
        current.value = Choice(Target(media), manual = true)
        effects.trySend { afterCommit(previous?.media) }
        ManualSelectionResult.Selected
    }
}
