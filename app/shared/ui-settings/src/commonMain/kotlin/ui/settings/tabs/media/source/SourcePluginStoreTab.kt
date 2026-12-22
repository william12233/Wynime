package com.wynime.app.ui.settings.tabs.media.source

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.filterInstalledPluginsForMode
import com.wynime.app.domain.sourceplugin.SourcePluginRuntimeState
import com.wynime.app.mode.LocalAppModeController
import com.wynime.app.domain.sourceplugin.compareSourcePluginVersions
import com.wynime.app.ui.foundation.AsyncImage
import com.wynime.app.ui.settings.framework.components.SettingsScope
import com.wynime.app.ui.settings.framework.components.TextItem
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_cancel
import com.wynime.app.ui.lang.settings_plugin_store_add_index
import com.wynime.app.ui.lang.settings_plugin_store_add_third_party_description
import com.wynime.app.ui.lang.settings_plugin_store_add_third_party_title
import com.wynime.app.ui.lang.settings_plugin_store_arbitrary_code_warning
import com.wynime.app.ui.lang.settings_plugin_store_clear_cookie
import com.wynime.app.ui.lang.settings_plugin_store_confirm_import_title
import com.wynime.app.ui.lang.settings_plugin_store_confirm_install_title
import com.wynime.app.ui.lang.settings_plugin_store_confirm_trust_title
import com.wynime.app.ui.lang.settings_plugin_store_confirm_trust_warning
import com.wynime.app.ui.lang.settings_plugin_store_description
import com.wynime.app.ui.lang.settings_plugin_store_description_mature
import com.wynime.app.ui.lang.settings_plugin_store_import_from_file
import com.wynime.app.ui.lang.settings_plugin_store_import_warning
import com.wynime.app.ui.lang.settings_plugin_store_index_or_install_failed
import com.wynime.app.ui.lang.settings_plugin_store_index_url
import com.wynime.app.ui.lang.settings_plugin_store_install
import com.wynime.app.ui.lang.settings_plugin_store_installed_disabled
import com.wynime.app.ui.lang.settings_plugin_store_installed_enabled
import com.wynime.app.ui.lang.settings_plugin_store_installed_title
import com.wynime.app.ui.lang.settings_plugin_store_next
import com.wynime.app.ui.lang.settings_plugin_store_no_plugins
import com.wynime.app.ui.lang.settings_plugin_store_no_plugins_description
import com.wynime.app.ui.lang.settings_plugin_store_no_third_party_index
import com.wynime.app.ui.lang.settings_plugin_store_none_installed
import com.wynime.app.ui.lang.settings_plugin_store_none_installed_description
import com.wynime.app.ui.lang.settings_plugin_store_refresh
import com.wynime.app.ui.lang.settings_plugin_store_reinstall
import com.wynime.app.ui.lang.settings_plugin_store_remove
import com.wynime.app.ui.lang.settings_plugin_store_retry
import com.wynime.app.ui.lang.settings_plugin_store_sha256_prefix
import com.wynime.app.ui.lang.settings_plugin_store_signer_changed_warning
import com.wynime.app.ui.lang.settings_plugin_store_signer_fingerprint
import com.wynime.app.ui.lang.settings_plugin_store_source_index
import com.wynime.app.ui.lang.settings_plugin_store_third_party_description
import com.wynime.app.ui.lang.settings_plugin_store_third_party_index
import com.wynime.app.ui.lang.settings_plugin_store_third_party_title
import com.wynime.app.ui.lang.settings_plugin_store_title
import com.wynime.app.ui.lang.settings_plugin_store_trust_and_add
import com.wynime.app.ui.lang.settings_plugin_store_trust_and_import
import com.wynime.app.ui.lang.settings_plugin_store_trust_and_install
import com.wynime.app.ui.lang.settings_plugin_store_trust_status
import com.wynime.app.ui.lang.settings_plugin_store_uninstall
import com.wynime.app.ui.lang.settings_plugin_store_unsigned
import com.wynime.app.ui.lang.settings_plugin_store_unsigned_hash_trust
import com.wynime.app.ui.lang.settings_plugin_store_up_to_date
import com.wynime.app.ui.lang.settings_plugin_store_update
import com.wynime.app.ui.lang.settings_plugin_store_website
import org.jetbrains.compose.resources.stringResource

