package com.wynime.app.ui.subject.episode.video.loading

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import com.wynime.app.domain.media.playability.PlayabilityFailureReason
import com.wynime.app.domain.player.VideoLoadingState
import com.wynime.app.domain.player.downloadSpeedFlow
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.foundation.TextWithBorder
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.subject_episode_video_loading_auto_selecting
import com.wynime.app.ui.lang.subject_episode_video_loading_buffering
import com.wynime.app.ui.lang.subject_episode_video_loading_buffering_too_long
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_cancelled
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_network_error
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_no_matching_file
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_playability_challenge
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_playability_forbidden
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_playability_no_episode
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_playability_not_found
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_playability_rate_limited
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_playability_timeout
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_playability_unsupported
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_resolution_timed_out
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_source_error
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_source_verification
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_unknown_error
import com.wynime.app.ui.lang.subject_episode_video_loading_cause_unsupported_media
import com.wynime.app.ui.lang.subject_episode_video_loading_decoding_data
import com.wynime.app.ui.lang.subject_episode_video_loading_failed_prefix
import com.wynime.app.ui.lang.subject_episode_video_loading_player_error
import com.wynime.app.ui.lang.subject_episode_video_loading_resolving_source
import com.wynime.app.videoplayer.ui.VideoLoadingIndicator
import com.wynime.datasources.api.topic.FileSize
import com.wynime.datasources.api.topic.FileSize.Companion.Unspecified
import com.wynime.datasources.api.topic.FileSize.Companion.bytes
import org.jetbrains.compose.resources.stringResource
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import kotlin.time.Duration.Companion.seconds

@Composable
fun EpisodeVideoLoadingIndicator(
    playerState: MediampPlayer,
    videoLoadingState: VideoLoadingState,
    optimizeForFullscreen: Boolean,
    modifier: Modifier = Modifier,
) {
    val state by playerState.state.collectAsStateWithLifecycle()

    val speed by remember(playerState) {
        playerState.downloadSpeedFlow()
    }.collectAsStateWithLifecycle(FileSize.Unspecified)

    if (shouldShowVideoLoadingIndicator(videoLoadingState, state.isBuffering, state.mediaStatus is MediaStatus.Error)) {
        EpisodeVideoLoadingIndicator(
            videoLoadingState,
            speedProvider = { speed },
            optimizeForFullscreen = optimizeForFullscreen,
            buffering = state.isBuffering,
            playerError = state.mediaStatus is MediaStatus.Error,
            modifier = modifier,
        )
    }
}

fun shouldShowVideoLoadingIndicator(state: VideoLoadingState, buffering: Boolean, playerError: Boolean): Boolean =
    buffering || playerError || (state !is VideoLoadingState.Succeed && state != VideoLoadingState.Initial)

