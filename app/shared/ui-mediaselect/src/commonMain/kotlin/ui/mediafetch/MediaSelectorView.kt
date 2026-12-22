package com.wynime.app.ui.mediafetch

import androidx.compose.runtime.DisposableEffect
import com.wynime.app.domain.episode.EpisodeMediaSelectionSession
import com.wynime.app.domain.episode.ManualSelectionResult
import com.wynime.app.ui.foundation.widgets.LocalToaster
import com.wynime.app.ui.lang.media_selector_episode_changed
import com.wynime.app.ui.lang.media_selector_unavailable
import com.wynime.app.ui.mediaselect.selector.WebSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.wynime.app.data.models.preference.MediaPreference
import com.wynime.app.data.models.preference.MediaSelectorSettings
import com.wynime.app.domain.media.TestMediaList
import com.wynime.app.domain.media.download.MediaDownloadManager
import com.wynime.app.domain.media.playability.PlayabilityState
import com.wynime.app.domain.media.selector.DefaultMediaSelector
import com.wynime.app.domain.media.selector.MaybeExcludedMedia
import com.wynime.app.domain.media.selector.MediaExclusionReason
import com.wynime.app.domain.media.selector.MediaSelectorContext
import com.wynime.app.domain.media.selector.TestMatchMetadata
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.foundation.icons.EditSquare
import com.wynime.app.ui.foundation.ifThen
import com.wynime.app.domain.foundation.LoadError
import com.wynime.app.ui.search.LoadErrorCard
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.media_selector_no_online_sources
import com.wynime.app.ui.lang.media_selector_no_resources
import com.wynime.app.ui.lang.media_selector_summary_cached_file
import com.wynime.app.ui.lang.media_selector_view_detailed_mode
import com.wynime.app.ui.lang.media_selector_view_filtered_count
import com.wynime.app.ui.lang.media_selector_view_show_excluded
import com.wynime.app.ui.lang.media_selector_view_simple_mode
import com.wynime.app.ui.lang.media_selector_query_online
import com.wynime.app.ui.lang.settings_media_source_more
import com.wynime.app.ui.mediafetch.request.MediaFetchRequestEditorDialog
import com.wynime.app.ui.mediafetch.request.TestMediaFetchRequest
import com.wynime.app.ui.mediaselect.selector.MediaSelectorWebSourcesColumn
import com.wynime.datasources.api.CachedMedia
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.source.MediaFetchRequest
import com.wynime.datasources.api.topic.ResourceLocation
import com.wynime.utils.platform.annotations.TestOnly
import org.jetbrains.compose.resources.stringResource

sealed interface MediaSelectionIntent {
    class Playback(val dismiss: () -> Unit, val refresh: () -> Unit) : MediaSelectionIntent
    class Download(val choose: (Media) -> Unit) : MediaSelectionIntent
}

/** Kept by the open panel. A new query may temporarily publish an empty list. */
internal class PanelSources {
    private val sources = linkedMapOf<String, WebSource>()
    private val details = linkedMapOf<String, MediaSourceResultPresentation>()
    private val groupOrder = mutableMapOf<String, Int>()
    // Channels already Failed when this panel first renders stay hidden;
    // channels that fail while the panel is open remain visible, dimmed.
    private var initiallyFailed: Set<String>? = null

    fun groups(incoming: List<MediaGroup>): List<MediaGroup> {
        incoming.forEach { groupOrder.getOrPut(it.groupId) { groupOrder.size } }
        return incoming.sortedBy { groupOrder.getValue(it.groupId) }
    }

    fun update(incoming: List<WebSource>, states: Map<String, PlayabilityState> = emptyMap()): List<WebSource> {
        if (initiallyFailed == null && incoming.any { it.channels.isNotEmpty() }) {
            initiallyFailed = incoming.flatMap { source ->
                source.channels
                    .filter { it.playability is PlayabilityState.Failed }
                    .map { "${source.instanceId}/${it.name}" }
            }.toSet()
        }
        for (source in incoming) {
            val channels = sources[source.instanceId]?.channels.orEmpty().associateByTo(linkedMapOf()) { it.name }
            source.channels
                .filterNot { "${source.instanceId}/${it.name}" in initiallyFailed.orEmpty() }
                .forEach { channel ->
                    val pinned = channels[channel.name] ?: channel
                    channels[channel.name] = pinned.copy(
                        playability = states[pinned.original.mediaId]
                            ?: channel.playability.takeIf { pinned.original.mediaId == channel.original.mediaId },
                    )
                }
            sources[source.instanceId] = source.copy(channels = channels.values.toList())
        }
        return sources.values.toList()
    }