private object SourcePluginStoreTestTags {
    const val REFRESH = "source_plugin_store_refresh"
    const val INSTALL_PREFIX = "source_plugin_store_install_"
    const val UNINSTALL_PREFIX = "source_plugin_store_uninstall_"
}

@Composable
fun SettingsScope.SourcePluginStoreTab(state: SourcePluginStoreState) {
    val appMode by LocalAppModeController.current.mode.collectAsStateWithLifecycle()
    // 商店依模式過濾：一般模式只顯示一般插件，成熟模式只顯示 mature 插件。
    val available = state.available.collectAsStateWithLifecycle().value
        .filter { it.entry.mature == appMode.isMature }
    val installed = filterInstalledPluginsForMode(
        state.installed.collectAsStateWithLifecycle().value,
        appMode,
    )
    val busyPluginIds by state.busyPluginIds.collectAsStateWithLifecycle()
    val isRefreshing by state.isRefreshing.collectAsStateWithLifecycle()
    val error by state.error.collectAsStateWithLifecycle()
    val trustNotice by state.trustNotice.collectAsStateWithLifecycle()
    val pendingInstall by state.pendingInstall.collectAsStateWithLifecycle()
    val pendingImportWarning by state.pendingImportWarning.collectAsStateWithLifecycle()
    val customIndexUrls by state.customIndexUrls.collectAsStateWithLifecycle()
    var showAddIndex by remember { mutableStateOf(false) }
    var pendingCustomIndex by remember { mutableStateOf<String?>(null) }

    val pickPlugin = rememberPluginPicker(state)
    LaunchedEffect(state, appMode) {
        state.refresh()
    }

    Group(
        title = { Text(stringResource(Lang.settings_plugin_store_title)) },
        description = {
            Text(if (appMode.isMature) stringResource(Lang.settings_plugin_store_description_mature) else stringResource(Lang.settings_plugin_store_description))
        },
        actions = {
            if (appMode.isMature) {
                TextButton(onClick = { pickPlugin() }, enabled = busyPluginIds.isEmpty()) {
                    Text(stringResource(Lang.settings_plugin_store_import_from_file))
                }
            }
            IconButton(
                onClick = { state.refresh() },
                enabled = !isRefreshing,
                modifier = Modifier.testTag(SourcePluginStoreTestTags.REFRESH),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(Lang.settings_plugin_store_refresh))
            }
        },
    ) {
        if (isRefreshing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        error?.let { message ->
            TextItem(
                description = { Text(message) },
                action = {
                    TextButton(onClick = { state.refresh() }) { Text(stringResource(Lang.settings_plugin_store_retry)) }
                },
                title = { Text(stringResource(Lang.settings_plugin_store_index_or_install_failed)) },
            )
            HorizontalDividerItem()
        }
        trustNotice?.let { notice ->
            TextItem(
                title = { Text(stringResource(Lang.settings_plugin_store_trust_status)) },
                description = { Text(notice) },
            )
            HorizontalDividerItem()
        }
        if (!isRefreshing && available.isEmpty() && error == null) {
            TextItem(
                title = { Text(stringResource(Lang.settings_plugin_store_no_plugins)) },
                description = { Text(stringResource(Lang.settings_plugin_store_no_plugins_description)) },
            )
        }
        available.forEachIndexed { index, availableEntry ->
            val entry = availableEntry.entry
            if (index > 0) HorizontalDividerItem()
            val current = installed.firstOrNull { it.installed.id == entry.id }
            val busy = entry.id in busyPluginIds
            val updateAvailable = current != null && compareSourcePluginVersions(entry.version, current.installed.version) > 0
            val repairNeeded = current?.errorMessage != null
            TextItem(
                title = { Text(entry.displayName) },
                description = {
                    Column {
                        Text("${entry.id} · v${entry.version}")
                        if (entry.description.isNotBlank()) Text(entry.description)
                        Text(
                            stringResource(Lang.settings_plugin_store_website, entry.website),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!availableEntry.isOfficial) {
                            Text(
                                stringResource(Lang.settings_plugin_store_third_party_index, availableEntry.sourceIndexUrl),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                icon = entry.icon?.let { iconUrl ->
                    {
                        AsyncImage(
                            iconUrl,
                            contentDescription = entry.displayName,
                            modifier = Modifier.size(40.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop,
                        )
                    }
                },
                action = {
                    TextButton(
                        onClick = { state.requestInstall(availableEntry) },
                        enabled = !busy && (current == null || updateAvailable || repairNeeded),
                        modifier = Modifier.testTag(SourcePluginStoreTestTags.INSTALL_PREFIX + entry.id),
                    ) {
                        Text(
                            when {
                                current == null -> stringResource(Lang.settings_plugin_store_install)
                                repairNeeded -> stringResource(Lang.settings_plugin_store_reinstall)
                                updateAvailable -> stringResource(Lang.settings_plugin_store_update)
                                else -> stringResource(Lang.settings_plugin_store_up_to_date)
                            },
                        )
                    }
                },
            )
        }
    }

    Group(title = { Text(stringResource(Lang.settings_plugin_store_installed_title)) }) {
        if (installed.isEmpty()) {
            TextItem(
                title = { Text(stringResource(Lang.settings_plugin_store_none_installed)) },
                description = { Text(stringResource(Lang.settings_plugin_store_none_installed_description)) },
            )
        } else {
            installed.forEachIndexed { index, runtime ->
                if (index > 0) HorizontalDividerItem()
                InstalledSourcePluginItem(
                    runtime = runtime,
                    busy = runtime.installed.id in busyPluginIds,
                    onEnabledChange = { state.setEnabled(runtime.installed.id, it) },
                    onUninstall = { state.uninstall(runtime.installed.id) },
                    onClearCookies = { state.clearPluginCookies(runtime.installed.id) },
                )
            }
        }
    }
    Group(
        title = { Text(stringResource(Lang.settings_plugin_store_third_party_title)) },
        description = { Text(stringResource(Lang.settings_plugin_store_third_party_description)) },
        actions = {
            TextButton(onClick = { showAddIndex = true }) { Text(stringResource(Lang.settings_plugin_store_add_index)) }
        },
    ) {
        if (customIndexUrls.isEmpty()) {
            TextItem(title = { Text(stringResource(Lang.settings_plugin_store_no_third_party_index)) })
        } else {
            customIndexUrls.forEachIndexed { index, url ->
                if (index > 0) HorizontalDividerItem()
                TextItem(
                    title = { Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    action = {
                        TextButton(onClick = { state.removeCustomIndex(url) }) { Text(stringResource(Lang.settings_plugin_store_remove)) }
                    },
                )
            }
        }
    }

    pendingInstall?.let { pending ->
        AlertDialog(
            onDismissRequest = { state.cancelInstall() },
            title = { Text(stringResource(Lang.settings_plugin_store_confirm_install_title)) },
            text = {
                Column {
                    Text("${pending.available.entry.displayName} v${pending.available.entry.version}")
                    Text(stringResource(Lang.settings_plugin_store_source_index, pending.available.sourceIndexUrl))
                    Text(stringResource(Lang.settings_plugin_store_sha256_prefix, pending.artifactSha256Prefix))
                    Text(
                        stringResource(
                            Lang.settings_plugin_store_signer_fingerprint,
                            pending.available.signerFingerprint
                                ?: stringResource(Lang.settings_plugin_store_unsigned_hash_trust),
                        ),
                    )
                    if (pending.signerChanged) {
                        Text(
                            stringResource(
                                Lang.settings_plugin_store_signer_changed_warning,
                                pending.previousSignerFingerprint
                                    ?: stringResource(Lang.settings_plugin_store_unsigned),
                            ),
                        )
                    }
                    Text(stringResource(Lang.settings_plugin_store_arbitrary_code_warning))
                }
            },
            confirmButton = {
                TextButton(onClick = { state.confirmInstall() }) { Text(stringResource(Lang.settings_plugin_store_trust_and_install)) }
            },
            dismissButton = {
                TextButton(onClick = { state.cancelInstall() }) { Text(stringResource(Lang.settings_cancel)) }
            },
        )
    }

    if (pendingImportWarning) {
        AlertDialog(
            onDismissRequest = { state.cancelImportPreview() },
            title = { Text(stringResource(Lang.settings_plugin_store_confirm_import_title)) },
            text = {
                Text(
                    stringResource(Lang.settings_plugin_store_import_warning),
                )
            },
            confirmButton = {
                TextButton(onClick = { state.confirmImportPreview() }) { Text(stringResource(Lang.settings_plugin_store_trust_and_import)) }
            },
            dismissButton = {
                TextButton(onClick = { state.cancelImportPreview() }) { Text(stringResource(Lang.settings_cancel)) }
            },
        )
    }

    if (showAddIndex) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddIndex = false },
            title = { Text(stringResource(Lang.settings_plugin_store_add_third_party_title)) },
            text = {
                Column {
                    Text(stringResource(Lang.settings_plugin_store_add_third_party_description))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text(stringResource(Lang.settings_plugin_store_index_url)) },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAddIndex = false
                        pendingCustomIndex = input.trim()
                    },
                    enabled = input.isNotBlank(),
                ) { Text(stringResource(Lang.settings_plugin_store_next)) }
            },
            dismissButton = {
                TextButton(onClick = { showAddIndex = false }) { Text(stringResource(Lang.settings_cancel)) }
            },
        )
    }

    pendingCustomIndex?.let { url ->
        AlertDialog(
            onDismissRequest = { pendingCustomIndex = null },
            title = { Text(stringResource(Lang.settings_plugin_store_confirm_trust_title)) },
            text = {
                Text(
                    stringResource(Lang.settings_plugin_store_confirm_trust_warning, url),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCustomIndex = null
                        state.addCustomIndex(url)
                    },
                ) { Text(stringResource(Lang.settings_plugin_store_trust_and_add)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingCustomIndex = null }) { Text(stringResource(Lang.settings_cancel)) }
            },
        )
    }
}