@Composable
fun EpisodeVideoLoadingIndicator(
    state: VideoLoadingState,
    speedProvider: () -> FileSize,
    optimizeForFullscreen: Boolean,
    buffering: Boolean = false,
    playerError: Boolean = false,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
) {
    val playerErrorText = stringResource(Lang.subject_episode_video_loading_player_error)
    val autoSelectingText = stringResource(Lang.subject_episode_video_loading_auto_selecting)
    val resolvingSourceText = stringResource(Lang.subject_episode_video_loading_resolving_source)
    val decodingDataText = stringResource(Lang.subject_episode_video_loading_decoding_data)
    val bufferingText = stringResource(Lang.subject_episode_video_loading_buffering)
    val bufferingTooLongText = stringResource(Lang.subject_episode_video_loading_buffering_too_long)
    val failedPrefix = stringResource(Lang.subject_episode_video_loading_failed_prefix)
    val causeLabels = VideoLoadingCauseLabels(
        resolutionTimedOut = stringResource(Lang.subject_episode_video_loading_cause_resolution_timed_out),
        unknownError = stringResource(Lang.subject_episode_video_loading_cause_unknown_error),
        unsupportedMedia = stringResource(Lang.subject_episode_video_loading_cause_unsupported_media),
        noMatchingFile = stringResource(Lang.subject_episode_video_loading_cause_no_matching_file),
        cancelled = stringResource(Lang.subject_episode_video_loading_cause_cancelled),
        networkError = stringResource(Lang.subject_episode_video_loading_cause_network_error),
        sourceError = stringResource(Lang.subject_episode_video_loading_cause_source_error),
        sourceVerification = stringResource(Lang.subject_episode_video_loading_cause_source_verification),
        playabilityForbidden = stringResource(Lang.subject_episode_video_loading_cause_playability_forbidden),
        playabilityNotFound = stringResource(Lang.subject_episode_video_loading_cause_playability_not_found),
        playabilityRateLimited = stringResource(Lang.subject_episode_video_loading_cause_playability_rate_limited),
        playabilityTimeout = stringResource(Lang.subject_episode_video_loading_cause_playability_timeout),
        playabilityChallenge = stringResource(Lang.subject_episode_video_loading_cause_playability_challenge),
        playabilityUnsupported = stringResource(Lang.subject_episode_video_loading_cause_playability_unsupported),
        playabilityNoEpisode = stringResource(Lang.subject_episode_video_loading_cause_playability_no_episode),
    )
    VideoLoadingIndicator(
        showProgress = state is VideoLoadingState.Progressing,
        text = {
            if (playerError) {
                TextWithBorder(playerErrorText, color = MaterialTheme.colorScheme.error)
                return@VideoLoadingIndicator
            }
            when (state) {
                VideoLoadingState.Initial -> {
                    if (buffering) {
                        TextWithBorder(bufferingText, textAlign = TextAlign.Center)
                    }
                }

                VideoLoadingState.AutoSelectingSource -> {
                    TextWithBorder(autoSelectingText)
                }

                VideoLoadingState.ResolvingSource -> {
                    TextWithBorder(
                        resolvingSourceText,
                        textAlign = TextAlign.Center,
                    )
                }

                VideoLoadingState.DecodingData -> {
                    TextWithBorder(decodingDataText, textAlign = TextAlign.Center)
                }

                VideoLoadingState.Succeed -> {
                    var tooLong by rememberSaveable {
                        mutableStateOf(false)
                    }
                    val speed by remember { derivedStateOf(speedProvider) }
                    val speedIsZero by remember { derivedStateOf { speed == FileSize.Zero } }
                    if (speedIsZero) {
                        LaunchedEffect(true) {
                            delay(15.seconds)
                            tooLong = true
                        }
                    }
                    val text by remember {
                        derivedStateOf {
                            buildString {
                                append(bufferingText)
                                if (speed != FileSize.Unspecified) {
                                    appendLine()
                                    append(speed.toString())
                                    append("/s")
                                }

                                if (tooLong) {
                                    appendLine()
                                    append(bufferingTooLongText)
                                }
                            }
                        }
                    }

                    TextWithBorder(text, textAlign = TextAlign.Center)
                }

                is VideoLoadingState.Failed -> {
                    TextWithBorder(
                        "$failedPrefix${renderCause(state, causeLabels)}",
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
        modifier,
        textStyle = textStyle,
    )
}

private data class VideoLoadingCauseLabels(
    val resolutionTimedOut: String,
    val unknownError: String,
    val unsupportedMedia: String,
    val noMatchingFile: String,
    val cancelled: String,
    val networkError: String,
    val sourceError: String,
    val sourceVerification: String,
    val playabilityForbidden: String,
    val playabilityNotFound: String,
    val playabilityRateLimited: String,
    val playabilityTimeout: String,
    val playabilityChallenge: String,
    val playabilityUnsupported: String,
    val playabilityNoEpisode: String,
)

private fun renderCause(cause: VideoLoadingState.Failed, labels: VideoLoadingCauseLabels): String = when (cause) {
    is VideoLoadingState.ResolutionTimedOut -> labels.resolutionTimedOut
    is VideoLoadingState.UnknownError -> labels.unknownError
    is VideoLoadingState.UnsupportedMedia -> labels.unsupportedMedia
    VideoLoadingState.NoMatchingFile -> labels.noMatchingFile
    VideoLoadingState.Cancelled -> labels.cancelled
    VideoLoadingState.NetworkError -> labels.networkError
    is VideoLoadingState.SourceError -> if (cause.requiresVerification) {
        labels.sourceVerification
    } else {
        labels.sourceError
    }
    is VideoLoadingState.PlayabilityFailed -> when (cause.reason) {
        PlayabilityFailureReason.HttpForbidden -> labels.playabilityForbidden
        PlayabilityFailureReason.HttpNotFound,
        PlayabilityFailureReason.BadManifest,
        PlayabilityFailureReason.SegmentDead,
        -> labels.playabilityNotFound
        PlayabilityFailureReason.RateLimited -> labels.playabilityRateLimited
        PlayabilityFailureReason.Timeout -> labels.playabilityTimeout
        PlayabilityFailureReason.Challenge -> labels.playabilityChallenge
        PlayabilityFailureReason.UnsupportedFormat -> labels.playabilityUnsupported
        PlayabilityFailureReason.NoEpisode -> labels.playabilityNoEpisode
        PlayabilityFailureReason.ServerError -> labels.networkError
        PlayabilityFailureReason.ResolveFailed,
        PlayabilityFailureReason.Unknown,
        -> labels.unknownError
    }
}

@Preview(name = "Selecting Media")
@Composable
private fun PreviewEpisodeVideoLoadingIndicator() {
    ProvideCompositionLocalsForPreview {
        EpisodeVideoLoadingIndicator(
            VideoLoadingState.AutoSelectingSource,
            speedProvider = { 0.3.bytes },
            optimizeForFullscreen = false,
        )
    }
}

@Preview(name = "Selecting Media")
@Composable
private fun PreviewEpisodeVideoLoadingIndicatorFullscreen() {
    ProvideCompositionLocalsForPreview {
        EpisodeVideoLoadingIndicator(
            VideoLoadingState.AutoSelectingSource,
            speedProvider = { 0.3.bytes },
            optimizeForFullscreen = true,
        )
    }
}

@Preview(name = "ResolvingSource")
@Composable
private fun PreviewEpisodeVideoLoadingIndicator2() {
    ProvideCompositionLocalsForPreview {
        EpisodeVideoLoadingIndicator(
            VideoLoadingState.ResolvingSource,
            speedProvider = { 0.3.bytes },
            optimizeForFullscreen = false,
        )
    }
}

@Preview(name = "ResolvingSource")
@Composable
private fun PreviewEpisodeVideoLoadingIndicator5() {
    ProvideCompositionLocalsForPreview {
        EpisodeVideoLoadingIndicator(
            VideoLoadingState.DecodingData,
            speedProvider = { 0.3.bytes },
            optimizeForFullscreen = false,
        )
    }
}

private fun successState() = VideoLoadingState.Succeed

@Preview(name = "Buffering")
@Composable
private fun PreviewEpisodeVideoLoadingIndicator3() {
    ProvideCompositionLocalsForPreview {
        EpisodeVideoLoadingIndicator(
            successState(),
            speedProvider = { 0.3.bytes },
            optimizeForFullscreen = false,
        )
    }
}

@Preview(name = "Failed")
@Composable
private fun PreviewEpisodeVideoLoadingIndicator7() {
    ProvideCompositionLocalsForPreview {
        EpisodeVideoLoadingIndicator(
            VideoLoadingState.ResolutionTimedOut,
            speedProvider = { Unspecified },
            optimizeForFullscreen = false,
        )
    }
}

@Preview(name = "Buffering - No Speed")
@Composable
private fun PreviewEpisodeVideoLoadingIndicator4() {
    ProvideCompositionLocalsForPreview {
        EpisodeVideoLoadingIndicator(
            successState(),
            speedProvider = { Unspecified },
            optimizeForFullscreen = false,
        )
    }
}
