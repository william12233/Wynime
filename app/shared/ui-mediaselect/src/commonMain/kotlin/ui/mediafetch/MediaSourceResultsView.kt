package com.wynime.app.ui.mediafetch

import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.testTag
import com.wynime.datasources.api.Media
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.materialkolor.ktx.blend
import kotlinx.coroutines.launch
import com.wynime.app.navigation.LocalNavigator
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.foundation.ifThen
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.cache_details_source_online
import com.wynime.app.ui.lang.media_source_results_captcha_required
import com.wynime.app.ui.lang.media_source_results_rate_limited
import com.wynime.app.ui.lang.media_source_results_click_retry
import com.wynime.app.ui.lang.media_source_results_click_verify
import com.wynime.app.ui.lang.media_source_results_data_sources_count
import com.wynime.app.ui.lang.media_source_results_failed
import com.wynime.app.ui.lang.media_source_results_no_match
import com.wynime.app.ui.lang.media_source_results_subject_no_match
import com.wynime.app.ui.lang.media_source_results_episode_no_match
import com.wynime.app.ui.lang.media_source_results_http_error
import com.wynime.app.ui.lang.media_source_results_challenge
import com.wynime.app.ui.lang.media_source_results_parse_error
import com.wynime.app.ui.lang.media_source_results_plugin_error
import com.wynime.app.ui.lang.media_source_results_help
import com.wynime.app.ui.lang.media_source_results_searched
import com.wynime.app.ui.lang.media_source_results_searching
import com.wynime.app.ui.lang.media_source_results_settings
import com.wynime.app.ui.lang.media_source_results_temp_enable
import com.wynime.app.ui.lang.media_source_results_verify
import com.wynime.app.ui.lang.settings_mediasource_refresh
import com.wynime.app.ui.settings.SettingsTab
import com.wynime.app.ui.settings.rendering.MediaSourceIcons
import com.wynime.app.ui.settings.rendering.SmallMediaSourceIcon
import com.wynime.source.plugin.api.SourceResultStatus
import com.wynime.utils.platform.annotations.TestOnly
import org.jetbrains.compose.resources.stringResource

@Composable
fun MediaSourceResultsView(
    sourceResults: MediaSourceResultListPresentation,
    mediaSelector: MediaSelectorState,
    selected: Media?,
    onSelect: (Media) -> Unit,
    onRefresh: () -> Unit,
    onRestartSource: (instanceId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    MediaSourceResultsView(
        sourceResults = sourceResults,
        sourceSelected = { selected?.mediaSourceId == it },
        onSelect = onSelect,
        onResolveCaptcha = { item ->
            scope.launch {
                if (mediaSelector.resolveCaptcha(item.instanceId)) {
                    onRestartSource(item.instanceId)
                }
            }
        },
        onRefresh,
        onRestartSource,
        modifier,
    )
}

@Composable
fun MediaSourceResultsView(
    sourceResults: MediaSourceResultListPresentation,
    sourceSelected: (String) -> Boolean,
    onSelect: (Media) -> Unit,
    onResolveCaptcha: (MediaSourceResultPresentation) -> Unit = {},
    onRefresh: () -> Unit,
    onRestartSource: (instanceId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val searchingText = stringResource(Lang.media_source_results_searching)
    val searchedText = stringResource(Lang.media_source_results_searched)
    val dataSourcesCountText = stringResource(
        Lang.media_source_results_data_sources_count,
        if (sourceResults.anyLoading) searchingText else searchedText,
        sourceResults.enabledSourceCount,
        sourceResults.totalSourceCount,
    )
    val refreshText = stringResource(Lang.settings_mediasource_refresh)
    val helpText = stringResource(Lang.media_source_results_help)
    val settingsText = stringResource(Lang.media_source_results_settings)
    val onlineText = stringResource(Lang.cache_details_source_online)
    Column(modifier) {
        var isShowDetails by rememberSaveable { mutableStateOf(false) }
        Row(
            Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { isShowDetails = !isShowDetails },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                dataSourcesCountText,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
            )

            var showHelp by remember { mutableStateOf(false) }
            if (showHelp) {
                BasicAlertDialog({ showHelp = false }) {
                    MediaSelectorHelp({ showHelp = false })
                }
            }
            IconButton(onRefresh) {
                Icon(Icons.Outlined.Refresh, refreshText)
            }
            IconButton({ showHelp = true }) {
                Icon(Icons.AutoMirrored.Outlined.HelpOutline, helpText)
            }
            val navigator = LocalNavigator.current
            IconButton({ navigator.navigateSettings(SettingsTab.MEDIA_SOURCE) }) {
                Icon(Icons.Outlined.Settings, settingsText)
            }

        }

        Column(
            Modifier,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val onClick: (MediaSourceResultPresentation) -> Unit = remember(
                onSelect,
                onResolveCaptcha,
                onRestartSource,
            ) {
                { item ->
                    when {
                        item.candidate != null -> onSelect(item.candidate)
                        item.isCaptchaRequired -> onResolveCaptcha(item)
                        !item.isWorking -> onRestartSource(item.instanceId)
                    }
                }
            }
            if (sourceResults.webSources.isNotEmpty()) {
                MediaSourceResultsRow(
                    isShowDetails,
                    sourceResults.webSources,
                    sourceSelected = sourceSelected,
                    onClick = onClick,
                    label = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(MediaSourceIcons.KindWeb, null)
                            ProvideTextStyle(MaterialTheme.typography.labelSmall) {
                                Box(Modifier.padding(top = 2.dp), contentAlignment = Alignment.Center) {
                                    Text(onlineText)
                                }
                            }
                        }

                    },
                )
            }
        }
    }
}

