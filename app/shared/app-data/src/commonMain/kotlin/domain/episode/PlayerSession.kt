package com.wynime.app.domain.episode

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource
import com.wynime.app.domain.media.hls.HlsPlaybackOptions
import com.wynime.app.domain.media.hls.HlsProbeOutcome
import com.wynime.app.domain.media.hls.HlsPlaybackPreparer
import com.wynime.app.domain.media.hls.HlsPlaybackProxySession
import com.wynime.app.domain.media.hls.isCandidateHlsUri
import com.wynime.app.domain.media.player.prefetch.MediaPrefetchController
import com.wynime.app.domain.media.fetch.MediaFetchSession
import com.wynime.app.domain.media.resolver.EpisodeMetadata
import com.wynime.app.domain.media.resolver.MediaResolutionException
import com.wynime.app.domain.media.playability.PlayabilityCache
import com.wynime.app.domain.media.playability.PlayabilityFailureReason
import com.wynime.app.domain.media.playability.PlayabilityState
import com.wynime.app.domain.media.playability.StreamFormat
import com.wynime.app.domain.media.resolver.HttpStreamingMediaDataProvider
import com.wynime.app.domain.media.player.data.MediaDataProvider
import com.wynime.app.domain.media.resolver.MediaResolver
import com.wynime.app.domain.media.resolver.toMediampMediaExtraFiles
import com.wynime.app.domain.media.resolver.MediaSourceOpenException
import com.wynime.app.domain.media.resolver.OpenFailures
import com.wynime.app.domain.media.resolver.ResolutionFailures
import com.wynime.app.domain.media.resolver.UnsupportedMediaException
import com.wynime.app.domain.media.selector.MediaSelector
import com.wynime.app.domain.player.VideoLoadingState
import com.wynime.app.domain.settings.GetVideoScaffoldConfigUseCase
import com.wynime.app.domain.sourceplugin.SourcePluginFailure
import com.wynime.app.domain.sourceplugin.safeSourceUrl
import com.wynime.app.domain.sourceplugin.sourceFailureDiagnostics
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.topic.ResourceLocation
import com.wynime.source.plugin.api.SourceResultStatus
import com.wynime.source.plugin.api.SourceTracePhase
import com.wynime.utils.logging.error
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import org.koin.core.Koin
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.PlaybackException
import org.openani.mediamp.source.MediaData
import org.openani.mediamp.source.UriMediaData
import kotlin.coroutines.CoroutineContext

class MediaFetchSelectBundle(
    val mediaFetchSession: MediaFetchSession,
    val mediaSelector: MediaSelector,
)

