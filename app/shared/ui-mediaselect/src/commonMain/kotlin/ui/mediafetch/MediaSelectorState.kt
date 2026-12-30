package com.wynime.app.ui.mediafetch

import com.wynime.utils.coroutines.flows.combine as combinePreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform
import com.wynime.app.domain.episode.ManualSelectionResult
import com.wynime.app.domain.episode.EpisodeMediaSelectionSession
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.wynime.app.data.models.preference.MediaPreference
import com.wynime.app.data.models.preference.MediaSelectorSettings
import com.wynime.app.domain.media.TestMediaList
import com.wynime.app.domain.media.fetch.MediaSourceFetchResult
import com.wynime.app.domain.media.fetch.MediaSourceFetchState
import com.wynime.app.domain.media.fetch.isFailedOrAbandoned
import com.wynime.app.domain.media.fetch.isWorking
import com.wynime.app.domain.media.selector.DefaultMediaSelector
import com.wynime.app.domain.media.selector.MaybeExcludedMedia
import com.wynime.app.domain.media.selector.MediaExclusionReason
import com.wynime.app.domain.media.selector.MediaPreferenceItem
import com.wynime.app.domain.media.selector.MediaSelector
import com.wynime.app.domain.media.playability.PlayabilityState
import com.wynime.app.domain.media.selector.UnsafeOriginalMediaAccess
import com.wynime.app.domain.media.selector.MediaSelectorContext
import com.wynime.app.domain.media.selector.isPerfectMatch
import com.wynime.app.domain.mediasource.web.captcha.SolveOutcome
import com.wynime.app.domain.mediasource.web.captcha.WebSessionManager
import com.wynime.app.domain.mediasource.web.captcha.createTestWebSessionManager
import com.wynime.app.domain.usecase.GlobalKoin
import com.wynime.app.ui.foundation.rememberBackgroundScope
import com.wynime.app.ui.mediaselect.selector.WebSource
import com.wynime.app.ui.mediaselect.selector.WebSourceChannel
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.source.MediaSourceKind
import com.wynime.source.plugin.api.SourceResultStatus
import com.wynime.utils.coroutines.flows.flowOfEmptyList
import com.wynime.utils.platform.annotations.TestOnly

@Composable
fun rememberMediaSelectorState(
    mediaSourceInfoProvider: MediaSourceInfoProvider,
    filteredResults: Flow<List<MediaSourceFetchResult>>,
    mediaSelector: () -> MediaSelector,
): MediaSelectorState {
    val scope = rememberBackgroundScope()
    val webSessionManager = remember { GlobalKoin.get<WebSessionManager>() }
    val selector = mediaSelector()
    return remember(selector, filteredResults) {
        MediaSelectorState(
            selector,
            filteredResults,
            mediaSourceInfoProvider,
            flowOf(null),
            scope.backgroundScope,
            webSessionManager,
        )
    }
}

@Stable
class MediaPreferenceItemState<T : Any>(
    @PublishedApi internal val item: MediaPreferenceItem<T>,
    backgroundScope: CoroutineScope,
) {
    data class Presentation<T : Any>(
        val available: List<T>,
        val finalSelected: T?,
        val isWorking: Boolean = false,
        val isPlaceholder: Boolean = false,
    ) {
        companion object {
            private val Placeholder = Presentation(emptyList(), null, isWorking = false, isPlaceholder = true)

            @Suppress("UNCHECKED_CAST")
            fun <T : Any> placeholder(): Presentation<T> = Placeholder as Presentation<T>
        }
    }

    val presentationFlow = combine(
        item.available,
        item.finalSelected,
        transform = ::Presentation,
    ).stateIn(
        backgroundScope, started = SharingStarted.WhileSubscribed(),
        Presentation.placeholder(),
    )

    suspend fun prefer(value: T) {
        item.prefer(value)
    }

    suspend fun removePreference() {
        item.removePreference()
    }
}

