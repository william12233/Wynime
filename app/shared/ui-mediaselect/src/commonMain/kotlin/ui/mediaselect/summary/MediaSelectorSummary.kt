package com.wynime.app.ui.mediaselect.summary

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ContextualFlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.foundation.animation.LocalWynimeMotionScheme
import com.wynime.app.ui.foundation.text.ProvideTextStyleContentColor
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.media_selector_preparing
import com.wynime.app.ui.lang.media_selector_querying
import com.wynime.app.ui.lang.media_selector_summary_cached_file
import com.wynime.app.ui.lang.media_selector_summary_change
import com.wynime.app.ui.lang.media_selector_summary_manual_select
import com.wynime.app.ui.lang.media_selector_summary_searched
import com.wynime.app.ui.lang.media_selector_summary_select_source
import com.wynime.app.ui.lang.media_selector_summary_source
import com.wynime.utils.platform.annotations.TestOnly
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Immutable
sealed class MediaSelectorSummary {

    abstract val typeId: Int

    @Immutable
    data class AutoSelecting(
        val sources: List<MediaSelectorSourceSummary>,
        val estimate: Duration,
        val searchStarted: Boolean = true,
    ) : MediaSelectorSummary() {
        override val typeId get() = 1
    }

    @Immutable
    data class RequiresManualSelection(
        val sources: List<MediaSelectorSourceSummary>,
        val statusText: StringResource = Lang.media_selector_summary_select_source,
    ) : MediaSelectorSummary() {
        override val typeId get() = 2
    }

    @Immutable
    data class Selected(
        val source: MediaSelectorSourceSummary,
        val mediaTitle: String,
        val isPerfectMatch: Boolean,
    ) : MediaSelectorSummary() {
        override val typeId get() = 3
    }

    @Immutable
    data object LocalCache : MediaSelectorSummary() {
        override val typeId get() = 4
    }
}

