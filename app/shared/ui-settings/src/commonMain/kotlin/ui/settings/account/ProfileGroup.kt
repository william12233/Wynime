package com.wynime.app.ui.settings.account

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wynime.app.domain.session.AccountDeviceInfo
import com.wynime.app.domain.session.AccountErrorKind
import com.wynime.app.domain.session.auth.OAuthPlatform
import com.wynime.app.tools.formatDateTime
import com.wynime.app.platform.LocalContext
import com.wynime.app.platform.navigation.rememberAsyncBrowserNavigator
import kotlinx.coroutines.launch
import com.wynime.app.ui.foundation.avatar.AvatarImage
import com.wynime.app.ui.foundation.icons.BangumiNext
import com.wynime.app.ui.foundation.layout.currentWindowAdaptiveInfo1
import com.wynime.app.ui.foundation.layout.isHeightAtLeastExpanded
import com.wynime.app.ui.foundation.rememberAsyncHandler
import com.wynime.app.ui.foundation.widgets.HeroIcon
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_wynime_account_delete
import com.wynime.app.ui.lang.settings_wynime_account_delete_warning
import com.wynime.app.ui.lang.settings_account_tracking_sync_description
import com.wynime.app.ui.lang.settings_account_tracking_sync_title
import com.wynime.app.ui.lang.settings_account_tracking_sync_network_error
import com.wynime.app.ui.lang.settings_cancel
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_account
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_link
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_link_description
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_linked
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_linked_description
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_login
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_login_description
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_logout
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_logout_description
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_reauthorize
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_reauthorize_description
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_unlink
import com.wynime.app.ui.lang.settings_wynime_account_bangumi_unlink_description
import com.wynime.app.ui.lang.settings_wynime_account_cancel_authorization
import com.wynime.app.ui.lang.settings_wynime_account_cancel_authorization_description
import com.wynime.app.ui.lang.settings_wynime_account_device_current
import com.wynime.app.ui.lang.settings_wynime_account_device_last_used
import com.wynime.app.ui.lang.settings_wynime_account_error_cancelled
import com.wynime.app.ui.lang.settings_wynime_account_error_denied
import com.wynime.app.ui.lang.settings_wynime_account_error_operation_failed
import com.wynime.app.ui.lang.settings_wynime_account_error_server
import com.wynime.app.ui.lang.settings_wynime_account_error_server_not_configured
import com.wynime.app.ui.lang.settings_wynime_account_error_tap_retry
import com.wynime.app.ui.lang.settings_wynime_account_error_timeout
import com.wynime.app.ui.lang.settings_wynime_account_google_login
import com.wynime.app.ui.lang.settings_wynime_account_google_login_description
import com.wynime.app.ui.lang.settings_wynime_account_google_not_configured
import com.wynime.app.ui.lang.settings_wynime_account_legacy_description
import com.wynime.app.ui.lang.settings_wynime_account_legacy_detected
import com.wynime.app.ui.lang.settings_wynime_account_legacy_link_description
import com.wynime.app.ui.lang.settings_wynime_account_logout
import com.wynime.app.ui.lang.settings_wynime_account_logout_clear_local
import com.wynime.app.ui.lang.settings_wynime_account_logout_description
import com.wynime.app.ui.lang.settings_wynime_account_logout_title
import com.wynime.app.ui.lang.settings_wynime_account_logout_warning
import com.wynime.app.ui.lang.settings_wynime_account_pending_removals
import com.wynime.app.ui.lang.settings_wynime_account_pending_removals_summary
import com.wynime.app.ui.lang.settings_wynime_account_removal_job_authorize_first
import com.wynime.app.ui.lang.settings_wynime_account_removal_job_failed
import com.wynime.app.ui.lang.settings_wynime_account_removal_job_retry
import com.wynime.app.ui.lang.settings_wynime_account_removal_job_waiting
import com.wynime.app.ui.lang.settings_wynime_account_revoke_device_title
import com.wynime.app.ui.lang.settings_wynime_account_revoke_device_warning
import com.wynime.app.ui.lang.settings_wynime_account_revoke_login
import com.wynime.app.ui.lang.settings_wynime_account_sync_collections_description
import com.wynime.app.ui.lang.settings_wynime_account_sync_collections_now
import com.wynime.app.ui.lang.settings_wynime_account_sync_details
import com.wynime.app.ui.lang.settings_wynime_account_sync_details_description
import com.wynime.app.ui.lang.settings_wynime_account_title
import com.wynime.app.ui.lang.settings_wynime_account_unknown_device
import com.wynime.app.ui.lang.settings_wynime_account_unlink
import com.wynime.app.ui.lang.settings_wynime_account_unlink_bangumi_title
import com.wynime.app.ui.lang.settings_wynime_account_unlink_bangumi_warning
import com.wynime.app.ui.lang.settings_wynime_account_waiting_authorization
import com.wynime.app.ui.lang.settings_wynime_account_waiting_authorization_description
import com.wynime.app.ui.lang.settings_wynime_account_web_login_agree
import com.wynime.app.ui.lang.settings_wynime_account_web_login_decline
import com.wynime.app.ui.lang.settings_wynime_account_web_login_finish
import com.wynime.app.ui.lang.settings_wynime_account_web_login_hint
import com.wynime.app.ui.lang.settings_wynime_account_web_login_title
import com.wynime.app.ui.lang.settings_wynime_account_web_login_warning
import com.wynime.app.ui.lang.settings_wynime_account_web_session_active
import com.wynime.app.ui.lang.settings_wynime_account_web_session_active_description
import com.wynime.app.ui.lang.settings_wynime_account_web_session_invalid
import com.wynime.app.ui.lang.settings_wynime_account_web_session_none
import com.wynime.app.ui.lang.settings_wynime_account_web_session_none_description
import com.wynime.app.ui.lang.settings_wynime_account_web_session_unsupported
import com.wynime.app.ui.settings.framework.components.SettingsScope
import com.wynime.app.ui.settings.framework.components.TextItem
import org.jetbrains.compose.resources.stringResource