suspend fun <T : Any> MediaPreferenceItemState<T>.preferOrRemove(value: T?) {
    return if (value == null || value == presentationFlow.value.finalSelected) {
        removePreference()
    } else {
        prefer(value)
    }
}

@Stable
class MediaSelectorState(
    private val mediaSelector: MediaSelector,
    private val mediaSourceFetchResults: Flow<List<MediaSourceFetchResult>>,
    val mediaSourceInfoProvider: MediaSourceInfoProvider,
    private val preferredWebMediaSource: Flow<String?>,
    private val backgroundScope: CoroutineScope,
    private val webSessionManager: WebSessionManager,
) {
    @Immutable
    data class Presentation(
        val filteredCandidates: List<MaybeExcludedMedia>,
        val preferredCandidates: List<Media>,
        val groupedMediaListIncluded: List<MediaGroup>,
        val groupedMediaListExcluded: List<MediaGroup>,
        val selected: Media?,
        val alliance: MediaPreferenceItemState.Presentation<String>,
        val resolution: MediaPreferenceItemState.Presentation<String>,
        val subtitleLanguageId: MediaPreferenceItemState.Presentation<String>,
        val mediaSource: MediaPreferenceItemState.Presentation<String>,

        val webSources: List<WebSource>,
        val playability: Map<String, PlayabilityState> = emptyMap(),
        val isPlaceholder: Boolean = false,
    )

    val selected get() = mediaSelector.selected

    private val groupStates: SnapshotStateMap<MediaGroupId, MediaGroupState> = SnapshotStateMap()
    private val resolvingCaptchaInstanceIds = MutableStateFlow<Set<String>>(emptySet())

    val sourceResultsPresentationFlow = MediaSourceResultListPresenter(
        resultListFlow = mediaSourceFetchResults,
        preferredWebMediaSourceIdFlow = preferredWebMediaSource,
    ).presentationFlow.map { MediaSourceResultListPresentation(it) }
        .stateIn(
            backgroundScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = MediaSourceResultListPresentation.Placeholder,
        )

    fun getGroupState(groupId: MediaGroupId): MediaGroupState {
        return groupStates.getOrPut(groupId) {
            MediaGroupState(groupId)
        }
    }

    val alliance: MediaPreferenceItemState<String> =
        MediaPreferenceItemState(mediaSelector.alliance, backgroundScope)
    val resolution: MediaPreferenceItemState<String> =
        MediaPreferenceItemState(mediaSelector.resolution, backgroundScope)
    val subtitleLanguageId: MediaPreferenceItemState<String> =
        MediaPreferenceItemState(mediaSelector.subtitleLanguageId, backgroundScope)
    val mediaSource: MediaPreferenceItemState<String> =
        MediaPreferenceItemState(mediaSelector.mediaSourceId, backgroundScope)

    private fun visibleCandidates(flow: Flow<List<MaybeExcludedMedia>>) =
        combine(flow, mediaSelector.playability) { candidates, states ->
            candidates.withoutFailedMedia(states)
        }

    private val groupedPresentation = combinePreferences(
        visibleCandidates(mediaSelector.filteredCandidates),
        visibleCandidates(mediaSelector.preferredCandidates),
        mediaSelector.selected,
        alliance.presentationFlow,
        resolution.presentationFlow,
        subtitleLanguageId.presentationFlow,
        mediaSource.presentationFlow,
    ) { filteredCandidates, preferredCandidates, selected, alliance, resolution, subtitleLanguageId, mediaSource ->

        val visibleCandidates = filteredCandidates.filterNot { it.exclusionReason is MediaExclusionReason.EpisodeMismatch }
        val visiblePreferred = preferredCandidates.filterNot { it.exclusionReason is MediaExclusionReason.EpisodeMismatch }

        val (groupsExcluded, groupsIncluded) = MediaGrouper.buildGroups(visiblePreferred).partition { it.isExcluded }
        Presentation(
            visibleCandidates,
            visiblePreferred.mapNotNull { it.result },
            groupsIncluded,
            groupsExcluded,
            selected,
            alliance, resolution, subtitleLanguageId, mediaSource,
            webSources = emptyList(),
        )
    }

    val presentationFlow = combine(groupedPresentation, createWebSourcesFlow()) { presentation, web ->
        presentation.copy(webSources = web.sources, playability = web.states)
    }.stateIn(
        backgroundScope,
        started = SharingStarted.WhileSubscribed(),
        Presentation(
            emptyList(), emptyList(), emptyList(), emptyList(), null,
            alliance = MediaPreferenceItemState.Presentation.placeholder(),
            resolution = MediaPreferenceItemState.Presentation.placeholder(),
            subtitleLanguageId = MediaPreferenceItemState.Presentation.placeholder(),
            mediaSource = MediaPreferenceItemState.Presentation.placeholder(),
            webSources = emptyList(),
            isPlaceholder = true,
        ),
    )

    private data class WebSnapshot(val sources: List<WebSource>, val states: Map<String, PlayabilityState>)

    private fun createWebSourcesFlow(): Flow<WebSnapshot> {
        val sourceStates = mediaSourceFetchResults.flatMapLatest { results ->
            val webSources = results.filter { it.kind == MediaSourceKind.WEB }
            if (webSources.isEmpty()) flowOfEmptyList()
            else combine(webSources.map { source -> source.state.map { source to it } }) { it.toList() }
        }
        return combine(
            sourceStates, mediaSelector.filteredCandidates, preferredWebMediaSource,
            resolvingCaptchaInstanceIds,
            // Deliver the first snapshot immediately and keep the latest during each sampling interval.
            mediaSelector.playability.map { it }.conflate().transform { states ->
                emit(states)
                delay(300)
            },
        ) { sources, candidates, preferred, resolving, playability ->
            val visibleSources = sources
                .mapNotNull { (source, state) ->
                    val channels = visibleSourceMedia(candidates, source.mediaSourceId)
                        .groupBy { it.properties.alliance }
                        .map { (alliance, group) ->
                            val representative = group.minByOrNull {
                                when (playability[it.mediaId]) {
                                    is PlayabilityState.Verified -> 0
                                    PlayabilityState.Checking, null -> 1
                                    is PlayabilityState.Unknown -> 2
                                    is PlayabilityState.Failed -> 3
                                }
                            } ?: group.first()
                            WebSourceChannel(
                                alliance,
                                original = representative,
                                playability = playability[representative.mediaId],
                            )
                        }
                    if (shouldShowSimpleWebSource(state, channels)) {
                        createWebSource(source, state, channels, preferred, source.instanceId in resolving)
                    } else null
                }
            WebSnapshot(visibleSources, playability)
        }
    }

    private fun createWebSource(
        source: MediaSourceFetchResult,
        state: MediaSourceFetchState,
        channels: List<WebSourceChannel>,
        preferred: String?,
        isResolvingCaptcha: Boolean,
    ): WebSource {
        val captchaRequest = (state as? MediaSourceFetchState.CaptchaRequired)?.request
        val rateLimitedUntil = (state as? MediaSourceFetchState.RateLimited)?.retryAt

        return WebSource(
            instanceId = source.instanceId,
            mediaSourceId = source.mediaSourceId,
            iconUrl = source.sourceInfo.iconUrl ?: "",
            name = source.sourceInfo.displayName,
            channels = channels,
            isLoading = state == MediaSourceFetchState.Idle || state.isWorking,
            isError = state.isFailedOrAbandoned || state is MediaSourceFetchState.NoMatch,
            isPreferred = source.mediaSourceId == preferred,
            captchaRequest = captchaRequest,
            isResolvingCaptcha = isResolvingCaptcha,
            rateLimitedUntilMillis = rateLimitedUntil,
            isCaptchaSupported = webSessionManager.isInteractiveSupported,
            isNoMatch = state is MediaSourceFetchState.NoMatch,
            sourceStatus = when (state) {
                is MediaSourceFetchState.NoMatch -> state.diagnostics.responseCategory
                is MediaSourceFetchState.Failed -> state.diagnostics?.responseCategory
                is MediaSourceFetchState.CaptchaRequired -> SourceResultStatus.BLOCKED_BY_CHALLENGE
                is MediaSourceFetchState.RateLimited -> SourceResultStatus.HTTP_ERROR
                else -> null
            },
        )
    }

    fun panelVisibilityChanged(visible: Boolean) = mediaSelector.panelVisibilityChanged(visible)

    fun play(candidate: Media): ManualSelectionResult = mediaSelector.play(candidate)

    suspend fun resolveCaptcha(instanceId: String): Boolean {
        val source = presentationFlow.value.webSources.find { it.instanceId == instanceId } ?: return false
        return resolveCaptcha(source)
    }

    suspend fun resolveCaptcha(source: WebSource): Boolean {
        val request = source.captchaRequest ?: return false
        resolvingCaptchaInstanceIds.value = resolvingCaptchaInstanceIds.value + source.instanceId
        return try {
            webSessionManager.solve(request, interactive = true) == SolveOutcome.Solved
        } finally {
            resolvingCaptchaInstanceIds.value = resolvingCaptchaInstanceIds.value - source.instanceId
        }
    }
}