internal fun MediaSelectorSummary.AutoSelecting.statusText() =
    if (searchStarted) Lang.media_selector_querying else Lang.media_selector_preparing

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MediaSelectorSummaryCard(
    summary: MediaSelectorSummary,
    onClickManualSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MediaSelectorColors.calculate(summary)
    val summaryUpdated by rememberUpdatedState(summary)

    val motionScheme = LocalWynimeMotionScheme.current
    val transitionSpec: AnimatedContentTransitionScope<MediaSelectorSummary>.() -> ContentTransform = {
        val default = motionScheme.animatedContent.standard(this)
        if (initialState.typeId == targetState.typeId) {

            ContentTransform(
                EnterTransition.None,
                ExitTransition.None,
                sizeTransform = default.sizeTransform,
            )
        } else {
            default
        }
    }

    val progressIndicatorState = rememberEstimatedProgressIndicatorState()
    val animationState = remember(progressIndicatorState) {
        MediaSelectorSummaryState(summary, progressIndicatorState)
    }
    LaunchedEffect(animationState) {
        animationState.collectSummaryChanges(snapshotFlow { summaryUpdated })
    }

    MediaSelectorSummaryLayout(
        header = {
            val commonModifiers = Modifier.heightIn(min = MediaSelectorSummaryDefaults.headerHeight)
                .fillMaxWidth()

            val listItemColors = ListItemDefaults.colors(
                containerColor = colors.headerContainerColor,
                headlineColor = colors.headerContentColor,
            )

            AnimatedContent(
                animationState.currentSummary,
                transitionSpec = transitionSpec,
            ) { state ->
                val manualSelectText = stringResource(Lang.media_selector_summary_manual_select)
                val changeText = stringResource(Lang.media_selector_summary_change)
                val sourceText = stringResource(Lang.media_selector_summary_source)
                val button = @Composable {
                    val buttonLabel = when (state) {
                        is MediaSelectorSummary.AutoSelecting -> manualSelectText
                        is MediaSelectorSummary.RequiresManualSelection -> manualSelectText
                        is MediaSelectorSummary.Selected -> changeText
                        MediaSelectorSummary.LocalCache -> changeText
                    }

                    OutlinedButton(
                        onClickManualSelect,
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                    ) {
                        Icon(
                            Icons.Rounded.SyncAlt,
                            contentDescription = null,
                            Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(buttonLabel, softWrap = false)
                    }
                }

                val description = @Composable {
                    when (state) {
                        is MediaSelectorSummary.AutoSelecting -> {
                            ListItem(
                                headlineContent = { Text(stringResource(state.statusText())) },
                                commonModifiers,
                                leadingContent = {
                                    LoadingIndicator(
                                        Modifier.size(24.dp),
                                    )
                                },
                                colors = listItemColors,
                            )
                        }

                        is MediaSelectorSummary.RequiresManualSelection -> {
                            ListItem(
                                headlineContent = { Text(stringResource(state.statusText)) },
                                commonModifiers,
                                colors = listItemColors,
                            )
                        }

                        is MediaSelectorSummary.Selected -> {
                            ListItem(
                                headlineContent = { Text(state.source.sourceName, softWrap = true, maxLines = 2) },
                                commonModifiers,
                                overlineContent = { Text(sourceText) },
                                leadingContent = {
                                    SourceIcon(
                                        state.source,
                                        Modifier.size(24.dp),
                                    )
                                },
                                colors = listItemColors,
                            )
                        }

                        MediaSelectorSummary.LocalCache -> {
                            val cachedFileText = stringResource(Lang.media_selector_summary_cached_file)
                            ListItem(
                                headlineContent = { Text(cachedFileText, softWrap = true, maxLines = 2) },
                                commonModifiers,
                                overlineContent = { Text(sourceText) },
                                leadingContent = {
                                    SourceIcon(
                                        MediaSelectorSourceSummary(cachedFileText, ""),
                                        Modifier.size(24.dp),
                                    )
                                },
                                colors = listItemColors,
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f)) {
                        description()
                    }
                    Row(Modifier.padding(end = 16.dp)) {
                        button()
                    }
                }
            }
        },
        headerContainerColor = colors.headerContainerColor,
        modifier = modifier,
        content = {
            AnimatedContent(
                animationState.currentSummary,
                transitionSpec = transitionSpec,
                contentAlignment = Alignment.TopCenter,
            ) { state ->
                when (state) {
                    is MediaSelectorSummary.AutoSelecting,
                    is MediaSelectorSummary.RequiresManualSelection,
                        -> {
                        val sources = when (state) {
                            is MediaSelectorSummary.AutoSelecting -> state.sources
                            is MediaSelectorSummary.RequiresManualSelection -> state.sources
                            is MediaSelectorSummary.Selected -> error("not reachable")
                            MediaSelectorSummary.LocalCache -> error("not reachable")
                        }

                        Column(Modifier.fillMaxWidth()) {
                            EstimatedLinearProgressIndictorBox(
                                progressIndicatorState,
                                Modifier.requiredHeight(8.dp)
                                    .padding(horizontal = MediaSelectorSummaryDefaults.bodyContentPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                LinearProgressIndicator(
                                    progress = { progressIndicatorState.progress },
                                    Modifier.fillMaxWidth(),
                                    trackColor = MaterialTheme.colorScheme.inverseOnSurface,
                                )
                            }

                            SourceSummaryRow(
                                sources,
                                Modifier.padding(all = MediaSelectorSummaryDefaults.bodyContentPadding),
                            )
                        }
                    }

                    is MediaSelectorSummary.Selected -> {
                        if (!state.isPerfectMatch) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .padding(all = MediaSelectorSummaryDefaults.bodyContentPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                ProvideTextStyleContentColor(
                                    MaterialTheme.typography.bodySmall,
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                ) {
                                    Text(
                                        state.mediaTitle,
                                        softWrap = true,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    MediaSelectorSummary.LocalCache -> Unit
                }
            }
        },
    )
}

@Composable
private fun SourceIcon(source: MediaSelectorSourceSummary, modifier: Modifier) {
    com.wynime.app.ui.mediaselect.common.SourceIcon(
        iconUrl = source.sourceIconUrl,
        sourceName = source.sourceName,
        modifier,
    )
}

@Stable
private class MediaSelectorSummaryState(
    initialState: MediaSelectorSummary,
    private val progressIndicatorState: EstimatedProgressIndicatorState,
) {
    var currentSummary: MediaSelectorSummary by mutableStateOf(initialState)
        private set

    suspend fun collectSummaryChanges(flow: Flow<MediaSelectorSummary>) {
        flow
            .distinctUntilChangedBy { summary ->

                intArrayOf(
                    summary.typeId,

                    (summary as? MediaSelectorSummary.AutoSelecting)?.estimate?.inWholeMilliseconds?.toInt() ?: 0,

                )
            }
            .collectLatest { state ->
                when (state) {
                    is MediaSelectorSummary.AutoSelecting -> {
                        currentSummary = state
                        progressIndicatorState.animateWithoutFinish(
                            durationMillis = state.estimate.inWholeMilliseconds.toInt(),
                        )
                    }

                    is MediaSelectorSummary.RequiresManualSelection,
                    is MediaSelectorSummary.Selected,
                    MediaSelectorSummary.LocalCache -> {
                        progressIndicatorState.finish()
                        currentSummary = state
                    }
                }
            }
    }
}

@Immutable
data class MediaSelectorSourceSummary(
    val sourceName: String,
    val sourceIconUrl: String,
)

@Composable
private fun SourceSummaryRow(
    sources: List<MediaSelectorSourceSummary>,
    modifier: Modifier = Modifier,
) {
    val searchedText = stringResource(Lang.media_selector_summary_searched)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            searchedText,
            softWrap = false,
            style = MaterialTheme.typography.labelMedium,
            color = contentColorFor(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
        @Suppress("DEPRECATION")
        ContextualFlowRow(
            sources.size,
            maxLines = 1,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            overflow = androidx.compose.foundation.layout.ContextualFlowRowOverflow.expandIndicator {
                val shownItemCount = shownItemCount
                Box(Modifier.widthIn(min = 24.dp).heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        remember(sources.size, shownItemCount) {
                            "+${sources.size - shownItemCount}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        softWrap = false,
                    )
                }
            },
        ) {
            val source = sources[it]
            SourceIcon(source, Modifier.size(24.dp))
        }

    }
}

@Composable
private fun MediaSelectorSummaryLayout(
    header: @Composable () -> Unit,
    headerContainerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(modifier) {
        Surface(
            color = headerContainerColor,
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 72.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                header()
            }
        }

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

private object MediaSelectorSummaryDefaults {
    val headerHeight = 72.dp
    val bodyContentPadding = 16.dp
}

private data class MediaSelectorColors(
    val headerContainerColor: Color,
    val headerContentColor: Color,
    val bodyContainerColor: Color,
    val bodyContentColor: Color,
) {
    companion object {
        @Composable
        fun calculate(state: MediaSelectorSummary): MediaSelectorColors {
            return when (state) {
                is MediaSelectorSummary.AutoSelecting -> MediaSelectorColors(
                    headerContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    headerContentColor = MaterialTheme.colorScheme.onSurface,
                    bodyContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    bodyContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                is MediaSelectorSummary.RequiresManualSelection -> MediaSelectorColors(
                    headerContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    headerContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    bodyContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    bodyContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                is MediaSelectorSummary.Selected -> MediaSelectorColors(
                    headerContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    headerContentColor = MaterialTheme.colorScheme.onSurface,
                    bodyContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    bodyContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                MediaSelectorSummary.LocalCache -> MediaSelectorColors(
                    headerContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    headerContentColor = MaterialTheme.colorScheme.onSurface,
                    bodyContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    bodyContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(TestOnly::class)
@Composable
@Preview
private fun PreviewMediaSelectorSummarySelectedPerfect() {
    ProvideCompositionLocalsForPreview {
        MediaSelectorSummaryCard(
            summary = MediaSelectorSummary.Selected(
                source = TestMediaSelectorSourceSummaries[0],
                mediaTitle = TestMediaTitle,
                isPerfectMatch = true,
            ),
            onClickManualSelect = {},
        )
    }
}

@OptIn(TestOnly::class)
@Composable
@Preview
private fun PreviewMediaSelectorSummarySelected() {
    ProvideCompositionLocalsForPreview {
        MediaSelectorSummaryCard(
            summary = MediaSelectorSummary.Selected(
                source = TestMediaSelectorSourceSummaries[0],
                mediaTitle = TestMediaTitle,
                isPerfectMatch = false,
            ),
            onClickManualSelect = {},
        )
    }
}

@OptIn(TestOnly::class)
@Composable
@Preview
fun PreviewMediaSelectorSummaryAutoSelecting() {
    ProvideCompositionLocalsForPreview {
        var state: MediaSelectorSummary by remember {
            mutableStateOf(
                createTestMediaSelectorSummaryAutoSelecting(),
            )
        }
        MediaSelectorSummaryCard(
            summary = state,
            onClickManualSelect = {},
            Modifier.width(360.dp),
        )
        LaunchedEffect(Unit) {
            delay(5.seconds)
            state = MediaSelectorSummary.Selected(
                TestMediaSelectorSourceSummaries[0],
                mediaTitle = TestMediaTitle,
                isPerfectMatch = false,
            )
        }

    }
}

@OptIn(TestOnly::class)
@Composable
@Preview
fun PreviewMediaSelectorSummaryAutoSelectingQuickComplete() {
    ProvideCompositionLocalsForPreview {
        var state: MediaSelectorSummary by remember {
            mutableStateOf(
                createTestMediaSelectorSummaryAutoSelecting(),
            )
        }
        MediaSelectorSummaryCard(
            summary = state,
            onClickManualSelect = {},
            Modifier.width(360.dp),
        )
        LaunchedEffect(Unit) {
            delay(2.seconds)
            state = MediaSelectorSummary.Selected(
                TestMediaSelectorSourceSummaries[0],
                mediaTitle = TestMediaTitle,
                isPerfectMatch = Random.nextBoolean(),
            )
        }

    }
}

private val TestMediaTitle
    get() = "Lorem Ipsum is simply dummy text of the printing and typesetting industry. Lorem Ipsum has been the industry's standard dummy text ever since the 1500s"

@TestOnly
fun createTestMediaSelectorSummaryRequiresManualSelection(sources: List<MediaSelectorSourceSummary>) =
    MediaSelectorSummary.RequiresManualSelection(
        sources = sources,
    )

@TestOnly
fun createTestMediaSelectorSummaryAutoSelecting() = MediaSelectorSummary.AutoSelecting(
    sources = TestMediaSelectorSourceSummaries,
    estimate = 5.seconds,
)

@TestOnly
internal val TestMediaSelectorSourceSummaries
    get() = (1..30).map {
        MediaSelectorSourceSummary("source$it", "https://picsum.photos/200/300")
    }
