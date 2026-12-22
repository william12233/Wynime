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
            title = { Text("登出 Wynime 帳號？") },
            text = {
                Text(
                    "將清除此裝置的 Wynime session、legacy Bangumi session、本機收藏狀態、" +
                        "播放歷史、搜尋紀錄與未同步的變更。雲端資料保留，重新登入同一帳號可同步回來。",
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    scope.launch { accountVm.logout() }
                }) { Text("登出並清除本機資料") }
            },
        )
    }
    if (confirmUnlink) {
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text("解除綁定 Bangumi？") },
            text = {
                Text(
                    "Wynime 帳號的收藏與進度保留；尚未同步到 Bangumi 的變更將被隔離，" +
                        "不會推向之後改綁的 Bangumi 帳號，可在同步詳情確認後重送或捨棄。" +
                        "伺服器保存的 Bangumi 網頁授權也會失效。",
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmUnlink = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnlink = false
                    scope.launch { accountVm.unlinkBangumi() }
                }) { Text("解除綁定") }
            },
        )
    }
    if (webSessionConsent) {
        AlertDialog(
            onDismissRequest = { webSessionConsent = false },
            title = { Text("授權 Bangumi 網頁登入？") },
            text = {
                Text(
                    "用途：Bangumi 公開 API 無法刪除收藏。授權後，Wynime 伺服器會加密保存" +
                        "你的 Bangumi 網頁登入 cookie（chii_*），在你取消收藏時代替你到 bgm.tv 真正刪除。\n\n" +
                        "風險：持有此 cookie 的人可冒用你的 Bangumi 網頁登入。伺服器以加密方式保存、" +
                        "不提供讀回，你可隨時在本頁撤銷並銷毀；解除綁定或刪除帳號也會清除。" +
                        "不授權也可以用，只是取消收藏不會同步刪除 Bangumi 端。",
                )
            },
            dismissButton = {
                TextButton(onClick = { webSessionConsent = false }) { Text("不授權") }
            },
            confirmButton = {
                TextButton(onClick = {
                    webSessionConsent = false
                    scope.launch { accountVm.startBangumiWebLogin() }
                }) { Text("同意並登入") }
            },
        )
    }
    webLoginBrowser?.let { browser ->
        Dialog(
            onDismissRequest = { accountVm.cancelBangumiWebLogin() },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { accountVm.cancelBangumiWebLogin() }) { Text("取消") }
                    Text(
                        "登入 Bangumi 後按「完成授權」",
                        modifier = Modifier.weight(1f).padding(top = 12.dp),
                    )
                    Button(
                        onClick = { scope.launch { accountVm.finishBangumiWebLogin() } },
                        enabled = !accountBusy,
                    ) { Text("完成授權") }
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
            title = { Text("撤銷此裝置的登入？") },
            text = {
                Text(
                    "裝置：${device.deviceName ?: "未知裝置"}\n" +
                        "最後使用：${formatDateTime(device.lastUsedAtMillis)}\n\n" +
                        "撤銷後，該裝置需要重新登入 Wynime 帳號。",
                )
            },
            dismissButton = {
                TextButton(onClick = { revokeTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    revokeTarget = null
                    scope.launch { accountVm.revokeDevice(device.deviceId) }
                }) { Text("撤銷登入") }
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

        Group({ Text("Wynime 帳號") }) {
            if (waiting) {
                TextItem(
                    title = { Text("等待瀏覽器授權") },
                    description = {
                        Text("請在瀏覽器完成授權，完成後會自動回到 Wynime，不需要複製或貼上網址。")
                    },
                    modifier = Modifier.testTag("wynime-waiting-authorization"),
                )
                TextItem(
                    title = { Text("取消授權") },
                    description = { Text("取消這次授權，可重新嘗試。") },
                    onClick = { accountVm.cancelAuthorization() },
                    modifier = Modifier.testTag("wynime-cancel-authorization"),
                )
            }
            accountError?.let { error ->
                TextItem(
                    title = {
                        Text(
                            when (error.kind) {
                                AccountErrorKind.Network -> "網路錯誤"
                                AccountErrorKind.Denied -> "授權被拒絕"
                                AccountErrorKind.Timeout -> "授權逾時"
                                AccountErrorKind.ServerNotConfigured -> "伺服器未設定"
                                AccountErrorKind.Cancelled -> "已取消"
                                AccountErrorKind.Server -> "伺服器錯誤"
                                AccountErrorKind.Unknown -> "操作失敗"
                            },
                        )
                    },
                    description = {
                        Text(
                            if (error.retryable) {
                                error.message + "點按重試。"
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
                    title = { Text("偵測到舊版 Bangumi 登入") },
                    description = {
                        Text(
                            if (account == null) {
                                "舊版登入方式將逐步停用。請先使用 Google 登入 Wynime 帳號，" +
                                    "再綁定同一個 Bangumi 帳號，收藏與進度會接續同步。"
                            } else {
                                "請綁定同一個 Bangumi 帳號，舊版登入的收藏與進度會接續同步到 Wynime 帳號。"
                            },
                        )
                    },
                    modifier = Modifier.testTag("wynime-legacy-migration"),
                )
            }
            if (account == null) {
                TextItem(
                    title = { Text("使用 Google 登入") },
                    description = {
                        Text(
                            if (accountVm.googleConfigured) {
                                "登入後可在不同裝置同步收藏、歷史與播放進度。"
                            } else {
                                "Google 登入尚未設定完成。"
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
                    title = { Text(account?.displayName ?: "Wynime 帳號") },
                    description = { Text(account?.email ?: "") },
                    modifier = Modifier.testTag("wynime-account"),
                )
                TextItem(
                    title = { Text(if (account?.bangumiLinked == true) "已綁定 Bangumi" else "綁定 Bangumi") },
                    description = {
                        Text(
                            if (account?.bangumiLinked == true) {
                                "已連結到目前的 Wynime 帳號。"
                            } else {
                                "選擇性綁定，可匯入 Bangumi 收藏。"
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
                        title = { Text(device.deviceName ?: "未知裝置") },
                        description = {
                            Text(
                                if (device.current) {
                                    "目前裝置 · 最後使用 $lastUsed"
                                } else {
                                    "最後使用 $lastUsed · 點按撤銷此裝置的登入"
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
                    title = { Text("登出 Wynime 帳號") },
                    description = { Text("清除此裝置的 session 與本機帳號資料；雲端資料保留。") },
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
                        title = { Text("立即同步收藏") },
                        description = { Text(syncMessage ?: "透過 Wynime 同步收藏，並重試未完成的變更。") },
                        onClick = if (accountBusy) null else { { scope.launch { accountVm.syncCollections() } } },
                        modifier = Modifier.testTag("bangumi-tracking-sync-entry"),
                    )
                    TextItem(
                        title = { Text("同步詳情") },
                        description = { Text("同步狀態、上次同步時間、待傳與隔離佇列。") },
                        onClick = onNavigateToBangumiSync,
                        modifier = Modifier.testTag("wynime-sync-details-entry"),
                    )
                    TextItem(
                        title = {
                            Text(
                                when (webSessionStatus?.status) {
                                    "active" -> "Bangumi 網頁授權：已授權"
                                    "invalid" -> "Bangumi 網頁授權：已失效，請重新登入"
                                    else -> "Bangumi 網頁授權：未授權"
                                },
                            )
                        },
                        description = {
                            Text(
                                if (!accountVm.webLoginSupported) {
                                    "此平台不支援 app 內網頁登入，取消收藏不會自動真刪 Bangumi 端。"
                                } else if (webSessionStatus?.authorized == true) {
                                    "取消收藏會自動在 Bangumi 真刪。點按可撤銷並銷毀授權。"
                                } else {
                                    "授權後取消收藏會自動在 Bangumi 真刪，不需跳瀏覽器手刪。"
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
                                title = { Text("待刪收藏 ${pendingJobs.size} 筆") },
                                description = {
                                    Text(
                                        "等待中 ${pendingJobs.count { it.status == "queued" || it.status == "running" }} · " +
                                            "需重新授權 ${pendingJobs.count { it.status == "awaiting_auth" }} · " +
                                            "失敗 ${pendingJobs.count { it.status == "failed" }}",
                                    )
                                },
                                onClick = { scope.launch { accountVm.refreshWebSessionAndJobs() } },
                                modifier = Modifier.testTag("wynime-removal-jobs-summary"),
                            )
                            for (job in pendingJobs.filter { it.status == "failed" || it.status == "awaiting_auth" }) {
                                TextItem(
                                    title = { Text("條目 ${job.subjectId} 刪除${if (job.status == "failed") "失敗" else "等待授權"}") },
                                    description = {
                                        Text(
                                            job.lastError
                                                ?: if (job.status == "awaiting_auth") {
                                                    "請先完成 Bangumi 網頁授權，待刪會自動繼續。"
                                                } else {
                                                    "點按重試刪除。"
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
                        title = { Text("重新授權 Bangumi") },
                        description = { Text("僅在授權失效時使用。Wynime 帳號會保持登入。") },
                        onClick = if (accountBusy) null else { {
                            scope.launch { accountVm.linkBangumi { url -> browserNavigator.openBrowser(context, url) } }
                        } },
                        modifier = Modifier.testTag("wynime-bangumi-reauthorize"),
                    )
                    TextItem(
                        title = { Text("解除綁定 Bangumi") },
                        description = { Text("保留 Wynime 帳號的收藏與進度。") },
                        onClick = if (accountBusy) null else { { confirmUnlink = true } },
                        modifier = Modifier.testTag("wynime-bangumi-unlink"),
                    )
                }
            }
        } else Group({ Text("Bangumi") }) {
            TextItem(
                title = { Text(if (isLoggedIn) "Bangumi 帳號" else "登入 Bangumi") },
                description = {
                    Text(
                        state.selfInfo.loadError?.let { selfInfoLoadErrorText(it) }
                            ?: selfInfo?.bangumiUsername
                            ?: "使用 Bangumi 帳號登入以同步收藏與播放進度。",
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
                    title = { Text("登出") },
                    description = { Text("清除此裝置的 Bangumi session。") },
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
