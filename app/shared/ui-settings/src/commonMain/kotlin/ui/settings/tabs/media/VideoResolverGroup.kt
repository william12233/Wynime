package com.wynime.app.ui.settings.tabs.media

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.wynime.app.data.models.preference.VideoResolverSettings
import com.wynime.app.data.models.preference.WebViewDriver
import com.wynime.app.ui.foundation.LocalPlatform
import com.wynime.app.ui.settings.framework.SettingsState
import com.wynime.app.ui.settings.framework.components.DropdownItem
import com.wynime.app.ui.settings.framework.components.SettingsScope
import com.wynime.utils.platform.isDesktop
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_video_resolver_auto_select
import com.wynime.app.ui.lang.settings_video_resolver_browser_count
import com.wynime.app.ui.lang.settings_video_resolver_browser_count_description
import com.wynime.app.ui.lang.settings_video_resolver_browser_count_value
import com.wynime.app.ui.lang.settings_video_resolver_browser_engine
import com.wynime.app.ui.lang.settings_video_resolver_browser_engine_description
import com.wynime.app.ui.lang.settings_video_resolver_edge_browser
import com.wynime.app.ui.lang.settings_video_resolver_title
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SettingsScope.VideoResolverGroup(
    videoResolverSettingsState: SettingsState<VideoResolverSettings>,
    modifier: Modifier = Modifier,
) {

    if (!LocalPlatform.current.isDesktop()) {
        return
    }

    val config by videoResolverSettingsState

    Group(
        title = {
            Text(stringResource(Lang.settings_video_resolver_title))
        },
        modifier = modifier,
    ) {
        val itemText: @Composable (WebViewDriver) -> Unit = {
            when (it) {
                WebViewDriver.CHROME -> Text("Chrome")
                WebViewDriver.EDGE -> Text(stringResource(Lang.settings_video_resolver_edge_browser))
                WebViewDriver.AUTO -> Text(stringResource(Lang.settings_video_resolver_auto_select))
            }
        }
        DropdownItem(
            selected = { config.driver },
            values = { WebViewDriver.enabledEntries },
            itemText = itemText,
            exposedItemText = itemText,
            onSelect = {
                videoResolverSettingsState.update(
                    config.copy(
                        driver = it,
                    ),
                )
            },
            title = { Text(stringResource(Lang.settings_video_resolver_browser_engine)) },
            description = { Text(stringResource(Lang.settings_video_resolver_browser_engine_description)) },
        )
        DropdownItem(
            selected = { config.effectiveDataSourceBrowserConcurrency },
            values = { VideoResolverSettings.DataSourceBrowserConcurrencyOptions },
            itemText = { Text(stringResource(Lang.settings_video_resolver_browser_count_value, it)) },
            onSelect = {
                videoResolverSettingsState.update(
                    config.copy(
                        dataSourceBrowserConcurrency = it,
                    ),
                )
            },
            title = { Text(stringResource(Lang.settings_video_resolver_browser_count)) },
            description = { Text(stringResource(Lang.settings_video_resolver_browser_count_description)) },
        )
    }
}