class PlayerSession(
    val player: MediampPlayer,
    koin: Koin,
    backgroundScope: CoroutineScope,
    private val mainDispatcher: CoroutineContext = Dispatchers.Main.immediate,
) {
    private val sessionScope = backgroundScope
    private var readyWatcher: Job? = null
    val mediaResolver: MediaResolver by koin.inject()
    private val hlsPlaybackPreparer: HlsPlaybackPreparer by koin.inject()
    private val getVideoScaffoldConfigUseCase: GetVideoScaffoldConfigUseCase by koin.inject()

    private val hlsPlaybackProxySessionFlow = MutableStateFlow<HlsPlaybackProxySession?>(null)
    private var hlsPlaybackProxySession: HlsPlaybackProxySession?
        get() = hlsPlaybackProxySessionFlow.value
        set(value) {
            hlsPlaybackProxySessionFlow.value = value
        }

    val prefetchController: MediaPrefetchController = MediaPrefetchController(
        player,
        hlsPlaybackProxySessionFlow,
        backgroundScope,
    )

    private val _videoLoadingStateFlow: MutableStateFlow<VideoLoadingState> =
        MutableStateFlow(VideoLoadingState.Initial)

    @Volatile
    private var loadGeneration = 0

    val videoLoadingState: StateFlow<VideoLoadingState> get() = _videoLoadingStateFlow.asStateFlow()

    suspend fun loadMedia(media: Media?, episodeInfo: EpisodeMetadata): Boolean = coroutineScope {
        val generation = ++loadGeneration
        val backgroundScope = this
        val loadStarted = TimeSource.Monotonic.markNow()
        _videoLoadingStateFlow.value = VideoLoadingState.Initial
        stopPlayback()
        if (media == null) {
            return@coroutineScope false
        }

        var preparedHlsPlaybackProxySession: HlsPlaybackProxySession? = null
        var loaded = false
        try {
            _videoLoadingStateFlow.value = VideoLoadingState.ResolvingSource
            val resolveStarted = TimeSource.Monotonic.markNow()
            val source = try {
                resolveWithPlayabilityCache(media, episodeInfo)
            } finally {
                logger.info {
                    "playback_timing phase=media_resolve source=${media.mediaSourceId} " +
                        "elapsed_ms=${resolveStarted.elapsedNow().inWholeMilliseconds}"
                }
            }
            _videoLoadingStateFlow.compareAndSet(
                VideoLoadingState.ResolvingSource,
                VideoLoadingState.DecodingData,
            )

            val openStarted = TimeSource.Monotonic.markNow()
            val data = try {
                source.open(scopeForCleanup = backgroundScope)
            } finally {
                logger.info {
                    "playback_timing phase=media_open source=${media.mediaSourceId} " +
                        "elapsed_ms=${openStarted.elapsedNow().inWholeMilliseconds}"
                }
            }
            val hlsPrepareStarted = TimeSource.Monotonic.markNow()
            val prepared = prepareHlsPlaybackIfEnabled(data, source)
            preparedHlsPlaybackProxySession = prepared.session
            if (prepared.probeOutcome is HlsProbeOutcome.DefinitiveFailure) {
                // Proven dead manifest: classify, negative-cache, and let the
                // error handler switch to the next verified line.
                PlayabilityCache.markPlaybackFailed(
                    media.mediaId, PlayabilityFailureReason.BadManifest,
                )
                _videoLoadingStateFlow.value = VideoLoadingState.PlayabilityFailed(
                    PlayabilityFailureReason.BadManifest,
                )
                stopPlayback()
                return@coroutineScope false
            }
            val preparedData = prepared.data
            logger.info {
                "playback_timing phase=media_prepare source=${media.mediaSourceId} " +
                    "elapsed_ms=${hlsPrepareStarted.elapsedNow().inWholeMilliseconds}"
            }

            logger.info { "Set media data to player: host=${preparedData.uri.substringAfter("://", "").substringBefore('/').substringBefore('?').ifBlank { "local" }}" }

            val playerSetStarted = TimeSource.Monotonic.markNow()
            ensureActive()
            player.setMediaData(preparedData, playWhenReady = true)
            logger.info {
                "playback_timing phase=player_set_media source=${media.mediaSourceId} " +
                    "elapsed_ms=${playerSetStarted.elapsedNow().inWholeMilliseconds} " +
                    "total_ms=${loadStarted.elapsedNow().inWholeMilliseconds}"
            }
            ensureActive()
            hlsPlaybackProxySession = preparedHlsPlaybackProxySession
            preparedHlsPlaybackProxySession = null
            traceSourcePlaybackResult(media, SourceResultStatus.SUCCESS)

            // Succeed means the player actually reached Ready (first frame
            // pipeline), not merely that setMediaData accepted the data.
            readyWatcher?.cancel()
            readyWatcher = sessionScope.launch {
                player.state.first { it.mediaStatus == MediaStatus.Ready }
                if (generation == loadGeneration &&
                    _videoLoadingStateFlow.value == VideoLoadingState.DecodingData
                ) {
                    _videoLoadingStateFlow.value = VideoLoadingState.Succeed
                }
            }
            loaded = true
        } catch (e: PlayabilityFailedException) {
            // State already set to the classified failure; error handler switches lines.
            stopPlayback()
        } catch (e: UnsupportedMediaException) {
            logger.warn { IllegalStateException("Failed to resolve video source, unsupported media", e) }
            _videoLoadingStateFlow.value = VideoLoadingState.UnsupportedMedia
            stopPlayback()
        } catch (e: MediaSourceOpenException) {
            val sourceError = sourcePlaybackError(
                media = media,
                status = SourceResultStatus.MEDIA_UNREACHABLE,
                reason = e.reason.name,
                retryable = true,
            )
            if (sourceError != null) {
                _videoLoadingStateFlow.value = sourceError
            } else {
                logger.warn {
                    IllegalStateException(
                        "Failed to resolve video source due to VideoSourceOpenException",
                        e,
                    )
                }
                _videoLoadingStateFlow.value = when (e.reason) {
                    OpenFailures.NO_MATCHING_FILE -> VideoLoadingState.NoMatchingFile
                    OpenFailures.UNSUPPORTED_VIDEO_SOURCE -> VideoLoadingState.UnsupportedMedia
                    OpenFailures.ENGINE_DISABLED -> VideoLoadingState.UnsupportedMedia
                }
            }
            stopPlayback()
        } catch (e: SourcePluginFailure) {
            traceSourcePlaybackResult(media, e.status, e.diagnostics.failureReason)
            logger.warn {
                "Source plugin playback failed: status=${e.status.name} " +
                    "provider=${e.diagnostics.provider} traceId=${e.diagnostics.traceId}"
            }
            _videoLoadingStateFlow.value = VideoLoadingState.SourceError(
                status = e.status,
                diagnostics = e.diagnostics,
                requiresVerification = e.requiresVerification,
                retryable = e.retryable,
            )
            PlayabilityCache.markPlaybackFailed(media.mediaId)
            stopPlayback()
        } catch (e: MediaResolutionException) {
            logger.warn {
                IllegalStateException(
                    "Failed to resolve video source due to VideoSourceResolutionException",
                    e,
                )
            }
            _videoLoadingStateFlow.value = when (e.reason) {
                ResolutionFailures.FETCH_TIMEOUT -> VideoLoadingState.ResolutionTimedOut
                ResolutionFailures.ENGINE_ERROR -> VideoLoadingState.UnknownError(e)
                ResolutionFailures.NETWORK_ERROR -> VideoLoadingState.NetworkError
                ResolutionFailures.NO_MATCHING_RESOURCE -> VideoLoadingState.NoMatchingFile
            }
            stopPlayback()
        } catch (e: CancellationException) {
            _videoLoadingStateFlow.value = VideoLoadingState.Cancelled
            throw e
        } catch (e: LinkageError) {
            val sourceError = sourcePlaybackError(
                media = media,
                status = SourceResultStatus.PLUGIN_ERROR,
                reason = e::class.simpleName,
                retryable = false,
            )
            if (sourceError != null) {
                _videoLoadingStateFlow.value = sourceError
            } else {
                logger.error { IllegalStateException("Plugin linkage failure while opening media", e) }
                _videoLoadingStateFlow.value = VideoLoadingState.UnknownError(e)
            }
            stopPlayback()
        } catch (e: Error) {
            throw e
        } catch (e: ClassCastException) {
            val sourceError = sourcePlaybackError(
                media = media,
                status = SourceResultStatus.PLUGIN_ERROR,
                reason = e::class.simpleName,
                retryable = false,
            )
            if (sourceError != null) {
                _videoLoadingStateFlow.value = sourceError
            } else {
                logger.error { IllegalStateException("Plugin contract type failure while opening media", e) }
                _videoLoadingStateFlow.value = VideoLoadingState.UnknownError(e)
            }
            stopPlayback()
        } catch (e: PlaybackException) {
            val sourceError = sourcePlaybackError(
                media = media,
                status = SourceResultStatus.PLAYBACK_ERROR,
                reason = e::class.simpleName,
                retryable = false,
            )
            if (sourceError != null) {
                _videoLoadingStateFlow.value = sourceError
            } else {
                traceSourcePlaybackResult(media, SourceResultStatus.PLAYBACK_ERROR, e::class.simpleName)
                logger.warn { IllegalStateException("Player rejected the media data", e) }
                _videoLoadingStateFlow.value = VideoLoadingState.UnknownError(e)
            }
            stopPlayback()
        } catch (e: Throwable) {
            val sourceError = sourcePlaybackError(
                media = media,
                status = SourceResultStatus.PLAYBACK_ERROR,
                reason = e::class.simpleName,
                retryable = true,
            )
            if (sourceError != null) {
                _videoLoadingStateFlow.value = sourceError
            } else {
                traceSourcePlaybackResult(media, SourceResultStatus.PLAYBACK_ERROR, e::class.simpleName)
                logger.error { IllegalStateException("Failed to resolve video source with unknown error", e) }
                _videoLoadingStateFlow.value = VideoLoadingState.UnknownError(e)
            }
            stopPlayback()
        } finally {
            preparedHlsPlaybackProxySession?.close()
        }
        loaded
    }

    suspend fun stopPlayback() {
        stopPlayer()
        closeHlsPlaybackProxySession()
    }

    fun close() {
        closeHlsPlaybackProxySession()
        player.close()
    }

    private suspend fun stopPlayer() {
        withContext(mainDispatcher) {
            player.stopPlayback()
        }
    }

    private suspend fun prepareHlsPlaybackIfEnabled(
        data: MediaData,
        source: MediaDataProvider<*>,
    ): PreparedMediaData {
        if (data !is UriMediaData) {
            return PreparedMediaData(data)
        }
        val declaredFormat = (source as? HttpStreamingMediaDataProvider)?.declaredFormat
        val isDeclaredHls = declaredFormat == StreamFormat.HLS
        if (!isDeclaredHls && !data.uri.isCandidateHlsUri()) {
            return PreparedMediaData(data)
        }
        val config = getVideoScaffoldConfigUseCase.invoke().first()
        val options = HlsPlaybackOptions(
            filterSegments = config.enableExperimentalHlsSegmentFiltering,

            proxySegments = true,
            prefetchSegments = config.autoSkipOpEd,
            isDeclaredHls = isDeclaredHls,
        )
        val result = hlsPlaybackPreparer.prepare(data, options)
        return PreparedMediaData(result.data, result.session, result.probeOutcome)
    }

    /**
     * Reuses a fresh verified stream, or joins in-flight verification
     * (manual tap on a Checking line) instead of resolving a second time.
     * A verified-dead result fails classified; unknown falls through to a
     * normal resolve so the user can still try the line.
     */
    private suspend fun resolveWithPlayabilityCache(
        media: Media,
        episodeInfo: EpisodeMetadata,
    ): MediaDataProvider<*> {
        val cached = PlayabilityCache.getFresh(media.mediaId)
        if (cached is PlayabilityState.Verified && !cached.stream.isLocal) {
            return HttpStreamingMediaDataProvider(
                uri = cached.stream.uri,
                originalTitle = media.originalTitle,
                headers = cached.stream.headers,
                extraFiles = media.extraFiles.toMediampMediaExtraFiles(),
                declaredFormat = cached.stream.format,
                expiresAtMillis = cached.stream.expiresAtMillis,
            )
        }
        val inFlight = PlayabilityCache.inFlight(media.mediaId)
        if (inFlight != null) {
            val joined = withTimeoutOrNull(PLAYABILITY_JOIN_TIMEOUT_MILLIS) {
                try {
                    inFlight.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null
                }
            }
            when (joined) {
                is PlayabilityState.Verified -> if (!joined.stream.isLocal) {
                    return HttpStreamingMediaDataProvider(
                        uri = joined.stream.uri,
                        originalTitle = media.originalTitle,
                        headers = joined.stream.headers,
                        extraFiles = media.extraFiles.toMediampMediaExtraFiles(),
                        declaredFormat = joined.stream.format,
                        expiresAtMillis = joined.stream.expiresAtMillis,
                    )
                }
                is PlayabilityState.Failed -> {
                    _videoLoadingStateFlow.value = VideoLoadingState.PlayabilityFailed(joined.reason)
                    throw PlayabilityFailedException(joined.reason)
                }
                else -> Unit // Unknown/timeout: fall through to normal resolve.
            }
        }
        return mediaResolver.resolve(media, episodeInfo)
    }

    private class PlayabilityFailedException(
        val reason: PlayabilityFailureReason,
    ) : Exception("Playability verification failed: $reason")

    private fun closeHlsPlaybackProxySession() {
        hlsPlaybackProxySession?.close()
        hlsPlaybackProxySession = null
    }

    private fun traceSourcePlaybackResult(media: Media?, status: SourceResultStatus, detail: String? = null) {
        val reference = media?.download as? ResourceLocation.SourcePluginMedia ?: return
        val traceId = reference.traceId.ifBlank { "-" }
        logger.info {
            "source_trace phase=PLAYBACK_RESULT traceId=$traceId provider=${reference.pluginId} " +
                "status=${status.name} url=${safeSourceUrl(reference.uri)} detail=${detail.orEmpty()}"
        }
    }

    private fun sourcePlaybackError(
        media: Media?,
        status: SourceResultStatus,
        reason: String?,
        retryable: Boolean,
    ): VideoLoadingState.SourceError? {
        val reference = media?.download as? ResourceLocation.SourcePluginMedia ?: return null
        val diagnostics = sourceFailureDiagnostics(
            traceId = reference.traceId.ifBlank { "-" },
            provider = reference.pluginId,
            entryPoint = SourceTracePhase.PLAYBACK_RESULT.name,
            status = status,
            url = reference.uri,
            failureReason = reason,
        )
        traceSourcePlaybackResult(media, status, reason)
        return VideoLoadingState.SourceError(
            status = status,
            diagnostics = diagnostics,
            requiresVerification = false,
            retryable = retryable,
        )
    }

    companion object {
        private val logger = logger<PlayerSession>()
        const val PLAYABILITY_JOIN_TIMEOUT_MILLIS = 12_000L
    }

    private data class PreparedMediaData(
        val data: MediaData,
        val session: HlsPlaybackProxySession? = null,
        val probeOutcome: HlsProbeOutcome = HlsProbeOutcome.NotProbed,
    )

}

