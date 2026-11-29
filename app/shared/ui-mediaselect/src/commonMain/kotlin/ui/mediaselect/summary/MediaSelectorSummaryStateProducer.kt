package com.wynime.app.ui.mediaselect.summary

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import com.wynime.app.data.models.preference.MediaSelectorSettings
import com.wynime.app.domain.media.DroppedFileMedia
import com.wynime.app.domain.media.fetch.MediaSourceFetchResult
import com.wynime.app.domain.media.fetch.MediaSourceFetchState
import com.wynime.app.domain.media.fetch.MediaSourceInfoWithId
import com.wynime.app.domain.media.selector.MatchMetadata
import com.wynime.app.domain.media.selector.MaybeExcludedMedia
import com.wynime.app.domain.media.selector.MediaSelector
import com.wynime.app.domain.media.selector.UnsafeOriginalMediaAccess
import com.wynime.app.domain.media.selector.isPerfectMatch
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.media_selector_no_online_sources
import com.wynime.app.ui.lang.media_selector_summary_dropped_file
import com.wynime.app.ui.lang.media_selector_summary_select_source
import com.wynime.datasources.api.source.MediaSourceInfo
import com.wynime.datasources.api.source.MediaSourceKind
import com.wynime.utils.platform.collections.tupleOf
import org.jetbrains.compose.resources.getString
import kotlin.time.Duration.Companion.seconds

class MediaSelectorSummaryStateProducer(
    selectedMaybeExcludedMediaFlow: Flow<MaybeExcludedMedia?>,
    mediaSourceResultsFlow: Flow<List<MediaSourceFetchResult>>,
    mediaSelectorSettingsFlow: Flow<MediaSelectorSettings>,
    mediaSources: Flow<List<MediaSourceInfoWithId>>,

    droppedFileSourceName: suspend () -> String = { getString(Lang.media_selector_summary_dropped_file) },
) {
    private data class SourceStatus(
        val completed: List<MediaSelectorSourceSummary>,
        val hasEnabledSources: Boolean,
        val isPreparing: Boolean,
        val isSearching: Boolean,
    )

    private val sourceSummariesFlow = combine(mediaSourceResultsFlow, mediaSources) { results, sources ->
        results.filter { it.kind != MediaSourceKind.LocalCache } to sources
    }.flatMapLatest { (results, sourcesSorted) ->
        if (results.isEmpty()) {
            return@flatMapLatest flowOf(SourceStatus(emptyList(), false, false, false))
        }
        combine(results.map { result -> result.state }) { states ->
            val completed = results.zip(states)
                .filter { (result, state) ->
                    !result.sourceInfo.isSpecial && result.kind == MediaSourceKind.WEB && state is MediaSourceFetchState.Completed
                }
                .sortedBy { (result) -> sourcesSorted.indexOfFirst { it.instanceId == result.instanceId } }
                .map { (result) -> result.sourceInfo.toSummary() }
            SourceStatus(
                completed = completed,
                hasEnabledSources = states.any { it != MediaSourceFetchState.Disabled },
                isPreparing = states.any { it == MediaSourceFetchState.Idle },
                isSearching = states.any { it == MediaSourceFetchState.Working },
            )
        }
    }.distinctUntilChanged()

    @OptIn(UnsafeOriginalMediaAccess::class)
    val flow = combine(
        sourceSummariesFlow,
        mediaSelectorSettingsFlow,
        mediaSources,
    ) { sourceSummaries, mediaSelectorSettings, mediaSourceInstancesSorted ->
        tupleOf(sourceSummaries, mediaSelectorSettings, mediaSourceInstancesSorted)
    }.transformLatest { (sourceSummaries, mediaSelectorSettings, mediaSourceInstances) ->
        emitAll(
            selectedMaybeExcludedMediaFlow.map { selected ->
                when {
                    selected?.result?.kind == MediaSourceKind.LocalCache -> {
                        MediaSelectorSummary.LocalCache
                    }

                    selected != null -> {
                        MediaSelectorSummary.Selected(
                            mediaSourceInstances.find { it.mediaSourceId == selected.original.mediaSourceId }
                                ?.info
                                ?.toSummary()
                                ?: MediaSelectorSourceSummary(
                                    sourceName = if (DroppedFileMedia.isDroppedFile(selected.original)) {
                                        droppedFileSourceName()
                                    } else {
                                        selected.original.mediaSourceId
                                    },
                                    sourceIconUrl = "",
                                ),
                            selected.original.originalTitle,
                            isPerfectMatch = selected.isPerfectMatch(),
                        )
                    }

                    sourceSummaries.isSearching || sourceSummaries.isPreparing -> {
                        MediaSelectorSummary.AutoSelecting(
                            sources = sourceSummaries.completed,
                            searchStarted = sourceSummaries.isSearching,
                            estimate = if (mediaSelectorSettings.fastSelectWebKind) mediaSelectorSettings.fastSelectWebLowTierToleranceDuration
                            else 10.seconds,
                        )
                    }

                    else -> {
                        MediaSelectorSummary.RequiresManualSelection(
                            sources = sourceSummaries.completed,
                            statusText = if (sourceSummaries.hasEnabledSources) Lang.media_selector_summary_select_source
                            else Lang.media_selector_no_online_sources,
                        )
                    }
                }
            },
        )
    }.distinctUntilChanged()
}

@OptIn(UnsafeOriginalMediaAccess::class)
val MediaSelector.selectedMaybeExcludedMediaFlow: Flow<MaybeExcludedMedia?>
    get() = this.selected.mapLatest { selected ->
        if (selected == null) {
            null
        } else {
            filteredCandidates.first()
                .firstOrNull { it.original === selected }
                ?: MaybeExcludedMedia.Included(
                    selected,
                    MatchMetadata(
                        MatchMetadata.SubjectMatchKind.FUZZY,
                        MatchMetadata.EpisodeMatchKind.NONE,
                        similarity = 0,
                    ),
                )
        }
    }

private fun MediaSourceInfo.toSummary() =
    MediaSelectorSourceSummary(
        displayName,
        iconUrl ?: "",
    )
