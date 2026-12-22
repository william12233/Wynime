package com.wynime.app.ui.mature

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wynime.app.domain.mature.MatureSyncError
import com.wynime.app.domain.mature.MatureSyncPhase
import com.wynime.app.domain.mature.MatureSyncState
import com.wynime.app.tools.formatDateTime

fun matureSyncErrorText(error: MatureSyncError?): String = when (error) {
    MatureSyncError.UNAUTHORIZED -> "登入已失效，請重新登入"
    MatureSyncError.ACCOUNT_REQUIRED -> "需要登入 Wynime 帳號才能同步"
    MatureSyncError.REJECTED -> "部分變更未被伺服器接受，已保留待傳"
    MatureSyncError.NETWORK -> "網路連線失敗"
    MatureSyncError.UNKNOWN, null -> "同步失敗"
}

/**
 * 成熟首頁/收藏頂部的同步狀態指示：已同步（含時間）、同步中、待傳 N 筆、
 * 失敗（含原因與重試）、未登入僅存本機（含登入入口）。
 * 只出現在成熟模式畫面，一般模式不顯示。
 */
@Composable
fun MatureSyncStatusBar(
    state: MatureSyncState,
    onRetry: () -> Unit,
    onLogin: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lastSyncAtMillis = state.lastSyncAtMillis
    val lastSyncText = if (lastSyncAtMillis != null) formatDateTime(lastSyncAtMillis) else null
    val text = when (state.phase) {
        MatureSyncPhase.SYNCED ->
            if (lastSyncText != null) "已同步 · $lastSyncText" else "已同步"
        MatureSyncPhase.SYNCING -> "同步中…"
        MatureSyncPhase.PENDING -> "待傳 ${state.pendingCount} 筆"
        MatureSyncPhase.FAILED -> "同步失敗：${matureSyncErrorText(state.lastError)}"
        MatureSyncPhase.SIGNED_OUT -> "未登入，收藏與歷史僅存本機"
        MatureSyncPhase.ACCOUNT_REQUIRED -> "需要登入 Wynime 帳號才能跨裝置同步"
        MatureSyncPhase.DISABLED -> "同步已關閉，收藏與歷史僅存本機"
        MatureSyncPhase.ACCOUNT_CONFLICT -> "本機資料屬於其他帳號，同步已暫停"
        MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE -> "跨裝置同步尚未開啟"
    }
    val icon: ImageVector = when (state.phase) {
        MatureSyncPhase.SYNCED -> Icons.Rounded.CloudDone
        MatureSyncPhase.SYNCING -> Icons.Rounded.Sync
        MatureSyncPhase.PENDING -> Icons.Rounded.CloudUpload
        MatureSyncPhase.FAILED, MatureSyncPhase.ACCOUNT_CONFLICT -> Icons.Rounded.SyncProblem
        else -> Icons.Rounded.CloudOff
    }
    val isError = state.phase == MatureSyncPhase.FAILED ||
        state.phase == MatureSyncPhase.ACCOUNT_CONFLICT
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenSettings)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("mature_sync_status_bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp)
                .testTag("mature_sync_status_text"),
        )
        when (state.phase) {
            MatureSyncPhase.FAILED -> {
                if (state.lastError == MatureSyncError.UNAUTHORIZED ||
                    state.lastError == MatureSyncError.ACCOUNT_REQUIRED
                ) {
                    TextButton(onClick = onLogin) { Text("重新登入") }
                } else {
                    TextButton(onClick = onRetry) { Text("重試") }
                }
            }
            MatureSyncPhase.SIGNED_OUT, MatureSyncPhase.ACCOUNT_REQUIRED ->
                TextButton(onClick = onLogin) { Text("登入") }
            else -> Unit
        }
    }
}

/**
 * 首次同步明示與異帳號衝突二選一。只在成熟模式畫面顯示；
 * 選定前同步保持暫停。
 */
@Composable
fun MatureSyncDialogs(
    state: MatureSyncState,
    onConfirmFirstSyncNotice: (enableSync: Boolean) -> Unit,
    onResolveAccountConflict: (mergeIntoCurrent: Boolean) -> Unit,
) {
    when (state.phase) {
        MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE -> {
            AlertDialog(
                onDismissRequest = { onConfirmFirstSyncNotice(false) },
                title = { Text("開啟跨裝置同步？") },
                text = {
                    Text(
                        "成熟模式的收藏與觀看歷史將同步到你的 Wynime 帳號，" +
                            "可在其他裝置繼續觀看。這些資料不會傳到 Bangumi，" +
                            "搜尋紀錄與下載也不會同步。",
                    )
                },
                dismissButton = {
                    TextButton(onClick = { onConfirmFirstSyncNotice(false) }) {
                        Text("先不要，僅存本機")
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onConfirmFirstSyncNotice(true) }) {
                        Text("開啟同步")
                    }
                },
            )
        }
        MatureSyncPhase.ACCOUNT_CONFLICT -> {
            AlertDialog(
                // 必須二選一，選定前同步暫停，避免串帳。
                onDismissRequest = {},
                title = { Text("本機資料屬於其他帳號") },
                text = {
                    Text(
                        "這台裝置的成熟模式收藏與歷史先前同步到另一個 Wynime 帳號。" +
                            "要把本機資料併入目前登入的帳號，還是保留本機、不同步？",
                    )
                },
                dismissButton = {
                    TextButton(onClick = { onResolveAccountConflict(false) }) {
                        Text("保留本機，不同步")
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onResolveAccountConflict(true) }) {
                        Text("併入目前帳號")
                    }
                },
            )
        }
        else -> Unit
    }
}
