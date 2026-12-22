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
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_cancel
import com.wynime.app.ui.lang.settings_cloud_sync_pending
import com.wynime.app.ui.lang.settings_cloud_sync_synced
import com.wynime.app.ui.lang.settings_cloud_sync_syncing
import com.wynime.app.ui.lang.settings_mature_sync_account_conflict
import com.wynime.app.ui.lang.settings_mature_sync_account_required
import com.wynime.app.ui.lang.settings_mature_sync_acknowledge
import com.wynime.app.ui.lang.settings_mature_sync_bind_after_first_sync
import com.wynime.app.ui.lang.settings_mature_sync_bound_account
import com.wynime.app.ui.lang.settings_mature_sync_bound_other_account
import com.wynime.app.ui.lang.settings_mature_sync_clear_cloud
import com.wynime.app.ui.lang.settings_mature_sync_clear_cloud_and_local
import com.wynime.app.ui.lang.settings_mature_sync_clear_cloud_description
import com.wynime.app.ui.lang.settings_mature_sync_clear_cloud_only
import com.wynime.app.ui.lang.settings_mature_sync_clear_cloud_title
import com.wynime.app.ui.lang.settings_mature_sync_clear_cloud_warning
import com.wynime.app.ui.lang.settings_mature_sync_clear_local
import com.wynime.app.ui.lang.settings_mature_sync_clear_local_confirm
import com.wynime.app.ui.lang.settings_mature_sync_clear_local_description
import com.wynime.app.ui.lang.settings_mature_sync_clear_local_title
import com.wynime.app.ui.lang.settings_mature_sync_clear_local_warning
import com.wynime.app.ui.lang.settings_mature_sync_cross_device
import com.wynime.app.ui.lang.settings_mature_sync_cross_device_description
import com.wynime.app.ui.lang.settings_mature_sync_current_account
import com.wynime.app.ui.lang.settings_mature_sync_disabled_local
import com.wynime.app.ui.lang.settings_mature_sync_enable
import com.wynime.app.ui.lang.settings_mature_sync_enable_description
import com.wynime.app.ui.lang.settings_mature_sync_error_account_required_action
import com.wynime.app.ui.lang.settings_mature_sync_error_network
import com.wynime.app.ui.lang.settings_mature_sync_error_network_retry
import com.wynime.app.ui.lang.settings_mature_sync_error_operation_failed_retry
import com.wynime.app.ui.lang.settings_mature_sync_error_rejected
import com.wynime.app.ui.lang.settings_mature_sync_error_sync_failed
import com.wynime.app.ui.lang.settings_mature_sync_error_unauthorized
import com.wynime.app.ui.lang.settings_mature_sync_error_unauthorized_retry
import com.wynime.app.ui.lang.settings_mature_sync_failed_reason
import com.wynime.app.ui.lang.settings_mature_sync_keep_local
import com.wynime.app.ui.lang.settings_mature_sync_keep_local_description
import com.wynime.app.ui.lang.settings_mature_sync_merge_local
import com.wynime.app.ui.lang.settings_mature_sync_merge_local_description
import com.wynime.app.ui.lang.settings_mature_sync_not_enabled_yet
import com.wynime.app.ui.lang.settings_mature_sync_not_signed_in
import com.wynime.app.ui.lang.settings_mature_sync_now
import com.wynime.app.ui.lang.settings_mature_sync_now_description
import com.wynime.app.ui.lang.settings_mature_sync_now_signed_out_description
import com.wynime.app.ui.lang.settings_mature_sync_operation_failed
import com.wynime.app.ui.lang.settings_mature_sync_signed_out_local
import com.wynime.app.ui.lang.settings_mature_sync_status
import com.wynime.app.ui.lang.settings_mature_sync_synced_at
import com.wynime.app.ui.lang.settings_mature_sync_title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.getString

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
            if (lastSyncText != null) stringResource(Lang.settings_mature_sync_synced_at, lastSyncText) else stringResource(Lang.settings_cloud_sync_synced)
        MatureSyncPhase.SYNCING -> stringResource(Lang.settings_cloud_sync_syncing)
        MatureSyncPhase.PENDING -> stringResource(Lang.settings_cloud_sync_pending, state.pendingCount)
        MatureSyncPhase.FAILED -> stringResource(Lang.settings_mature_sync_failed_reason, matureSyncErrorText(state.lastError))
        MatureSyncPhase.SIGNED_OUT -> stringResource(Lang.settings_mature_sync_signed_out_local)
        MatureSyncPhase.ACCOUNT_REQUIRED -> stringResource(Lang.settings_mature_sync_account_required)
        MatureSyncPhase.DISABLED -> stringResource(Lang.settings_mature_sync_disabled_local)
        MatureSyncPhase.ACCOUNT_CONFLICT -> stringResource(Lang.settings_mature_sync_account_conflict)
        MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE -> stringResource(Lang.settings_mature_sync_not_enabled_yet)
    }

    Group(
        title = { Text(stringResource(Lang.settings_mature_sync_title)) },
        modifier = Modifier.testTag("mature-sync-settings-group"),
    ) {
        SwitchItem(
            checked = state.syncEnabled,
            onCheckedChange = { enabled ->
                runAction { syncer.setSyncEnabled(enabled) }
            },
            title = { Text(stringResource(Lang.settings_mature_sync_cross_device)) },
            description = {
                Text(stringResource(Lang.settings_mature_sync_cross_device_description))
            },
            modifier = Modifier.testTag("mature-sync-enabled-switch"),
        )
        TextItem(
            title = { Text(stringResource(Lang.settings_mature_sync_status)) },
            description = { Text(statusText) },
            modifier = Modifier.testTag("mature-sync-status"),
        )
        if (state.phase == MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE) {
            TextItem(
                title = { Text(stringResource(Lang.settings_mature_sync_enable)) },
                description = {
                    Text(stringResource(Lang.settings_mature_sync_enable_description))
                },
                onClick = { runAction { syncer.confirmFirstSyncNotice(true) } },
                modifier = Modifier.testTag("mature-sync-confirm-notice"),
            )
        }
        if (state.phase == MatureSyncPhase.ACCOUNT_CONFLICT) {
            TextItem(
                title = { Text(stringResource(Lang.settings_mature_sync_merge_local)) },
                description = { Text(stringResource(Lang.settings_mature_sync_merge_local_description)) },
                onClick = { runAction { syncer.resolveAccountConflict(true) } },
                modifier = Modifier.testTag("mature-sync-conflict-merge"),
            )
            TextItem(
                title = { Text(stringResource(Lang.settings_mature_sync_keep_local)) },
                description = { Text(stringResource(Lang.settings_mature_sync_keep_local_description)) },
                onClick = { runAction { syncer.resolveAccountConflict(false) } },
                modifier = Modifier.testTag("mature-sync-conflict-keep-local"),
            )
        }
        TextItem(
            title = { Text(stringResource(Lang.settings_mature_sync_now)) },
            description = {
                Text(
                    if (state.signedInAccountId == null) {
                        stringResource(Lang.settings_mature_sync_now_signed_out_description)
                    } else {
                        stringResource(Lang.settings_mature_sync_now_description)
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
            title = { Text(stringResource(Lang.settings_mature_sync_bound_account)) },
            description = {
                Text(
                    when {
                        state.signedInAccountId == null -> stringResource(Lang.settings_mature_sync_not_signed_in)
                        state.ownerAccountId == null ->
                            stringResource(
                                Lang.settings_mature_sync_bind_after_first_sync,
                                state.signedInEmail ?: stringResource(Lang.settings_mature_sync_current_account),
                            )
                        state.ownerAccountId == state.signedInAccountId ->
                            state.signedInEmail ?: stringResource(Lang.settings_mature_sync_current_account)
                        else -> stringResource(Lang.settings_mature_sync_bound_other_account)
                    },
                )
            },
            modifier = Modifier.testTag("mature-sync-owner"),
        )
        TextItem(
            title = { Text(stringResource(Lang.settings_mature_sync_clear_cloud)) },
            description = { Text(stringResource(Lang.settings_mature_sync_clear_cloud_description)) },
            onClick = if (state.signedInAccountId == null || busy) {
                null
            } else {
                { showClearCloud = true }
            },
            modifier = Modifier.testTag("mature-sync-clear-cloud"),
        )
        TextItem(
            title = { Text(stringResource(Lang.settings_mature_sync_clear_local)) },
            description = { Text(stringResource(Lang.settings_mature_sync_clear_local_description)) },
            onClick = if (busy) null else { { showClearLocal = true } },
            modifier = Modifier.testTag("mature-sync-clear-local"),
        )
    }

    if (showClearCloud) {
        AlertDialog(
            onDismissRequest = { showClearCloud = false },
            title = { Text(stringResource(Lang.settings_mature_sync_clear_cloud_title)) },
            text = {
                Column {
                    Text(
                        stringResource(Lang.settings_mature_sync_clear_cloud_warning),
                    )
                    TextButton(
                        onClick = {
                            showClearCloud = false
                            runAction { syncer.clearCloud(alsoClearLocal = false) }
                        },
                        modifier = Modifier.testTag("mature-sync-clear-cloud-only"),
                    ) {
                        Text(stringResource(Lang.settings_mature_sync_clear_cloud_only))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCloud = false }) { Text(stringResource(Lang.settings_cancel)) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCloud = false
                        runAction { syncer.clearCloud(alsoClearLocal = true) }
                    },
                    modifier = Modifier.testTag("mature-sync-clear-cloud-and-local"),
                ) {
                    Text(stringResource(Lang.settings_mature_sync_clear_cloud_and_local))
                }
            },
        )
    }
    if (showClearLocal) {
        AlertDialog(
            onDismissRequest = { showClearLocal = false },
            title = { Text(stringResource(Lang.settings_mature_sync_clear_local_title)) },
            text = {
                Text(
                    stringResource(Lang.settings_mature_sync_clear_local_warning),
                )
            },
            dismissButton = {
                TextButton(onClick = { showClearLocal = false }) { Text(stringResource(Lang.settings_cancel)) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLocal = false
                        runAction { syncer.clearLocalData() }
                    },
                    modifier = Modifier.testTag("mature-sync-clear-local-confirm"),
                ) {
                    Text(stringResource(Lang.settings_mature_sync_clear_local_confirm))
                }
            },
        )
    }
    errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            title = { Text(stringResource(Lang.settings_mature_sync_operation_failed)) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { errorMessage = null }) { Text(stringResource(Lang.settings_mature_sync_acknowledge)) }
            },
        )
    }
}

