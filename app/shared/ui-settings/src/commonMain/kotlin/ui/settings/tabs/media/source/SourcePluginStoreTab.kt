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
        title = { Text("來源插件商店") },
        description = {
            Text(if (appMode.isMature) "可直接下載安裝，或從檔案匯入同一版本的套件。" else "從官方索引安裝影片來源套件。")
        },
        actions = {
            if (appMode.isMature) {
                TextButton(onClick = { pickPlugin() }, enabled = busyPluginIds.isEmpty()) {
                    Text("從檔案匯入")
                }
            }
            IconButton(
                onClick = { state.refresh() },
                enabled = !isRefreshing,
                modifier = Modifier.testTag(SourcePluginStoreTestTags.REFRESH),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "重新整理來源插件")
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
                    TextButton(onClick = { state.refresh() }) { Text("重試") }
                },
                title = { Text("索引或安裝失敗") },
            )
            HorizontalDividerItem()
        }
        trustNotice?.let { notice ->
            TextItem(
                title = { Text("索引信任狀態") },
                description = { Text(notice) },
            )
            HorizontalDividerItem()
        }
        if (!isRefreshing && available.isEmpty() && error == null) {
            TextItem(
                title = { Text("目前沒有可用插件") },
                description = { Text("按右上角重新整理以讀取官方插件索引。") },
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
                            "網站：${entry.website}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!availableEntry.isOfficial) {
                            Text(
                                "第三方索引：${availableEntry.sourceIndexUrl}",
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
                                current == null -> "安裝"
                                repairNeeded -> "重新安裝"
                                updateAvailable -> "更新"
                                else -> "已是最新"
                            },
                        )
                    }
                },
            )
        }
    }

    Group(title = { Text("已安裝插件") }) {
        if (installed.isEmpty()) {
            TextItem(
                title = { Text("尚未安裝來源插件") },
                description = { Text("安裝後插件會出現在影片來源選擇中。") },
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
        title = { Text("第三方插件索引") },
        description = { Text("第三方索引的插件同樣是任意程式碼，加入前請確認來源可信。") },
        actions = {
            TextButton(onClick = { showAddIndex = true }) { Text("新增索引") }
        },
    ) {
        if (customIndexUrls.isEmpty()) {
            TextItem(title = { Text("尚未加入第三方索引") })
        } else {
            customIndexUrls.forEachIndexed { index, url ->
                if (index > 0) HorizontalDividerItem()
                TextItem(
                    title = { Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    action = {
                        TextButton(onClick = { state.removeCustomIndex(url) }) { Text("移除") }
                    },
                )
            }
        }
    }

    pendingInstall?.let { pending ->
        AlertDialog(
            onDismissRequest = { state.cancelInstall() },
            title = { Text("確認安裝插件") },
            text = {
                Column {
                    Text("${pending.available.entry.displayName} v${pending.available.entry.version}")
                    Text("來源索引：${pending.available.sourceIndexUrl}")
                    Text("套件 SHA-256 前綴：${pending.artifactSha256Prefix}")
                    Text(
                        "簽章指紋：" + (pending.available.signerFingerprint ?: "未簽章（hash 信任）"),
                    )
                    if (pending.signerChanged) {
                        Text(
                            "警告：簽章指紋與已安裝記錄不同" +
                                "（原：${pending.previousSignerFingerprint ?: "未簽章"}），" +
                                "這代表發布者金鑰已變更，請確認後再更新。",
                        )
                    }
                    Text("插件是任意程式碼，安裝後將在 App 內執行。只安裝你信任來源的插件。")
                }
            },
            confirmButton = {
                TextButton(onClick = { state.confirmInstall() }) { Text("信任並安裝") }
            },
            dismissButton = {
                TextButton(onClick = { state.cancelInstall() }) { Text("取消") }
            },
        )
    }

    if (pendingImportWarning) {
        AlertDialog(
            onDismissRequest = { state.cancelImportPreview() },
            title = { Text("確認匯入套件") },
            text = {
                Text(
                    "匯入的套件會先複製進 App 私有目錄並驗證雜湊與 manifest，" +
                        "但插件仍是任意程式碼。只匯入你信任來源的檔案。",
                )
            },
            confirmButton = {
                TextButton(onClick = { state.confirmImportPreview() }) { Text("信任並匯入") }
            },
            dismissButton = {
                TextButton(onClick = { state.cancelImportPreview() }) { Text("取消") }
            },
        )
    }

    if (showAddIndex) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddIndex = false },
            title = { Text("新增第三方索引") },
            text = {
                Column {
                    Text("輸入 https 的 index.json URL。第三方索引未經官方簽章，條目與套件必須同 host。")
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("索引 URL") },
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
                ) { Text("下一步") }
            },
            dismissButton = {
                TextButton(onClick = { showAddIndex = false }) { Text("取消") }
            },
        )
    }

    pendingCustomIndex?.let { url ->
        AlertDialog(
            onDismissRequest = { pendingCustomIndex = null },
            title = { Text("確認信任第三方索引") },
            text = {
                Text(
                    "即將信任此索引來源：$url\n" +
                        "該來源發布的插件是任意程式碼，安裝時仍會逐一要求確認。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCustomIndex = null
                        state.addCustomIndex(url)
                    },
                ) { Text("信任並加入") }
            },
            dismissButton = {
                TextButton(onClick = { pendingCustomIndex = null }) { Text("取消") }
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
                        ?: "${plugin.id} · v${plugin.version}${if (plugin.enabled) " · 啟用" else " · 停用"}",
                )
                Text(
                    "網站：${runtime.metadata?.website ?: plugin.manifest.website}",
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
                    Text("清除 Cookie")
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
                    Icon(Icons.Rounded.Delete, contentDescription = "解除安裝 ${plugin.id}")
                }
            }
        },
    )
}

@Composable
internal expect fun rememberPluginPicker(state: SourcePluginStoreState): () -> Unit
