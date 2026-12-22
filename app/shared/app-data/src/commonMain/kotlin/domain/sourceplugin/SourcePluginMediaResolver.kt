package com.wynime.app.domain.sourceplugin

import com.wynime.app.domain.media.playability.PlayabilityCache
import com.wynime.app.domain.media.playability.PlayabilityState
import com.wynime.app.domain.media.playability.ProbeOutcome
import com.wynime.app.domain.media.playability.StreamFormat
import com.wynime.app.domain.media.playability.StreamProber
import com.wynime.app.domain.media.playability.VerifiedStream
import com.wynime.app.domain.media.player.data.MediaDataProvider
import com.wynime.app.domain.media.resolver.DownloadMediaResolver
import com.wynime.app.domain.media.resolver.EpisodeMetadata
import com.wynime.app.domain.media.resolver.HttpStreamingMediaDataProvider
import com.wynime.app.domain.media.resolver.MediaResolver
import com.wynime.app.domain.media.resolver.UnsupportedMediaException
import com.wynime.app.domain.media.resolver.toMediampMediaExtraFiles
import com.wynime.datasources.api.DefaultMedia
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.topic.ResourceLocation
import com.wynime.source.plugin.api.ResolvedMediaFormat
import com.wynime.source.plugin.api.SourcePluginException
import com.wynime.source.plugin.api.SourceResultStatus
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.SourceTracePhase
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.platform.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