@Composable
private fun SettingsScope.InstalledSourcePluginItem(
    runtime: SourcePluginRuntimeState,
    busy: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onUninstall: () -> Unit,
    onClearCookies: () -> Unit,
) {
    val plugin = runtime.installed
    TextItem(
        title = { Text(runtime.metadata?.displayName ?: plugin.manifest.displayName) },
        description = {
            Column {
                Text(
                    runtime.errorMessage
                        ?: if (plugin.enabled) {
                            stringResource(Lang.settings_plugin_store_installed_enabled, plugin.id, plugin.version)
                        } else {
                            stringResource(Lang.settings_plugin_store_installed_disabled, plugin.id, plugin.version)
                        },
                )
                Text(
                    stringResource(
                        Lang.settings_plugin_store_website,
                        runtime.metadata?.website ?: plugin.manifest.website,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        icon = (runtime.metadata?.iconUrl ?: plugin.manifest.icon)?.let { iconUrl ->
            {
                AsyncImage(
                    iconUrl,
                    contentDescription = runtime.metadata?.displayName ?: plugin.manifest.displayName,
                    modifier = Modifier.size(40.dp).clip(CircleShape),
                    contentScale = ContentScale.Crop,
                )
            }
        },
        action = {
            Row {
                TextButton(onClick = onClearCookies, enabled = !busy) {
                    Text(stringResource(Lang.settings_plugin_store_clear_cookie))
                }
                androidx.compose.material3.Switch(
                    checked = plugin.enabled,
                    onCheckedChange = onEnabledChange,
                    enabled = !busy && runtime.errorMessage == null,
                )
                IconButton(
                    onClick = onUninstall,
                    enabled = !busy,
                    modifier = Modifier.testTag(SourcePluginStoreTestTags.UNINSTALL_PREFIX + plugin.id),
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = stringResource(Lang.settings_plugin_store_uninstall, plugin.id))
                }
            }
        },
    )
}

@Composable
internal expect fun rememberPluginPicker(state: SourcePluginStoreState): () -> Unit