@Composable
private fun MediaSourceResultsRow(
    expanded: Boolean,
    list: List<MediaSourceResultPresentation>,
    sourceSelected: (String) -> Boolean,
    onClick: (MediaSourceResultPresentation) -> Unit,
    label: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                label()
            }
        }

        if (expanded) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = modifier,
            ) {
                for (item in list) {
                    MediaSourceResultCard(
                        sourceSelected(item.mediaSourceId),
                        expanded = true,
                        { onClick(item) },
                        item,
                        Modifier.testTag("source-${item.instanceId}")
                            .width(156.dp)
                            .ifThen(item.isDisabled) {
                                alpha(1 - 0.618f)
                            },
                    )
                }
            }
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = modifier,
            ) {
                items(list, key = { "MediaSourceResultsRow-${it.instanceId}" }) { item ->
                    MediaSourceResultCard(
                        sourceSelected(item.mediaSourceId),
                        expanded = false,
                        { onClick(item) },
                        item,
                        Modifier.testTag("source-${item.instanceId}").width(112.dp)
                            .ifThen(item.isDisabled) {
                                alpha(1 - 0.618f)
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaSourceResultCard(
    selected: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
    source: MediaSourceResultPresentation,
    modifier: Modifier = Modifier,
    preferredSourceContainerColor: Color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
) {
    val temporaryEnableText = stringResource(Lang.media_source_results_temp_enable)
    val failedText = stringResource(Lang.media_source_results_failed)
    val defaultNoMatchText = stringResource(Lang.media_source_results_no_match)
    val subjectNoMatchText = stringResource(Lang.media_source_results_subject_no_match)
    val episodeNoMatchText = stringResource(Lang.media_source_results_episode_no_match)
    val httpErrorText = stringResource(Lang.media_source_results_http_error)
    val challengeText = stringResource(Lang.media_source_results_challenge)
    val parseErrorText = stringResource(Lang.media_source_results_parse_error)
    val pluginErrorText = stringResource(Lang.media_source_results_plugin_error)
    val clickRetryText = stringResource(Lang.media_source_results_click_retry)
    val captchaRequiredText = stringResource(Lang.media_source_results_captcha_required)
    val rateLimitedText = stringResource(Lang.media_source_results_rate_limited)
    val clickVerifyText = stringResource(Lang.media_source_results_click_verify)
    val verifyText = stringResource(Lang.media_source_results_verify)
    val statusText = when (source.sourceStatus) {
        SourceResultStatus.SUBJECT_NO_MATCH -> subjectNoMatchText
        SourceResultStatus.EPISODE_NO_MATCH -> episodeNoMatchText
        SourceResultStatus.TIMEOUT,
        SourceResultStatus.NETWORK_ERROR,
        SourceResultStatus.HTTP_ERROR,
        -> httpErrorText
        SourceResultStatus.BLOCKED_BY_CHALLENGE,
        SourceResultStatus.AUTH_REQUIRED,
        -> challengeText
        SourceResultStatus.PARSE_ERROR -> parseErrorText
        SourceResultStatus.PLUGIN_ERROR -> pluginErrorText
        else -> failedText
    }
    val noMatchText = when (source.sourceStatus) {
        SourceResultStatus.SUBJECT_NO_MATCH -> subjectNoMatchText
        SourceResultStatus.EPISODE_NO_MATCH -> episodeNoMatchText
        else -> defaultNoMatchText
    }
    if (expanded) {
        OutlinedCard(
            onClick = onClick,
            modifier,
            enabled = source.candidate != null || !source.isWorking,
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.elevatedCardColors(
                containerColor = (if (selected) MaterialTheme.colorScheme.secondaryContainer else
                    CardDefaults.elevatedCardColors().containerColor).run {
                    if (source.isPreferred) blend(preferredSourceContainerColor) else this
                },
            ),
        ) {
            Column(
                Modifier.padding(all = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SmallMediaSourceIcon(source.info)

                    Text(
                        source.info.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 80.dp),
                    )
                }

                ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                    Row(
                        Modifier.heightIn(min = 44.dp, max = 44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            source.candidate != null -> Text(source.totalCount.toString())
                            source.isDisabled -> {
                                Icon(Icons.Outlined.HorizontalRule, null)
                                Text(temporaryEnableText)
                            }

                            source.isWorking -> {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 3.dp)
                                Text(remember(source.totalCount) { "${source.totalCount}" })
                            }

                            source.isFailedOrAbandoned -> {
                                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error) {
                                    Icon(Icons.Outlined.Close, failedText)
                                    Text("$clickRetryText · $statusText", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            source.isNoMatch -> {
                                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error) {
                                    Icon(Icons.Outlined.Close, noMatchText)
                                    Text("$clickRetryText · $noMatchText", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            source.isCaptchaRequired -> {
                                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error) {
                                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, captchaRequiredText)
                                    Text(clickVerifyText)
                                }
                            }

                            source.isRateLimited -> {
                                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.tertiary) {
                                    Icon(Icons.Outlined.HorizontalRule, rateLimitedText)
                                    Text("$clickRetryText · $rateLimitedText", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            else -> {
                                Text(clickRetryText)
                            }
                        }
                    }
                }

                ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                    }
                }
            }
        }
    } else {
        InputChip(
            selected,
            onClick,
            enabled = source.candidate != null || !source.isWorking,
            label = {
                when {
                    source.candidate != null -> Text(source.totalCount.toString())
                    source.isDisabled -> {
                        Icon(Icons.Outlined.HorizontalRule, null)
                    }

                    source.isWorking -> {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 3.dp)
                    }

                    source.isFailedOrAbandoned -> {
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error) {
                            Text(clickRetryText)
                        }
                    }

                    source.isNoMatch -> {
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error) {
                            Text(clickRetryText)
                        }
                    }

                    source.isCaptchaRequired -> {
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error) {
                            Text(verifyText)
                        }
                    }

                    source.isRateLimited -> {
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.tertiary) {
                            Text("$clickRetryText · $rateLimitedText", maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    else -> {
                        Text(clickRetryText)
                    }
                }
            },
            modifier = modifier.heightIn(min = 40.dp),
            leadingIcon = {
                SmallMediaSourceIcon(
                    source.info,
                )
            },
            border = InputChipDefaults.inputChipBorder(
                enabled = true,
                selected = selected,
                borderColor = MaterialTheme.colorScheme.outline,
            ),
            colors = InputChipDefaults.inputChipColors(
                containerColor = if (source.isPreferred) preferredSourceContainerColor else
                    Color.Unspecified,
                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer.run {
                    if (source.isPreferred) blend(preferredSourceContainerColor) else this
                },
            ),
        )
    }
}

@OptIn(TestOnly::class)
@PreviewLightDark
@Composable
private fun PreviewMediaSourceResultsView(modifier: Modifier = Modifier) = ProvideCompositionLocalsForPreview {
    Surface {
        MediaSourceResultsView(
            sourceResults = remember { TestMediaSourceResultListPresentation },
            mediaSelector = rememberTestMediaSelectorState(),
            selected = null,
            onSelect = {},
            onRefresh = { },
            onRestartSource = { },
            modifier = modifier,
        )
    }
}