internal fun shouldShowSimpleWebSource(
    state: MediaSourceFetchState,
    channels: List<WebSourceChannel>,
): Boolean = state != MediaSourceFetchState.Disabled &&
    (state !is MediaSourceFetchState.Succeed || channels.isNotEmpty())

@OptIn(UnsafeOriginalMediaAccess::class)
internal fun List<MaybeExcludedMedia>.withoutFailedMedia(
    states: Map<String, PlayabilityState>,
): List<MaybeExcludedMedia> = filterNot { states[it.original.mediaId] is PlayabilityState.Failed }

internal fun visibleSourceMedia(
    candidates: List<MaybeExcludedMedia>,
    mediaSourceId: String,
): List<Media> {
    val sourceCandidates = candidates
        .filter { it.result?.mediaSourceId == mediaSourceId }
    val exactMedia = sourceCandidates
        .filter { it.isPerfectMatch() }
        .mapNotNull { it.result }
    return (exactMedia.ifEmpty { sourceCandidates.mapNotNull { it.result } })
        .distinctBy { it.mediaId }
}

@Stable
class MediaGroupState(
    val groupId: MediaGroupId,
) {
    var selectedItem: Media? by mutableStateOf(null)
}

@Composable
@TestOnly
fun rememberTestMediaSelectorState(): MediaSelectorState {
    val backgroundScope = rememberBackgroundScope()
    return remember(backgroundScope) { createTestMediaSelectorState(backgroundScope.backgroundScope) }
}

@TestOnly
fun createTestMediaSelectorState(backgroundScope: CoroutineScope) =
    MediaSelectorState(
        DefaultMediaSelector(
            playback = EpisodeMediaSelectionSession(backgroundScope),
            mediaSelectorContextNotCached = flowOf(MediaSelectorContext.EmptyForPreview),
            mediaListNotCached = MutableStateFlow(TestMediaList),
            savedUserPreference = flowOf(MediaPreference.Empty),
            savedDefaultPreference = flowOf(MediaPreference.Empty),
            mediaSelectorSettings = flowOf(MediaSelectorSettings.Default),
        ),
        mediaSourceFetchResults = createTestMediaSourceResultsFilterer(backgroundScope).filteredSourceResults,
        createTestMediaSourceInfoProvider(),
        preferredWebMediaSource = flowOf(null),
        backgroundScope,
        createTestWebSessionManager(backgroundScope),
    )
