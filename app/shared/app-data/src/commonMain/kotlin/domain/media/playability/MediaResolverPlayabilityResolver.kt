package com.wynime.app.domain.media.playability

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import com.wynime.app.domain.media.resolver.EpisodeMetadata
import com.wynime.app.domain.media.resolver.HttpStreamingMediaDataProvider
import com.wynime.app.domain.media.resolver.MediaResolutionException
import com.wynime.app.domain.media.resolver.MediaResolver
import com.wynime.app.domain.media.resolver.ResolutionFailures
import com.wynime.app.domain.media.resolver.UnsupportedMediaException
import com.wynime.app.domain.sourceplugin.SourcePluginFailure
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.isLocalCache
import com.wynime.source.plugin.api.SourceResultStatus
import org.openani.mediamp.source.UriMediaData

/**
 * Adapts the playback [MediaResolver] chain to playability verification:
 * resolving a candidate (including WEB extraction) yields the exact stream
 * URL and headers playback will use.
 */
class MediaResolverPlayabilityResolver(
    private val mediaResolver: MediaResolver,
    private val cleanupScope: CoroutineScope,
    private val episodeMetadata: () -> EpisodeMetadata?,
) {
    suspend fun resolve(candidate: Media): VerifiedStream {
        if (candidate.isLocalCache()) {
            return VerifiedStream(uri = candidate.download.uri, isLocal = true)
        }
        val metadata = episodeMetadata()
            ?: throw PlayabilityResolveException(PlayabilityFailureReason.Unknown)
        val provider = try {
            mediaResolver.resolve(candidate, metadata)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourcePluginFailure) {
            throw PlayabilityResolveException(e.status.toFailureReason(), e)
        } catch (e: MediaResolutionException) {
            throw PlayabilityResolveException(
                when (e.reason) {
                    ResolutionFailures.FETCH_TIMEOUT -> PlayabilityFailureReason.Timeout
                    ResolutionFailures.NETWORK_ERROR -> PlayabilityFailureReason.ServerError
                    ResolutionFailures.NO_MATCHING_RESOURCE -> PlayabilityFailureReason.NoEpisode
                    ResolutionFailures.ENGINE_ERROR -> PlayabilityFailureReason.ResolveFailed
                },
                e,
            )
        } catch (e: UnsupportedMediaException) {
            throw PlayabilityResolveException(PlayabilityFailureReason.UnsupportedFormat, e)
        }
        val declaredFormat = (provider as? HttpStreamingMediaDataProvider)?.declaredFormat
        val expiresAtMillis = (provider as? HttpStreamingMediaDataProvider)?.expiresAtMillis
        val data = try {
            provider.open(scopeForCleanup = cleanupScope)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw PlayabilityResolveException(PlayabilityFailureReason.ResolveFailed, e)
        }
        if (data !is UriMediaData) {
            throw PlayabilityResolveException(PlayabilityFailureReason.UnsupportedFormat)
        }
        val scheme = data.uri.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https") {
            return VerifiedStream(uri = data.uri, headers = data.headers, isLocal = true)
        }
        return VerifiedStream(
            uri = data.uri,
            headers = data.headers,
            format = declaredFormat?.takeIf { it != StreamFormat.UNKNOWN }
                ?: detectFormatFromUri(data.uri),
            expiresAtMillis = expiresAtMillis,
        )
    }

    private fun SourceResultStatus.toFailureReason(): PlayabilityFailureReason = when (this) {
        SourceResultStatus.TIMEOUT -> PlayabilityFailureReason.Timeout
        SourceResultStatus.NETWORK_ERROR -> PlayabilityFailureReason.ServerError
        SourceResultStatus.HTTP_ERROR -> PlayabilityFailureReason.ServerError
        SourceResultStatus.BLOCKED_BY_CHALLENGE -> PlayabilityFailureReason.Challenge
        SourceResultStatus.AUTH_REQUIRED -> PlayabilityFailureReason.Challenge
        SourceResultStatus.EPISODE_NO_MATCH -> PlayabilityFailureReason.NoEpisode
        SourceResultStatus.SUBJECT_NO_MATCH -> PlayabilityFailureReason.NoEpisode
        SourceResultStatus.MEDIA_UNREACHABLE -> PlayabilityFailureReason.HttpNotFound
        else -> PlayabilityFailureReason.ResolveFailed
    }

    companion object {
        fun detectFormatFromUri(uri: String): StreamFormat {
            val path = uri.substringBefore('?').substringBefore('#').lowercase()
            return when {
                path.endsWith(".m3u8") -> StreamFormat.HLS
                path.endsWith(".mp4") || path.endsWith(".m4v") -> StreamFormat.MP4
                else -> StreamFormat.UNKNOWN
            }
        }
    }
}
