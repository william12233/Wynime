package com.wynime.app.ui.settings.account

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wynime.app.domain.mature.MatureSyncError
import com.wynime.app.domain.mature.MatureSyncPhase
import com.wynime.app.domain.mature.MatureSyncer
import com.wynime.app.mode.AppMode
import com.wynime.app.mode.LocalAppModeController
import com.wynime.app.tools.formatDateTime
import com.wynime.app.ui.settings.framework.components.SettingsScope
import com.wynime.app.ui.settings.framework.components.SwitchItem
import com.wynime.app.ui.settings.framework.components.TextItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform

/**
 * 成熟模式同步設定：只在成熟模式顯示，一般模式設定不出現成熟字樣。
 * 同步開關、狀態、立即同步、綁定帳號、清雲端（二選一）與清本機入口。
 */
@Composable
fun SettingsScope.MatureSyncSettingsGroup() {
    val appMode by LocalAppModeController.current.mode.collectAsStateWithLifecycle()
    if (appMode != AppMode.Mature) return
    val syncer = remember { KoinPlatform.getKoin().getOrNull<MatureSyncer>() } ?: return
    val state by syncer.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showClearCloud by remember { mutableStateOf(false) }
    var showClearLocal by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = matureSyncSettingsErrorText(e)
            } finally {
                busy = false
            }
        }
    }

    val lastSyncAtMillis = state.lastSyncAtMillis
    val lastSyncText = if (lastSyncAtMillis != null) formatDateTime(lastSyncAtMillis) else null
    val statusText = when (state.phase) {
        MatureSyncPhase.SYNCED ->
            if (lastSyncText != null) "已同步 · $lastSyncText" else "已同步"
        MatureSyncPhase.SYNCING -> "同步中…"
        MatureSyncPhase.PENDING -> "待傳 ${state.pendingCount} 筆"
        MatureSyncPhase.FAILED -> "同步失敗：${matureSyncErrorText(state.lastError)}"
        MatureSyncPhase.SIGNED_OUT -> "未登入，僅存本機"
        MatureSyncPhase.ACCOUNT_REQUIRED -> "需要登入 Wynime 帳號才能同步"
        MatureSyncPhase.DISABLED -> "同步已關閉，僅存本機"
        MatureSyncPhase.ACCOUNT_CONFLICT -> "本機資料屬於其他帳號，同步已暫停"
        MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE -> "尚未開啟跨裝置同步"
    }

    Group(
        title = { Text("成熟模式同步") },
        modifier = Modifier.testTag("mature-sync-settings-group"),
    ) {
        SwitchItem(
            checked = state.syncEnabled,
            onCheckedChange = { enabled ->
                runAction { syncer.setSyncEnabled(enabled) }
            },
            title = { Text("跨裝置同步") },
            description = {
                Text("收藏與觀看歷史同步到你的 Wynime 帳號，不會傳到 Bangumi。搜尋紀錄與下載不同步。")
            },
            modifier = Modifier.testTag("mature-sync-enabled-switch"),
        )
        TextItem(
            title = { Text("同步狀態") },
            description = { Text(statusText) },
            modifier = Modifier.testTag("mature-sync-status"),
        )
        if (state.phase == MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE) {
            TextItem(
                title = { Text("開啟跨裝置同步") },
                description = {
                    Text("收藏與歷史將同步到你的 Wynime 帳號，不會傳到 Bangumi。")
                },
                onClick = { runAction { syncer.confirmFirstSyncNotice(true) } },
                modifier = Modifier.testTag("mature-sync-confirm-notice"),
            )
        }
        if (state.phase == MatureSyncPhase.ACCOUNT_CONFLICT) {
            TextItem(
                title = { Text("把本機資料併入目前帳號") },
                description = { Text("本機收藏與歷史將上傳到目前登入的帳號並合併。") },
                onClick = { runAction { syncer.resolveAccountConflict(true) } },
                modifier = Modifier.testTag("mature-sync-conflict-merge"),
            )
            TextItem(
                title = { Text("保留本機，不同步") },
                description = { Text("本機資料保留，同步保持關閉。") },
                onClick = { runAction { syncer.resolveAccountConflict(false) } },
                modifier = Modifier.testTag("mature-sync-conflict-keep-local"),
            )
        }
        TextItem(
            title = { Text("立即同步") },
            description = {
                Text(
                    if (state.signedInAccountId == null) {
                        "登入 Wynime 帳號後可跨裝置同步。"
                    } else {
                        "立即推送待傳變更並拉取其他裝置的收藏與歷史。"
                    },
                )
            },
            onClick = if (state.signedInAccountId == null || busy) {
                null
            } else {
                { runAction { syncer.syncNow() } }
            },
            modifier = Modifier.testTag("mature-sync-now"),
        )
        TextItem(
            title = { Text("綁定帳號") },
            description = {
                Text(
                    when {
                        state.signedInAccountId == null -> "未登入"
                        state.ownerAccountId == null ->
                            "尚未綁定，首次同步後綁定 ${state.signedInEmail ?: "目前帳號"}"
                        state.ownerAccountId == state.signedInAccountId ->
                            state.signedInEmail ?: "目前帳號"
                        else -> "本機資料綁定其他帳號"
                    },
                )
            },
            modifier = Modifier.testTag("mature-sync-owner"),
        )
        TextItem(
            title = { Text("清除雲端成熟資料") },
            description = { Text("刪除 Wynime 帳號雲端的成熟收藏與歷史。") },
            onClick = if (state.signedInAccountId == null || busy) {
                null
            } else {
                { showClearCloud = true }
            },
            modifier = Modifier.testTag("mature-sync-clear-cloud"),
        )
        TextItem(
            title = { Text("清除本機成熟資料") },
            description = { Text("只清除這台裝置的成熟收藏、歷史與搜尋紀錄，雲端保留。") },
            onClick = if (busy) null else { { showClearLocal = true } },
            modifier = Modifier.testTag("mature-sync-clear-local"),
        )
    }

    if (showClearCloud) {
        AlertDialog(
            onDismissRequest = { showClearCloud = false },
            title = { Text("清除雲端成熟資料？") },
            text = {
                Column {
                    Text(
                        "只清雲端：本機資料保留並關閉同步，不會被自動推回雲端；" +
                            "其他裝置下次同步時本機成熟資料也會被清除。\n\n" +
                            "雲端與本機一起清：這台與雲端的成熟收藏、歷史全部刪除。",
                    )
                    TextButton(
                        onClick = {
                            showClearCloud = false
                            runAction { syncer.clearCloud(alsoClearLocal = false) }
                        },
                        modifier = Modifier.testTag("mature-sync-clear-cloud-only"),
                    ) {
                        Text("只清雲端，保留本機並關閉同步")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCloud = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCloud = false
                        runAction { syncer.clearCloud(alsoClearLocal = true) }
                    },
                    modifier = Modifier.testTag("mature-sync-clear-cloud-and-local"),
                ) {
                    Text("雲端與本機一起清")
                }
            },
        )
    }
    if (showClearLocal) {
        AlertDialog(
            onDismissRequest = { showClearLocal = false },
            title = { Text("清除本機成熟資料？") },
            text = {
                Text(
                    "只清除這台裝置的成熟收藏、歷史與搜尋紀錄，雲端資料保留。" +
                        "同步開啟時，其他裝置之後的新變更仍會同步進來；" +
                        "要全部刪除請用「清除雲端成熟資料」。",
                )
            },
            dismissButton = {
                TextButton(onClick = { showClearLocal = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLocal = false
                        runAction { syncer.clearLocalData() }
                    },
                    modifier = Modifier.testTag("mature-sync-clear-local-confirm"),
                ) {
                    Text("清除本機")
                }
            },
        )
    }
    errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text("操作失敗") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { errorMessage = null }) { Text("知道了") }
            },
        )
    }
}

private fun matureSyncErrorText(error: MatureSyncError?): String = when (error) {
    MatureSyncError.UNAUTHORIZED -> "登入已失效，請重新登入"
    MatureSyncError.ACCOUNT_REQUIRED -> "需要登入 Wynime 帳號才能同步"
    MatureSyncError.REJECTED -> "部分變更未被伺服器接受，已保留待傳"
    MatureSyncError.NETWORK -> "網路連線失敗"
    MatureSyncError.UNKNOWN, null -> "同步失敗"
}

private fun matureSyncSettingsErrorText(e: Exception): String =
    // MatureSyncException 的 message 是錯誤分類名稱，不含標題或封面資訊。
    when (e.message) {
        MatureSyncError.UNAUTHORIZED.name -> "登入已失效，請重新登入後再試。"
        MatureSyncError.ACCOUNT_REQUIRED.name -> "需要登入 Wynime 帳號才能執行此操作。"
        MatureSyncError.NETWORK.name -> "網路連線失敗，請稍後再試。"
        else -> "操作失敗，請稍後再試。"
    }