@Composable
private fun matureSyncErrorText(error: MatureSyncError?): String = when (error) {
    MatureSyncError.UNAUTHORIZED -> stringResource(Lang.settings_mature_sync_error_unauthorized)
    MatureSyncError.ACCOUNT_REQUIRED -> stringResource(Lang.settings_mature_sync_account_required)
    MatureSyncError.REJECTED -> stringResource(Lang.settings_mature_sync_error_rejected)
    MatureSyncError.NETWORK -> stringResource(Lang.settings_mature_sync_error_network)
    MatureSyncError.UNKNOWN, null -> stringResource(Lang.settings_mature_sync_error_sync_failed)
}

private suspend fun matureSyncSettingsErrorText(e: Exception): String =
    // MatureSyncException 的 message 是錯誤分類名稱，不含標題或封面資訊。
    when (e.message) {
        MatureSyncError.UNAUTHORIZED.name -> getString(Lang.settings_mature_sync_error_unauthorized_retry)
        MatureSyncError.ACCOUNT_REQUIRED.name -> getString(Lang.settings_mature_sync_error_account_required_action)
        MatureSyncError.NETWORK.name -> getString(Lang.settings_mature_sync_error_network_retry)
        else -> getString(Lang.settings_mature_sync_error_operation_failed_retry)
    }