@Composable
fun SettingsScope.ProfileGroup(
    onNavigateToBangumiSync: () -> Unit,
    onNavigateToOAuth: (OAuthPlatform) -> Unit,
    vm: ProfileViewModel = viewModel<ProfileViewModel> { ProfileViewModel() },
    accountVm: WynimeAccountViewModel = viewModel<WynimeAccountViewModel> { WynimeAccountViewModel() },
    modifier: Modifier = Modifier,

) {
    val state by vm.stateFlow.collectAsStateWithLifecycle(initialValue = AccountSettingsState.Empty)
    val asyncHandler = rememberAsyncHandler()
    val scope = rememberCoroutineScope()
    val browserNavigator = rememberAsyncBrowserNavigator()
    val context = LocalContext.current
    val account by accountVm.account.collectAsStateWithLifecycle(initialValue = null)
    val devices by accountVm.devices.collectAsStateWithLifecycle()
    val syncMessage by accountVm.syncMessage.collectAsStateWithLifecycle()
    val accountError by accountVm.accountError.collectAsStateWithLifecycle()
    val hasLegacySession by accountVm.hasLegacySession.collectAsStateWithLifecycle()
    val waiting by accountVm.waiting.collectAsStateWithLifecycle()
    val accountBusy by accountVm.busy.collectAsStateWithLifecycle()
    val webSessionStatus by accountVm.webSessionStatus.collectAsStateWithLifecycle()
    val removalJobs by accountVm.removalJobs.collectAsStateWithLifecycle()
    val webLoginBrowser by accountVm.webLoginBrowser.collectAsStateWithLifecycle()
    var confirmDeletion by remember(account?.accountId) { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var confirmUnlink by remember { mutableStateOf(false) }
    var webSessionConsent by remember { mutableStateOf(false) }
    var revokeTarget by remember { mutableStateOf<AccountDeviceInfo?>(null) }
    LaunchedEffect(account?.accountId, account?.bangumiLinked) {
        if (account?.bangumiLinked == true) accountVm.refreshWebSessionAndJobs()
    }
    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text(stringResource(Lang.settings_wynime_account_logout_title)) },
            text = {
                Text(
                    stringResource(Lang.settings_wynime_account_logout_warning),
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text(stringResource(Lang.settings_cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    scope.launch { accountVm.logout() }
                }) { Text(stringResource(Lang.settings_wynime_account_logout_clear_local)) }
            },
        )
    }
    if (confirmUnlink) {
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text(stringResource(Lang.settings_wynime_account_unlink_bangumi_title)) },
            text = {
                Text(
                    stringResource(Lang.settings_wynime_account_unlink_bangumi_warning),
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmUnlink = false }) { Text(stringResource(Lang.settings_cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnlink = false
                    scope.launch { accountVm.unlinkBangumi() }
                }) { Text(stringResource(Lang.settings_wynime_account_unlink)) }
            },
        )
    }
    if (webSessionConsent) {
        AlertDialog(
            onDismissRequest = { webSessionConsent = false },
            title = { Text(stringResource(Lang.settings_wynime_account_web_login_title)) },
            text = {
                Text(
                    stringResource(Lang.settings_wynime_account_web_login_warning),
                )
            },
            dismissButton = {
                TextButton(onClick = { webSessionConsent = false }) { Text(stringResource(Lang.settings_wynime_account_web_login_decline)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    webSessionConsent = false
                    scope.launch { accountVm.startBangumiWebLogin() }
                }) { Text(stringResource(Lang.settings_wynime_account_web_login_agree)) }
            },
        )
    }
    webLoginBrowser?.let { browser ->
        Dialog(
            onDismissRequest = { if (!accountBusy) accountVm.cancelBangumiWebLogin() },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth()) {
                    TextButton(enabled = !accountBusy, onClick = { accountVm.cancelBangumiWebLogin() }) { Text(stringResource(Lang.settings_cancel)) }
                    Text(
                        stringResource(Lang.settings_wynime_account_web_login_hint),
                        modifier = Modifier.weight(1f).padding(top = 12.dp),
                    )
                    Button(
                        onClick = { scope.launch { accountVm.finishBangumiWebLogin() } },
                        enabled = !accountBusy,
                    ) { Text(stringResource(Lang.settings_wynime_account_web_login_finish)) }
                }
                accountError?.let { error ->
                    TextButton(
                        onClick = { scope.launch { accountVm.retryLast() } },
                        enabled = !accountBusy && error.retryable,
                        modifier = Modifier.fillMaxWidth().testTag("wynime-web-authorization-error"),
                    ) {
                        Text(
                            accountErrorTitle(error.kind) + " · " + error.message +
                                if (error.retryable) stringResource(Lang.settings_wynime_account_error_tap_retry) else "",
                        )
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    browser.View(Modifier.fillMaxSize())
                }
            }
        }
    }
    revokeTarget?.let { device ->
        AlertDialog(
            onDismissRequest = { revokeTarget = null },
            title = { Text(stringResource(Lang.settings_wynime_account_revoke_device_title)) },
            text = {
                Text(
                    stringResource(
                            Lang.settings_wynime_account_revoke_device_warning,
                            device.deviceName ?: stringResource(Lang.settings_wynime_account_unknown_device),
                            formatDateTime(device.lastUsedAtMillis),
                        ),
                )
            },
            dismissButton = {
                TextButton(onClick = { revokeTarget = null }) { Text(stringResource(Lang.settings_cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    revokeTarget = null
                    scope.launch { accountVm.revokeDevice(device.deviceId) }
                }) { Text(stringResource(Lang.settings_wynime_account_revoke_login)) }
            },
        )
    }
    if (confirmDeletion) {
        account?.email?.takeIf { it.isNotBlank() }?.let { email ->
            DeleteWynimeAccountDialog(
                expectedEmail = email,
                busy = accountBusy,
                onDismiss = { confirmDeletion = false },
                onConfirm = { confirmation ->
                    confirmDeletion = false
                    scope.launch { accountVm.deleteAccount(confirmation) }
                },
            )
        }
    }
    // Entering the account page refreshes profile/binding state and the
    // device list, so renames, avatar changes, and unlinks or revocations
    // from other devices show up here.
    LaunchedEffect(account?.accountId) {
        accountVm.refreshAccountPage()
    }
    val selfInfo = state.selfInfo.selfInfo
    val isLoggedIn = state.selfInfo.isSessionValid == true

    Column(modifier) {
        AccountAvatar(
            state.selfInfo.avatarUrl,
            Modifier.padding(vertical = if (currentWindowAdaptiveInfo1().windowSizeClass.isHeightAtLeastExpanded) 36.dp else 24.dp),
        )

        Group({ Text(stringResource(Lang.settings_wynime_account_title)) }) {
            if (waiting) {
                TextItem(
                    title = { Text(stringResource(Lang.settings_wynime_account_waiting_authorization)) },
                    description = {
                        Text(stringResource(Lang.settings_wynime_account_waiting_authorization_description))
                    },
                    modifier = Modifier.testTag("wynime-waiting-authorization"),
                )
                TextItem(
                    title = { Text(stringResource(Lang.settings_wynime_account_cancel_authorization)) },
                    description = { Text(stringResource(Lang.settings_wynime_account_cancel_authorization_description)) },
                    onClick = { accountVm.cancelAuthorization() },
                    modifier = Modifier.testTag("wynime-cancel-authorization"),
                )
            }
            accountError?.let { error ->
                TextItem(
                    title = {
                        Text(
                            accountErrorTitle(error.kind),
                        )
                    },
                    description = {
                        Text(
                            if (error.retryable) {
                                error.message + stringResource(Lang.settings_wynime_account_error_tap_retry)
                            } else {
                                error.message
                            },
                        )
                    },
                    onClick = if (error.retryable && !accountBusy) {
                        { scope.launch { accountVm.retryLast() } }
                    } else {
                        null
                    },
                    modifier = Modifier.testTag("wynime-account-error"),
                )
            }
            if (hasLegacySession && account?.bangumiLinked != true) {
                TextItem(
                    title = { Text(stringResource(Lang.settings_wynime_account_legacy_detected)) },
                    description = {
                        Text(
                            if (account == null) {
                                stringResource(Lang.settings_wynime_account_legacy_description)
                            } else {
                                stringResource(Lang.settings_wynime_account_legacy_link_description)
                            },
                        )
                    },
                    modifier = Modifier.testTag("wynime-legacy-migration"),
                )
            }
            if (account == null) {
                TextItem(
                    title = { Text(stringResource(Lang.settings_wynime_account_google_login)) },
                    description = {
                        Text(
                            if (accountVm.googleConfigured) {
                                stringResource(Lang.settings_wynime_account_google_login_description)
                            } else {
                                stringResource(Lang.settings_wynime_account_google_not_configured)
                            },
                        )
                    },
                    onClick = if (accountVm.googleConfigured && !accountBusy) {
                        {
                            scope.launch {
                                accountVm.loginWithGoogle { url ->
                                    browserNavigator.openBrowser(context, url)
                                }
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.testTag("wynime-google-login"),
                )
            } else {
                TextItem(
                    title = { Text(account?.displayName ?: stringResource(Lang.settings_wynime_account_title)) },
                    description = { Text(account?.email ?: "") },
                    modifier = Modifier.testTag("wynime-account"),
                )
                TextItem(
                    title = { Text(if (account?.bangumiLinked == true) stringResource(Lang.settings_wynime_account_bangumi_linked) else stringResource(Lang.settings_wynime_account_bangumi_link)) },
                    description = {
                        Text(
                            if (account?.bangumiLinked == true) {
                                stringResource(Lang.settings_wynime_account_bangumi_linked_description)
                            } else {
                                stringResource(Lang.settings_wynime_account_bangumi_link_description)
                            },
                        )
                    },
                    onClick = if (accountBusy || account?.bangumiLinked == true) null else { {
                        scope.launch { accountVm.linkBangumi { url -> browserNavigator.openBrowser(context, url) } }
                    } },
                    modifier = Modifier.testTag("wynime-bangumi-link"),
                )
                for (device in devices) {
                    val lastUsed = formatDateTime(device.lastUsedAtMillis)
                    TextItem(
                        title = { Text(device.deviceName ?: stringResource(Lang.settings_wynime_account_unknown_device)) },
                        description = {
                            Text(
                                if (device.current) {
                                    stringResource(Lang.settings_wynime_account_device_current, lastUsed)
                                } else {
                                    stringResource(Lang.settings_wynime_account_device_last_used, lastUsed)
                                },
                            )
                        },
                        onClick = if (device.current || accountBusy) null else {
                            { revokeTarget = device }
                        },
                        modifier = Modifier.testTag("wynime-device-" + device.deviceId),
                    )
                }
                TextItem(
                    title = { Text(stringResource(Lang.settings_wynime_account_logout)) },
                    description = { Text(stringResource(Lang.settings_wynime_account_logout_description)) },
                    onClick = { confirmLogout = true },
                    modifier = Modifier.testTag("wynime-logout"),
                )
                account?.email?.takeIf { it.isNotBlank() }?.let {
                    TextItem(
                        title = { Text(stringResource(Lang.settings_wynime_account_delete)) },
                        description = { Text(stringResource(Lang.settings_wynime_account_delete_warning)) },
                        onClick = if (accountBusy) null else { { confirmDeletion = true } },
                        modifier = Modifier.testTag("wynime-delete-account"),
                    )
                }
            }
        }

        if (accountVm.googleConfigured) {
            if (account?.bangumiLinked == true) {
                Group({ Text("Bangumi") }) {
                    TextItem(
                        title = { Text(stringResource(Lang.settings_wynime_account_sync_collections_now)) },
                        description = { Text(syncMessage ?: stringResource(Lang.settings_wynime_account_sync_collections_description)) },
                        onClick = if (accountBusy) null else { { scope.launch { accountVm.syncCollections() } } },
                        modifier = Modifier.testTag("bangumi-tracking-sync-entry"),
                    )
                    TextItem(
                        title = { Text(stringResource(Lang.settings_wynime_account_sync_details)) },
                        description = { Text(stringResource(Lang.settings_wynime_account_sync_details_description)) },
                        onClick = onNavigateToBangumiSync,
                        modifier = Modifier.testTag("wynime-sync-details-entry"),
                    )
                    TextItem(
                        title = {
                            Text(
                                when (webSessionStatus?.status) {
                                    "active" -> stringResource(Lang.settings_wynime_account_web_session_active)
                                    "invalid" -> stringResource(Lang.settings_wynime_account_web_session_invalid)
                                    else -> stringResource(Lang.settings_wynime_account_web_session_none)
                                },
                            )
                        },
                        description = {
                            Text(
                                if (!accountVm.webLoginSupported) {
                                    stringResource(Lang.settings_wynime_account_web_session_unsupported)
                                } else if (webSessionStatus?.authorized == true) {
                                    stringResource(Lang.settings_wynime_account_web_session_active_description)
                                } else {
                                    stringResource(Lang.settings_wynime_account_web_session_none_description)
                                },
                            )
                        },
                        onClick = if (accountBusy || !accountVm.webLoginSupported) null else {
                            {
                                if (webSessionStatus?.authorized == true) {
                                    scope.launch { accountVm.revokeBangumiWebSession() }
                                } else {
                                    webSessionConsent = true
                                }
                            }
                        },
                        modifier = Modifier.testTag("wynime-bangumi-web-session"),
                    )
                    run {
                        val pendingJobs = removalJobs.filter {
                            it.status in listOf("queued", "running", "awaiting_auth", "failed")
                        }
                        if (pendingJobs.isNotEmpty()) {
                            TextItem(
                                title = { Text(stringResource(Lang.settings_wynime_account_pending_removals, pendingJobs.size)) },
                                description = {
                                    Text(
                                        stringResource(
                                            Lang.settings_wynime_account_pending_removals_summary,
                                            pendingJobs.count { it.status == "queued" || it.status == "running" },
                                            pendingJobs.count { it.status == "awaiting_auth" },
                                            pendingJobs.count { it.status == "failed" },
                                        ),
                                    )
                                },
                                onClick = { scope.launch { accountVm.refreshWebSessionAndJobs() } },
                                modifier = Modifier.testTag("wynime-removal-jobs-summary"),
                            )
                            for (job in pendingJobs.filter { it.status == "failed" || it.status == "awaiting_auth" }) {
                                TextItem(
                                    title = { Text(
                                        if (job.status == "failed") {
                                            stringResource(Lang.settings_wynime_account_removal_job_failed, job.subjectId)
                                        } else {
                                            stringResource(Lang.settings_wynime_account_removal_job_waiting, job.subjectId)
                                        },
                                    ) },
                                    description = {
                                        Text(
                                            job.lastError
                                                ?: if (job.status == "awaiting_auth") {
                                                    stringResource(Lang.settings_wynime_account_removal_job_authorize_first)
                                                } else {
                                                    stringResource(Lang.settings_wynime_account_removal_job_retry)
                                                },
                                        )
                                    },
                                    onClick = if (accountBusy) null else {
                                        {
                                            if (job.status == "awaiting_auth") {
                                                webSessionConsent = true
                                            } else {
                                                scope.launch { accountVm.retryRemovalJob(job.subjectId) }
                                            }
                                        }
                                    },
                                    modifier = Modifier.testTag("wynime-removal-job-" + job.subjectId),
                                )
                            }
                        }
                    }
                    TextItem(
                        title = { Text(stringResource(Lang.settings_wynime_account_bangumi_reauthorize)) },
                        description = { Text(stringResource(Lang.settings_wynime_account_bangumi_reauthorize_description)) },
                        onClick = if (accountBusy) null else { {
                            scope.launch { accountVm.linkBangumi { url -> browserNavigator.openBrowser(context, url) } }
                        } },
                        modifier = Modifier.testTag("wynime-bangumi-reauthorize"),
                    )
                    TextItem(
                        title = { Text(stringResource(Lang.settings_wynime_account_bangumi_unlink)) },
                        description = { Text(stringResource(Lang.settings_wynime_account_bangumi_unlink_description)) },
                        onClick = if (accountBusy) null else { { confirmUnlink = true } },
                        modifier = Modifier.testTag("wynime-bangumi-unlink"),
                    )
                }
            }
        } else Group({ Text("Bangumi") }) {
            TextItem(
                title = { Text(if (isLoggedIn) stringResource(Lang.settings_wynime_account_bangumi_account) else stringResource(Lang.settings_wynime_account_bangumi_login)) },
                description = {
                    Text(
                        state.selfInfo.loadError?.let { selfInfoLoadErrorText(it) }
                            ?: selfInfo?.bangumiUsername
                            ?: stringResource(Lang.settings_wynime_account_bangumi_login_description),
                    )
                },
                icon = { Image(Icons.Default.BangumiNext, contentDescription = "Bangumi") },
                onClick = if (isLoggedIn) null else { { onNavigateToOAuth(OAuthPlatform.BANGUMI) } },
                modifier = Modifier.testTag("bangumi-account"),
            )
            TextItem(
                title = { Text(stringResource(Lang.settings_account_tracking_sync_title)) },
                description = { Text(stringResource(Lang.settings_account_tracking_sync_description)) },
                onClick = onNavigateToBangumiSync,
                modifier = Modifier.testTag("bangumi-tracking-sync-entry"),
            )
            if (isLoggedIn) {
                TextItem(
                    title = { Text(stringResource(Lang.settings_wynime_account_bangumi_logout)) },
                    description = { Text(stringResource(Lang.settings_wynime_account_bangumi_logout_description)) },
                    onClick = {
                        asyncHandler.launch { vm.logout() }
                    },
                    modifier = Modifier.testTag("bangumi-logout"),
                )
            }
        }
        // 成熟模式同步設定只在成熟模式顯示，一般模式不出現。
        MatureSyncSettingsGroup()
    }
}

@Composable
internal fun AccountAvatar(url: String?, modifier: Modifier = Modifier) {
    HeroIcon(modifier) {
        AvatarImage(
            url = url,
            modifier = Modifier.fillMaxSize().clip(CircleShape).testTag("wynime-account-avatar"),
        )
    }
}

@Composable
private fun accountErrorTitle(kind: AccountErrorKind): String = when (kind) {
    AccountErrorKind.Network -> stringResource(Lang.settings_account_tracking_sync_network_error)
    AccountErrorKind.Denied -> stringResource(Lang.settings_wynime_account_error_denied)
    AccountErrorKind.Timeout -> stringResource(Lang.settings_wynime_account_error_timeout)
    AccountErrorKind.ServerNotConfigured -> stringResource(Lang.settings_wynime_account_error_server_not_configured)
    AccountErrorKind.Cancelled -> stringResource(Lang.settings_wynime_account_error_cancelled)
    AccountErrorKind.Server -> stringResource(Lang.settings_wynime_account_error_server)
    AccountErrorKind.Unknown -> stringResource(Lang.settings_wynime_account_error_operation_failed)
}