class SourcePluginMediaResolver(
    private val registry: SourcePluginRegistry,
    private val webResolver: MediaResolver,
    private val streamProber: StreamProber? = null,
) : MediaResolver, DownloadMediaResolver {
    private val logger = logger<SourcePluginMediaResolver>()

    override fun supports(media: Media): Boolean = media.download is ResourceLocation.SourcePluginMedia

    override suspend fun resolve(media: Media, episode: EpisodeMetadata): MediaDataProvider<*> {
        return resolveInternal(media, episode, SourceTracePhase.PLAY_RESOLVE)
    }

    override suspend fun resolveForDownload(media: Media, episode: EpisodeMetadata): MediaDataProvider<*> {
        return resolveInternal(media, episode, SourceTracePhase.DOWNLOAD_RESOLVE)
    }

    private suspend fun resolveInternal(
        media: Media,
        episode: EpisodeMetadata,
        phase: SourceTracePhase,
    ): MediaDataProvider<*> {
        val reference = media.download as? ResourceLocation.SourcePluginMedia
            ?: throw UnsupportedMediaException(media)
        val traceId = reference.traceId.ifBlank { Uuid.randomString() }
        // A fresh verified stream from background probing is reused as-is:
        // re-resolving can burn one-time tokens and doubles source traffic.
        (PlayabilityCache.getFresh(media.mediaId) as? PlayabilityState.Verified)?.let { verified ->
            if (!verified.stream.isLocal) {
                return HttpStreamingMediaDataProvider(
                    uri = verified.stream.uri,
                    originalTitle = media.originalTitle,
                    headers = verified.stream.headers,
                    extraFiles = media.extraFiles.toMediampMediaExtraFiles(),
                    declaredFormat = verified.stream.format,
                    expiresAtMillis = verified.stream.expiresAtMillis,
                )
            }
        }
        val resolved = try {
            withTimeoutOrNull(RESOLVE_TIMEOUT_MILLIS) {
                registry.resolve(
                    SourceResolveRequest(
                        subjectId = reference.subjectId,
                        channelId = reference.channelId,
                        episodeId = reference.episodeId,
                        episodeSort = episode.sort.number,
                        episodeEp = episode.ep?.toString(),
                        pluginId = reference.pluginId,
                        traceId = traceId,
                        entryPoint = phase.name,
                    ),
                )
            } ?: throw SourcePluginFailure(
                status = SourceResultStatus.TIMEOUT,
                diagnostics = sourceFailureDiagnostics(
                    traceId = traceId,
                    provider = reference.pluginId,
                    entryPoint = phase.name,
                    status = SourceResultStatus.TIMEOUT,
                    url = reference.uri,
                    failureReason = "resolve timed out after ${RESOLVE_TIMEOUT_MILLIS}ms",
                ),
                retryable = true,
            )
        } catch (error: SourcePluginFailure) {
            trace(traceId, reference, phase, error.status, error.message)
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: SourcePluginException) {
            // The plugin classified its own failure; keep that classification
            // (and the retry decision derived from it) instead of flattening
            // it into RESOLVE_ERROR. Plugins that throw anything else keep
            // the flattening below.
            val failure = sourcePluginFailureFromException(
                traceId = traceId,
                provider = reference.pluginId,
                entryPoint = phase.name,
                url = reference.uri,
                error = error,
            )
            trace(traceId, reference, phase, failure.status, failure.message)
            throw failure
        } catch (error: LinkageError) {
            val failure = sourcePluginBoundaryFailure(
                traceId = traceId,
                provider = reference.pluginId,
                entryPoint = phase.name,
                fallbackStatus = SourceResultStatus.RESOLVE_ERROR,
                error = error,
                url = reference.uri,
                retryable = false,
            )
            trace(traceId, reference, phase, failure.status, failure.message)
            throw failure
        } catch (error: ClassCastException) {
            val failure = sourcePluginBoundaryFailure(
                traceId = traceId,
                provider = reference.pluginId,
                entryPoint = phase.name,
                fallbackStatus = SourceResultStatus.RESOLVE_ERROR,
                error = error,
                url = reference.uri,
                retryable = false,
            )
            trace(traceId, reference, phase, failure.status, failure.message)
            throw failure
        } catch (error: Error) {
            throw error
        } catch (error: Throwable) {
            val failure = SourcePluginFailure(
                status = SourceResultStatus.RESOLVE_ERROR,
                diagnostics = sourceFailureDiagnostics(
                    traceId = traceId,
                    provider = reference.pluginId,
                    entryPoint = phase.name,
                    status = SourceResultStatus.RESOLVE_ERROR,
                    url = reference.uri,
                    failureReason = error::class.simpleName,
                ),
                retryable = true,
                cause = error,
            )
            trace(traceId, reference, phase, failure.status, failure.message)
            throw failure
        }
        trace(traceId, reference, phase, SourceResultStatus.SUCCESS)
        val scheme = resolved.url.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https") {
            val failure = SourcePluginFailure(
                status = SourceResultStatus.MEDIA_UNREACHABLE,
                diagnostics = sourceFailureDiagnostics(
                    traceId = traceId,
                    provider = reference.pluginId,
                    entryPoint = SourceTracePhase.FINAL_MEDIA_CHECK.name,
                    status = SourceResultStatus.MEDIA_UNREACHABLE,
                    url = resolved.url,
                    failureReason = "unsupported media URL scheme",
                ),
                retryable = false,
            )
            trace(traceId, reference, SourceTracePhase.FINAL_MEDIA_CHECK, failure.status, failure.message)
            throw failure
        }
        trace(traceId, reference, SourceTracePhase.FINAL_MEDIA_CHECK, SourceResultStatus.SUCCESS, resolved.format.name)
        val requestHeaders = resolved.requestHeaders().withDefaultSourceUserAgent()
        val expiresAtMillis = resolved.expiresAt?.toEpochMilliseconds()
        if (resolved.format == ResolvedMediaFormat.UNKNOWN && streamProber != null) {
            // UNKNOWN is not a success: probe the bytes and classify, or fail honestly.
            val outcome = streamProber.probe(
                VerifiedStream(
                    uri = resolved.url,
                    headers = requestHeaders,
                    format = StreamFormat.UNKNOWN,
                    expiresAtMillis = expiresAtMillis,
                ),
            )
            when (outcome) {
                is ProbeOutcome.Verified -> return HttpStreamingMediaDataProvider(
                    uri = resolved.url,
                    originalTitle = media.originalTitle,
                    headers = requestHeaders,
                    extraFiles = media.extraFiles.toMediampMediaExtraFiles(),
                    declaredFormat = outcome.detectedFormat ?: StreamFormat.UNKNOWN,
                    expiresAtMillis = expiresAtMillis,
                )
                is ProbeOutcome.Failed -> throw SourcePluginFailure(
                    status = SourceResultStatus.MEDIA_UNREACHABLE,
                    diagnostics = sourceFailureDiagnostics(
                        traceId = traceId,
                        provider = reference.pluginId,
                        entryPoint = SourceTracePhase.FINAL_MEDIA_CHECK.name,
                        status = SourceResultStatus.MEDIA_UNREACHABLE,
                        url = resolved.url,
                        failureReason = "unknown format probe failed: ${outcome.reason}",
                    ),
                    retryable = false,
                )
                is ProbeOutcome.Unknown -> throw SourcePluginFailure(
                    status = SourceResultStatus.MEDIA_UNREACHABLE,
                    diagnostics = sourceFailureDiagnostics(
                        traceId = traceId,
                        provider = reference.pluginId,
                        entryPoint = SourceTracePhase.FINAL_MEDIA_CHECK.name,
                        status = SourceResultStatus.MEDIA_UNREACHABLE,
                        url = resolved.url,
                        failureReason = "unknown format probe inconclusive: ${outcome.reason}",
                    ),
                    retryable = true,
                )
            }
        }
        return when (resolved.format) {
            ResolvedMediaFormat.WEB -> webResolver.resolve(
                media.toWebMedia(resolved.url, requestHeaders),
                episode,
            )

            ResolvedMediaFormat.HLS,
            ResolvedMediaFormat.MP4,
            ResolvedMediaFormat.UNKNOWN,
            -> HttpStreamingMediaDataProvider(
                uri = resolved.url,
                originalTitle = media.originalTitle,
                headers = requestHeaders,
                extraFiles = media.extraFiles.toMediampMediaExtraFiles(),
                declaredFormat = when (resolved.format) {
                    ResolvedMediaFormat.HLS -> StreamFormat.HLS
                    ResolvedMediaFormat.MP4 -> StreamFormat.MP4
                    else -> StreamFormat.UNKNOWN
                },
                expiresAtMillis = expiresAtMillis,
            )
        }
    }

    private fun trace(
        traceId: String,
        reference: ResourceLocation.SourcePluginMedia,
        phase: SourceTracePhase,
        status: SourceResultStatus,
        detail: String? = null,
    ) {
        logger.info {
            "source_trace phase=${phase.name} traceId=$traceId provider=${reference.pluginId} " +
                "status=${status.name} url=${safeSourceUrl(reference.uri)} detail=${detail.orEmpty()}"
        }
    }

    private fun Media.toWebMedia(pageUrl: String, headers: Map<String, String>): Media = DefaultMedia(
        mediaId = mediaId,
        mediaSourceId = mediaSourceId,
        originalUrl = originalUrl,
        download = ResourceLocation.WebVideo(pageUrl, headers),
        originalTitle = originalTitle,
        publishedTime = publishedTime,
        properties = properties,
        episodeRange = episodeRange,
        extraFiles = extraFiles,
        location = location,
        kind = kind,
    )

    private fun Map<String, String>.withDefaultSourceUserAgent(): Map<String, String> =
        if (keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            this
        } else {
            this + ("User-Agent" to DEFAULT_SOURCE_USER_AGENT)
        }

    private companion object {
        const val RESOLVE_TIMEOUT_MILLIS = 10_000L
        const val DEFAULT_SOURCE_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/128.0 Safari/537.36"
    }
}
