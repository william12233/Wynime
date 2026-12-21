package com.wynime.app.ui.settings.account

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import com.wynime.app.ui.foundation.LocalPlatform
import com.wynime.app.ui.foundation.getClipEntryText
import com.wynime.utils.platform.isDesktop
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wynime.app.domain.session.auth.OAuthPlatform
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
    val accountError by accountVm.error.collectAsStateWithLifecycle()
    val waiting by accountVm.waiting.collectAsStateWithLifecycle()
    val accountBusy by accountVm.busy.collectAsStateWithLifecycle()
    var confirmDeletion by remember(account?.accountId) { mutableStateOf(false) }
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
    LaunchedEffect(account?.accountId) {
        if (account != null) accountVm.refreshDevices()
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
                if (LocalPlatform.current.isDesktop()) {
                    val clipboard = LocalClipboard.current
                    TextItem(
                        title = { Text("貼上授權網址") },
                        description = {
                            Text(accountError ?: "授權後，即使網頁顯示錯誤，請複製網址列的完整網址，再點此貼上。請勿分享網址。")
                        },
                        onClick = {
                            scope.launch { accountVm.pasteAuthorization(clipboard.getClipEntryText()) }
                        },
                        modifier = Modifier.testTag("wynime-paste-authorization"),
                    )
                }
                TextItem(
                    title = { Text("取消授權") },
                    description = { Text("正在等待瀏覽器完成授權。") },
                    onClick = { accountVm.cancelAuthorization() },
                    modifier = Modifier.testTag("wynime-cancel-authorization"),
                )
            }
            if (account == null) {
                TextItem(
                    title = { Text("使用 Google 登入") },
                    description = {
                        Text(
                            accountError
                                ?: if (accountVm.googleConfigured) {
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
                    description = { Text(accountError ?: account?.email ?: "") },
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
                    TextItem(
                        title = { Text(device.deviceName ?: device.deviceId) },
                        description = {
                            Text(if (device.current) "目前裝置" else "點按撤銷此裝置的登入。")
                        },
                        onClick = if (device.current) null else {
                            { scope.launch { accountVm.revokeDevice(device.deviceId) } }
                        },
                        modifier = Modifier.testTag("wynime-device-" + device.deviceId),
                    )
                }
                TextItem(
                    title = { Text("登出 Wynime 帳號") },
                    description = { Text("清除此裝置的 Wynime 帳號 session。") },
                    onClick = { scope.launch { accountVm.logout() } },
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
                        onClick = if (accountBusy) null else { { scope.launch { accountVm.unlinkBangumi() } } },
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