    fun details(incoming: List<MediaSourceResultPresentation>): List<MediaSourceResultPresentation> {
        incoming.associateByTo(details) { it.instanceId }
        return details.values.toList()
    }
}

@Immutable
data class MediaSelectorLocalCacheOption(
    val id: String,
    val title: String,
    val description: String? = null,
    val play: () -> ManualSelectionResult,
)

private inline val WINDOW_VERTICAL_PADDING get() = 8.dp

@Composable
fun MediaSelectorView(
    state: MediaSelectorState?,
    fetchRequest: MediaFetchRequest?,
    onFetchRequestChange: (MediaFetchRequest) -> Unit,
    onRestartSource: (String) -> Unit,
    modifier: Modifier = Modifier,
    intent: MediaSelectionIntent,
    localCacheOptions: List<MediaSelectorLocalCacheOption> = emptyList(),
    selectedLocalCacheId: String? = null,
    onlineQueryEnabled: Boolean = true,
    allowOnlineQuery: Boolean = true,
    onQueryOnlineSources: (() -> Unit)? = null,
    scrollable: Boolean = true,
    preparationError: LoadError? = null,
    onRetryPreparation: () -> Unit = {},
) {
    val selectorState = state
    val toaster = LocalToaster.current
    val changed = stringResource(Lang.media_selector_episode_changed)
    val unavailable = stringResource(Lang.media_selector_unavailable)
    fun finish(result: ManualSelectionResult) {
        if (intent !is MediaSelectionIntent.Playback) return
        when (result) {
            ManualSelectionResult.Selected, ManualSelectionResult.AlreadySelected -> intent.dismiss()
            ManualSelectionResult.EpisodeChanged, ManualSelectionResult.MediaUnavailable -> {
                toaster.toast(if (result == ManualSelectionResult.EpisodeChanged) changed else unavailable)
                intent.refresh()
            }
        }
    }
    val onClickItem: (Media) -> Unit = { candidate ->
        when (intent) {
            is MediaSelectionIntent.Download -> intent.choose(candidate)
            is MediaSelectionIntent.Playback -> finish(requireNotNull(selectorState).play(candidate))
        }
    }
    DisposableEffect(selectorState) {
        selectorState?.panelVisibilityChanged(true)
        onDispose { selectorState?.panelVisibilityChanged(false) }
    }
    val panel = remember(selectorState, fetchRequest?.episodeId) { PanelSources() }
    val presentationFlow: Flow<MediaSelectorState.Presentation?> = remember(panel) {
        selectorState?.presentationFlow?.map { snapshot ->
            snapshot.copy(
                webSources = panel.update(snapshot.webSources, snapshot.playability),
                groupedMediaListIncluded = panel.groups(snapshot.groupedMediaListIncluded),
                groupedMediaListExcluded = panel.groups(snapshot.groupedMediaListExcluded),
            )
        } ?: flowOf(null)
    }
    val sourceResultsFlow: Flow<MediaSourceResultListPresentation?> = remember(panel) {
        selectorState?.sourceResultsPresentationFlow?.map { results ->
            if (results.isPlaceholder) null else results.copy(list = panel.details(results.list))
        } ?: flowOf(null)
    }
    val selected by key(selectorState) {
        (selectorState?.selected ?: flowOf(null)).collectAsStateWithLifecycle(initialValue = selectorState?.selected?.value)
    }
    val presentation by key(panel) { presentationFlow.collectAsStateWithLifecycle(initialValue = null) }
    val sourceResults by key(panel) { sourceResultsFlow.collectAsStateWithLifecycle(initialValue = null) }
    val scope = rememberCoroutineScope()
    val showOnlinePicker = onlineQueryEnabled || onQueryOnlineSources == null
    val showLocalCacheChoices = localCacheOptions.isNotEmpty() ||
        (!onlineQueryEnabled && allowOnlineQuery && onQueryOnlineSources != null)
    val presentationState = presentation?.copy(selected = selected)
    val sourceResultsState = sourceResults?.let { results ->
        results.copy(list = results.list.map { item ->
            val candidate = presentationState?.let { snapshot ->
                visibleSourceMedia(snapshot.filteredCandidates, item.mediaSourceId).firstOrNull()
                    ?: snapshot.webSources.find { it.instanceId == item.instanceId }?.channels?.firstOrNull()?.original
            }
            item.copy(candidate = candidate)
        })
    }

    Column(modifier) {

        if (showLocalCacheChoices) {
            LocalCacheChoices(
                options = localCacheOptions,
                selectedId = selectedLocalCacheId,
                onSelect = { finish(it.play()) },
                showCacheLabel = localCacheOptions.isNotEmpty(),
                onQueryOnlineSources = onQueryOnlineSources.takeIf { !onlineQueryEnabled && allowOnlineQuery },
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
        }

        var showEditRequest by rememberSaveable { mutableStateOf(false) }
        var isDetailedMode by rememberSaveable { mutableStateOf(false) }
        if (showOnlinePicker && showEditRequest && fetchRequest != null) {
            MediaFetchRequestEditorDialog(
                fetchRequest,
                onDismissRequest = { showEditRequest = false },
                onFetchRequestChange = {
                    onFetchRequestChange(it)
                    showEditRequest = false
                },
            )
        }

        if (showOnlinePicker) {
            MediaSelectorActionsRow(
                isDetailedMode = isDetailedMode,
                onDetailedModeChange = { isDetailedMode = it },
                onRequestFetchRequestEdit = { showEditRequest = true },
                Modifier.fillMaxWidth().padding(bottom = 16.dp),
            )
        }

        if (!showOnlinePicker) {
            if (!showLocalCacheChoices) {
                MediaSelectorLoadingPlaceholder(
                    Modifier.fillMaxWidth().weight(1f).padding(bottom = WINDOW_VERTICAL_PADDING),
                )
            }
        } else if (selectorState == null && preparationError != null) {
            LoadErrorCard(preparationError, onRetryPreparation, Modifier.fillMaxWidth())
        } else if (selectorState == null || presentationState == null || presentationState.isPlaceholder) {
            MediaSelectorLoadingPlaceholder(
                Modifier.fillMaxWidth().weight(1f).padding(bottom = WINDOW_VERTICAL_PADDING),
            )
        } else if (sourceResultsState != null && sourceResultsState.enabledSourceCount == 0 &&
            presentationState.webSources.isEmpty() && presentationState.groupedMediaListIncluded.isEmpty() &&
            (!isDetailedMode || sourceResultsState.list.isEmpty())
        ) {
            Text(
                stringResource(Lang.media_selector_no_online_sources),
                Modifier.padding(bottom = WINDOW_VERTICAL_PADDING),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else if (isDetailedMode) {
            MediaSelectorDetailedList(
                presentation = presentationState,
                sourceResults = sourceResultsState ?: MediaSourceResultListPresentation.Empty,
                state = selectorState,
                onClickItem = onClickItem,
                onRestartSource = onRestartSource,
                modifier = Modifier.padding(bottom = WINDOW_VERTICAL_PADDING)
                    .weight(1f, fill = scrollable)
                    .fillMaxWidth()
                    .ifThen(scrollable) { verticalScroll(rememberScrollState()) },
            )
        } else {
            if (presentationState.webSources.isEmpty() && sourceResultsState != null) {
                Text(stringResource(Lang.media_selector_no_resources), style = MaterialTheme.typography.bodyMedium)
            }
            val allChannels = presentationState.webSources.flatMap { it.channels }
            val noVerifiedLines = allChannels.isNotEmpty() && allChannels.all {
                it.playability is PlayabilityState.Unknown || it.playability is PlayabilityState.Failed
            }
            val selectedSource = presentationState.webSources.find { it.mediaSourceId == selected?.mediaSourceId }
            val selectedChannel = selectedSource?.channels?.find { it.original.mediaId == selected?.mediaId }
            MediaSelectorWebSourcesColumn(
                presentationState.webSources,
                selectedSource = { selectedSource },
                selectedChannel = { selectedChannel },
                onSelect = { _, channel ->
                    onClickItem(channel.original)
                },
                onRefresh = { onRestartSource(it.instanceId) },
                onResolveCaptcha = { source ->
                    scope.launch {
                        if (selectorState.resolveCaptcha(source)) {
                            onRestartSource(source.instanceId)
                        }
                    }
                },
                onRequestQueryEdit = { showEditRequest = true },
                Modifier.padding(bottom = WINDOW_VERTICAL_PADDING)
                    .weight(1f, fill = scrollable)
                    .fillMaxWidth(),
                noVerifiedLines = noVerifiedLines,
            )
        }
    }

}

@Composable
private fun LocalCacheChoices(
    options: List<MediaSelectorLocalCacheOption>,
    selectedId: String?,
    onSelect: (MediaSelectorLocalCacheOption) -> Unit,
    showCacheLabel: Boolean,
    onQueryOnlineSources: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showCacheLabel) {
            Text(
                stringResource(Lang.media_selector_summary_cached_file),
                style = MaterialTheme.typography.titleSmall,
            )
        }
        options.forEach { option ->
            Card(
                onClick = { onSelect(option) },
                modifier = Modifier.fillMaxWidth().testTag("media-selector-local-cache-${option.id}"),
                colors = CardDefaults.cardColors(
                    containerColor = if (option.id == selectedId) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                ),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = option.id == selectedId, onClick = null)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(
                            option.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        option.description?.takeIf(String::isNotBlank)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        onQueryOnlineSources?.let { onQuery ->
            Button(onClick = onQuery, modifier = Modifier.fillMaxWidth().testTag("media-selector-query-online")) {
                Text(stringResource(Lang.media_selector_query_online))
            }
        }
    }
}

@Composable
fun MediaSelectorLoadingPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MediaSelectorActionsRow(
    isDetailedMode: Boolean,
    onDetailedModeChange: (Boolean) -> Unit,
    onRequestFetchRequestEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
            SegmentedButton(
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                onClick = { onDetailedModeChange(false) },
                selected = !isDetailedMode,
            ) {
                Text(stringResource(Lang.media_selector_view_simple_mode), softWrap = false)
            }
            SegmentedButton(
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                modifier = Modifier.testTag("media-selector-detailed"),
                onClick = { onDetailedModeChange(true) },
                selected = isDetailedMode,
            ) {
                Text(stringResource(Lang.media_selector_view_detailed_mode), softWrap = false)
            }
        }
        Box {
            IconButton(onRequestFetchRequestEdit) {
                Icon(Icons.Rounded.EditSquare, contentDescription = stringResource(Lang.settings_media_source_more))
            }

        }
    }
}

@Composable
private fun MediaSelectorDetailedList(
    presentation: MediaSelectorState.Presentation,
    sourceResults: MediaSourceResultListPresentation,
    state: MediaSelectorState,
    onClickItem: (Media) -> Unit,
    onRestartSource: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showExcluded by rememberSaveable { mutableStateOf(false) }
    val filteredCountText = stringResource(
        Lang.media_selector_view_filtered_count,
        presentation.preferredCandidates.size,
        presentation.filteredCandidates.size,
    )
    val showExcludedText = stringResource(
        Lang.media_selector_view_show_excluded,
        presentation.groupedMediaListExcluded.size,
    )
    Column(
        modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {

        MediaSourceResultsView(
            sourceResults = sourceResults,
            mediaSelector = state,
            selected = presentation.selected,
            onSelect = onClickItem,
            onRefresh = {
                sourceResults.webSources.forEach { onRestartSource(it.instanceId) }
            },
            onRestartSource = onRestartSource,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            filteredCountText,
            style = MaterialTheme.typography.titleMedium,
        )
        MediaSelectorFilters(
            resolution = state.resolution,
            subtitleLanguageId = state.subtitleLanguageId,
            alliance = state.alliance,
            modifier = Modifier.fillMaxWidth(),
        )

        presentation.groupedMediaListIncluded.forEach { group ->
            MediaSelectorItem(
                group = group,
                groupState = state.getGroupState(group.groupId),
                mediaSourceInfoProvider = state.mediaSourceInfoProvider,
                selected = group.list.any { it.result?.mediaId == presentation.selected?.mediaId },
                playability = group.first.result?.mediaId?.let { presentation.playability[it] },
                onSelect = onClickItem,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (presentation.groupedMediaListExcluded.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    showExcludedText,
                    Modifier.padding(end = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
                Switch(showExcluded, { showExcluded = !showExcluded })
            }
        }

        if (showExcluded) {
            presentation.groupedMediaListExcluded.forEach { group ->
                MediaSelectorItem(
                    group = group,
                    groupState = state.getGroupState(group.groupId),
                    mediaSourceInfoProvider = state.mediaSourceInfoProvider,
                    selected = group.list.any { it.result?.mediaId == presentation.selected?.mediaId },
                    onSelect = onClickItem,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@TestOnly
internal val previewMediaList = TestMediaList.run {
    listOf(
        CachedMedia(
            origin = this[0],
            cacheMediaSourceId = MediaDownloadManager.LOCAL_FS_MEDIA_SOURCE_ID,
            download = ResourceLocation.LocalFile("file://test.txt"),
        ),
    ) + this
}

@OptIn(TestOnly::class)
@PreviewLightDark
@Composable
private fun PreviewMediaSelector() {
    val scope = rememberCoroutineScope()
    val mediaSelector = rememberTestMediaSelectorPresentation(previewMediaList, scope)
    ProvideCompositionLocalsForPreview {
        Surface {
            MediaSelectorView(
                state = mediaSelector,
                intent = MediaSelectionIntent.Playback({}, {}),
                fetchRequest = TestMediaFetchRequest,
                onFetchRequestChange = { },
                onRestartSource = {
                },
            )
        }
    }
}

@Composable
@OptIn(TestOnly::class)
private fun rememberTestMediaSelectorPresentation(previewMediaList: List<Media>, scope: CoroutineScope) =
    rememberMediaSelectorState(
        rememberTestMediaSourceInfoProvider(),
        createTestMediaSourceResultsFilterer(scope).filteredSourceResults,
    ) {
        DefaultMediaSelector(
            playback = EpisodeMediaSelectionSession(scope),
            mediaSelectorContextNotCached = flowOf(MediaSelectorContext.EmptyForPreview),
            mediaListNotCached = MutableStateFlow(
                listOf(
                    CachedMedia(
                        origin = previewMediaList[0],
                        cacheMediaSourceId = MediaDownloadManager.LOCAL_FS_MEDIA_SOURCE_ID,
                        download = ResourceLocation.LocalFile("file://test.txt"),
                    ),
                ) + previewMediaList,
            ),
            savedUserPreference = flowOf(MediaPreference.Empty),
            savedDefaultPreference = flowOf(
                MediaPreference.PlatformDefault.copy(
                    subtitleLanguageId = "CHS",
                ),
            ),
            mediaSelectorSettings = flowOf(MediaSelectorSettings.AllVisible),
        )
    }

@OptIn(TestOnly::class)
@PreviewLightDark
@Composable
private fun PreviewMediaItemIncluded(modifier: Modifier = Modifier) = ProvideCompositionLocalsForPreview {
    MediaSelectorItem(
        remember {
            MediaGroupBuilder("Test").apply {
                add(previewMediaList[0].let { MaybeExcludedMedia.Included(it, TestMatchMetadata) })
            }.build()
        },
        remember { MediaGroupState("test") },
        rememberTestMediaSourceInfoProvider(),
        selected = false,
        onSelect = {},
        modifier = modifier,
    )
}

@OptIn(TestOnly::class)
@PreviewLightDark
@Composable
private fun PreviewMediaItemExcluded(modifier: Modifier = Modifier) = ProvideCompositionLocalsForPreview {
    MediaSelectorItem(
        remember {
            MediaGroupBuilder("Test").apply {
                add(previewMediaList[0].let { MaybeExcludedMedia.Excluded(it, MediaExclusionReason.FromSequelSeason) })
            }.build()
        },
        remember { MediaGroupState("test") },
        rememberTestMediaSourceInfoProvider(),
        selected = false,
        onSelect = {},
        modifier = modifier,
    )
}
