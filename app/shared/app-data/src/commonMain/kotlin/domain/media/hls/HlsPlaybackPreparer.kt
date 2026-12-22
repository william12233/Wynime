package com.wynime.app.domain.media.hls

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.wynime.app.domain.media.player.prefetch.MediaTimeRange
import com.wynime.app.domain.media.player.prefetch.PrefetchSegmentInfo
import org.openani.mediamp.source.UriMediaData

data class HlsPlaybackOptions(

    val filterSegments: Boolean = false,

    val proxySegments: Boolean = false,

    /**
     * Downloads the selected playback range into the proxy cache. Segment
     * proxying itself is independent from this because some media servers
     * require the proxy even when OP/ED skipping is disabled.
     */
    val prefetchSegments: Boolean = proxySegments,
    val isDeclaredHls: Boolean = false,
) {
    val isEnabled: Boolean get() = filterSegments || proxySegments

    companion object {
        val Disabled = HlsPlaybackOptions()
    }
}

interface HlsPlaybackPreparer {
    suspend fun prepare(data: UriMediaData, options: HlsPlaybackOptions): HlsPlaybackPreparerResult
}

data class HlsPlaybackPreparerResult(
    val data: UriMediaData,
    val session: HlsPlaybackProxySession? = null,
    val probeOutcome: HlsProbeOutcome = HlsProbeOutcome.NotProbed,
)

/**
 * Manifest probe evidence. Only [DefinitiveFailure] (404/410, non-playlist
 * body) proves the stream dead; timeouts and 5xx/403 stay [UnknownFailure]
 * so playback can still try the original URL instead of being mis-killed.
 */
sealed interface HlsProbeOutcome {
    data object NotProbed : HlsProbeOutcome
    data object Ok : HlsProbeOutcome
    data class DefinitiveFailure(val reason: String, val httpStatus: Int? = null) : HlsProbeOutcome
    data class UnknownFailure(val reason: String, val httpStatus: Int? = null) : HlsProbeOutcome
}

interface HlsPlaybackProxySession : AutoCloseable {

    fun setPrefetchRange(range: MediaTimeRange?) {}

    val prefetchProgress: Flow<List<PrefetchSegmentInfo>> get() = flowOf(emptyList())
}

object NoopHlsPlaybackPreparer : HlsPlaybackPreparer {
    override suspend fun prepare(data: UriMediaData, options: HlsPlaybackOptions): HlsPlaybackPreparerResult {
        return HlsPlaybackPreparerResult(data)
    }
}
