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
import com.wynime.app.ui.foundation.WynimeSpacing
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.mature_retry
import com.wynime.app.ui.lang.mature_sync_account_required_cross_device
import com.wynime.app.ui.lang.mature_sync_conflict_title
import com.wynime.app.ui.lang.mature_sync_conflict_warning
import com.wynime.app.ui.lang.mature_sync_disabled_local
import com.wynime.app.ui.lang.mature_sync_enable
import com.wynime.app.ui.lang.mature_sync_enable_title
import com.wynime.app.ui.lang.mature_sync_enable_warning
import com.wynime.app.ui.lang.mature_sync_keep_local
import com.wynime.app.ui.lang.mature_sync_merge_into_current
import com.wynime.app.ui.lang.mature_sync_not_enabled_yet
import com.wynime.app.ui.lang.mature_sync_not_now_local
import com.wynime.app.ui.lang.mature_sync_sign_in
import com.wynime.app.ui.lang.mature_sync_sign_in_again
import com.wynime.app.ui.lang.mature_sync_signed_out_local
import com.wynime.app.ui.lang.settings_cloud_sync_pending
import com.wynime.app.ui.lang.settings_cloud_sync_synced
import com.wynime.app.ui.lang.settings_cloud_sync_syncing
import com.wynime.app.ui.lang.settings_mature_sync_account_conflict
import com.wynime.app.ui.lang.settings_mature_sync_account_required
import com.wynime.app.ui.lang.settings_mature_sync_error_network
import com.wynime.app.ui.lang.settings_mature_sync_error_rejected
import com.wynime.app.ui.lang.settings_mature_sync_error_sync_failed
import com.wynime.app.ui.lang.settings_mature_sync_error_unauthorized
import com.wynime.app.ui.lang.settings_mature_sync_failed_reason
import com.wynime.app.ui.lang.settings_mature_sync_synced_at
import org.jetbrains.compose.resources.stringResource

@Composable
fun matureSyncErrorText(error: MatureSyncError?): String = when (error) {
    MatureSyncError.UNAUTHORIZED -> stringResource(Lang.settings_mature_sync_error_unauthorized)
    MatureSyncError.ACCOUNT_REQUIRED -> stringResource(Lang.settings_mature_sync_account_required)
    MatureSyncError.REJECTED -> stringResource(Lang.settings_mature_sync_error_rejected)
    MatureSyncError.NETWORK -> stringResource(Lang.settings_mature_sync_error_network)
    MatureSyncError.UNKNOWN, null -> stringResource(Lang.settings_mature_sync_error_sync_failed)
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
            if (lastSyncText != null) stringResource(Lang.settings_mature_sync_synced_at, lastSyncText) else stringResource(Lang.settings_cloud_sync_synced)
        MatureSyncPhase.SYNCING -> stringResource(Lang.settings_cloud_sync_syncing)
        MatureSyncPhase.PENDING -> stringResource(Lang.settings_cloud_sync_pending, state.pendingCount)
        MatureSyncPhase.FAILED -> stringResource(Lang.settings_mature_sync_failed_reason, matureSyncErrorText(state.lastError))
        MatureSyncPhase.SIGNED_OUT -> stringResource(Lang.mature_sync_signed_out_local)
        MatureSyncPhase.ACCOUNT_REQUIRED -> stringResource(Lang.mature_sync_account_required_cross_device)
        MatureSyncPhase.DISABLED -> stringResource(Lang.mature_sync_disabled_local)
        MatureSyncPhase.ACCOUNT_CONFLICT -> stringResource(Lang.settings_mature_sync_account_conflict)
        MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE -> stringResource(Lang.mature_sync_not_enabled_yet)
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
            .padding(horizontal = WynimeSpacing.lg, vertical = 6.dp)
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
                .padding(start = WynimeSpacing.sm)
                .testTag("mature_sync_status_text"),
        )
        when (state.phase) {
            MatureSyncPhase.FAILED -> {
                if (state.lastError == MatureSyncError.UNAUTHORIZED ||
                    state.lastError == MatureSyncError.ACCOUNT_REQUIRED
                ) {
                    TextButton(onClick = onLogin) { Text(stringResource(Lang.mature_sync_sign_in_again)) }
                } else {
                    TextButton(onClick = onRetry) { Text(stringResource(Lang.mature_retry)) }
                }
            }
            MatureSyncPhase.SIGNED_OUT, MatureSyncPhase.ACCOUNT_REQUIRED ->
                TextButton(onClick = onLogin) { Text(stringResource(Lang.mature_sync_sign_in)) }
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
                title = { Text(stringResource(Lang.mature_sync_enable_title)) },
                text = {
                    Text(
                        stringResource(Lang.mature_sync_enable_warning),
                    )
                },
                dismissButton = {
                    TextButton(onClick = { onConfirmFirstSyncNotice(false) }) {
                        Text(stringResource(Lang.mature_sync_not_now_local))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onConfirmFirstSyncNotice(true) }) {
                        Text(stringResource(Lang.mature_sync_enable))
                    }
                },
            )
        }
        MatureSyncPhase.ACCOUNT_CONFLICT -> {
            AlertDialog(
                // 必須二選一，選定前同步暫停，避免串帳。
                onDismissRequest = {},
                title = { Text(stringResource(Lang.mature_sync_conflict_title)) },
                text = {
                    Text(
                        stringResource(Lang.mature_sync_conflict_warning),
                    )
                },
                dismissButton = {
                    TextButton(onClick = { onResolveAccountConflict(false) }) {
                        Text(stringResource(Lang.mature_sync_keep_local))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onResolveAccountConflict(true) }) {
                        Text(stringResource(Lang.mature_sync_merge_into_current))
                    }
                },
            )
        }
        else -> Unit
    }
}
