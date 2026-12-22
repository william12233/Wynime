package com.wynime.app.ui.settings.account

import com.wynime.app.data.network.BangumiRemovalJobResponse
import com.wynime.app.data.network.BangumiWebSessionCookieInput
import com.wynime.app.data.network.BangumiWebSessionStatusResponse
import com.wynime.app.data.repository.subject.BangumiCollectionSyncCoordinator
import com.wynime.app.domain.mediasource.web.captcha.CaptchaBrowser
import com.wynime.app.domain.mediasource.web.captcha.CaptchaBrowserFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.wynime.app.domain.session.AccountSessionManager
import com.wynime.app.domain.session.GoogleAccountConfig
import com.wynime.app.domain.session.auth.OAuthCallbackRegistry
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.domain.session.AccountDeviceInfo
import com.wynime.utils.platform.Uuid
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class WynimeAccountViewModel : AbstractViewModel(), KoinComponent {
    private val accountManager: AccountSessionManager by inject()

    val account = accountManager.account
    private val collectionSync: BangumiCollectionSyncCoordinator by inject()
    private val browserFactory: CaptchaBrowserFactory by inject()

    private val _webSessionStatus = MutableStateFlow<BangumiWebSessionStatusResponse?>(null)
    val webSessionStatus = _webSessionStatus.asStateFlow()
    private val _removalJobs = MutableStateFlow<List<BangumiRemovalJobResponse>>(emptyList())
    val removalJobs = _removalJobs.asStateFlow()
    private val _webLoginBrowser = MutableStateFlow<CaptchaBrowser?>(null)
    val webLoginBrowser = _webLoginBrowser.asStateFlow()
    val webLoginSupported: Boolean get() = browserFactory.isSupported

    suspend fun refreshWebSessionAndJobs() {
        runCatching { accountManager.bangumiWebSessionStatus() }
            .onSuccess { _webSessionStatus.value = it }
        runCatching { accountManager.bangumiRemovalJobs() }
            .onSuccess { _removalJobs.value = it }
    }

    /** 開啟 app 內 WebView/CEF 登入 bgm.tv；登入完成後由使用者按「完成授權」擷取 cookie。 */
    suspend fun startBangumiWebLogin() {
        if (_webLoginBrowser.value != null) return
        val browser = browserFactory.create()
        _webLoginBrowser.value = browser
        browser.navigate(BANGUMI_WEB_LOGIN_URL)
    }

    fun cancelBangumiWebLogin() {
        _webLoginBrowser.value?.close()
        _webLoginBrowser.value = null
    }

    suspend fun finishBangumiWebLogin() {
        val browser = _webLoginBrowser.value ?: return
        runBusy {
            val cookies = browser.collectCookies(
                listOf("https://bgm.tv/", "https://bgm.tv/login"),
            ).filter { it.name.startsWith("chii_") && it.value.isNotBlank() }
                .distinctBy { it.name }
            check(cookies.isNotEmpty()) {
                "尚未偵測到 Bangumi 登入狀態，請先在網頁完成登入再按完成授權。"
            }
            val status = accountManager.uploadBangumiWebSession(
                cookies = cookies.map { BangumiWebSessionCookieInput(it.name, it.value) },
                userAgent = browser.userAgent,
                expiresAtMillis = cookies.mapNotNull { it.expiresEpochMillis }.minOrNull(),
            )
            _webSessionStatus.value = status
            cancelBangumiWebLogin()
            refreshWebSessionAndJobs()
            _syncMessage.value = "Bangumi 網頁授權完成，取消收藏將自動在 Bangumi 真刪。"
        }
    }

    suspend fun revokeBangumiWebSession() {
        runBusy {
            val paused = accountManager.revokeBangumiWebSession()
            refreshWebSessionAndJobs()
            _syncMessage.value = if (paused != null && paused > 0) {
                "已撤銷並銷毀網頁授權，$paused 筆待刪已暫停。"
            } else {
                "已撤銷並銷毀網頁授權。"
            }
        }
    }

    suspend fun retryRemovalJob(subjectId: Int) {
        runBusy {
            accountManager.retryBangumiRemovalJob(subjectId)
            refreshWebSessionAndJobs()
        }
    }

    suspend fun cancelRemovalJob(subjectId: Int) {
        runBusy {
            accountManager.cancelBangumiRemovalJob(subjectId)
            refreshWebSessionAndJobs()
        }
    }
    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage = _syncMessage.asStateFlow()

    suspend fun syncCollections() {
        runBusy {
            val result = collectionSync.syncNow(reconcile = true)
            _syncMessage.value = when {
                !result.cloudSynced -> "雲端同步未完成，請檢查網路後重試。"
                result.completed -> "Wynime 與 Bangumi 收藏已同步。"
                result.pendingCount > 0 -> "已寫入 Wynime，仍有 ${result.pendingCount} 筆等待同步至 Bangumi。"
                else -> "已寫入 Wynime，Bangumi 同步尚未完成，請重試或檢查授權。"
            }
        }
    }

    private val _devices = MutableStateFlow<List<AccountDeviceInfo>>(emptyList())
    val devices: StateFlow<List<AccountDeviceInfo>> = _devices.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _waiting = MutableStateFlow(false)
    val waiting = _waiting.asStateFlow()
    private var cancelled = false
    private var pendingState: String? = null
    private var pastedCallback: OAuthCallbackRegistry.Callback? = null

    fun pasteAuthorization(url: String?) {
        val state = pendingState ?: return
        if (cancelled || pastedCallback != null) return
        pastedCallback = GoogleAccountConfig.parseBrowserCallback(url.orEmpty(), state)
        _error.value = if (pastedCallback == null) "網址無效，請複製這次授權後的完整網址。" else null
    }

    fun cancelAuthorization() {
        if (_waiting.value) cancelled = true
    }

    val googleConfigured: Boolean get() = GoogleAccountConfig.isConfigured

    suspend fun loginWithGoogle(onOpenUrl: suspend (String) -> Unit) {
        if (!googleConfigured) {
            _error.value = "Google 登入尚未設定完成。"
            return
        }
        runBusy {
            val state = Uuid.randomString()
            onOpenUrl(GoogleAccountConfig.authorizeUrl(state))
            val callback = awaitCallback(state)
            val code = callback.ticket ?: error(callback.error ?: "Google 登入已取消。")
            accountManager.loginWithGoogleAuthorizationCode(code, GoogleAccountConfig.redirectUri)
            refreshDevices()
        }
    }

    suspend fun linkBangumi(onOpenUrl: suspend (String) -> Unit) {
        runBusy {
            val state = Uuid.randomString()
            val url = accountManager.startBangumiLink(state)
                ?: error("請先登入 Wynime 帳號。")
            onOpenUrl(url)
            val callback = awaitCallback(state)
            val ticket = callback.ticket ?: error(callback.error ?: "Bangumi 綁定已取消。")
            check(accountManager.completeBangumiLink(ticket) == true) { "綁定未完成，請重新登入。" }
        }
    }

    suspend fun unlinkBangumi() {
        runBusy { check(accountManager.unlinkBangumi() == false) { "解除綁定未完成，請重試。" } }
    }

    suspend fun refreshDevices() {
        runCatching { accountManager.listDevices() }
            .onSuccess { _devices.value = it }
    }

    suspend fun revokeDevice(deviceId: String) {
        runBusy {
            accountManager.revokeDevice(deviceId)
            refreshDevices()
        }
    }

    suspend fun logout() {
        runBusy {
            accountManager.logout()
            _devices.value = emptyList()
        }
    }

    suspend fun deleteAccount(emailConfirmation: String) {
        runBusy {
            accountManager.deleteAccount(emailConfirmation)
            _devices.value = emptyList()
        }
    }

    private suspend fun awaitCallback(state: String): OAuthCallbackRegistry.Callback {
        cancelled = false
        pendingState = state
        _waiting.value = true
        try {
            val deadline = Clock.System.now() + 5.minutes
            while (Clock.System.now() < deadline) {
                check(!cancelled) { "已取消授權，可重新嘗試。" }
                (pastedCallback ?: OAuthCallbackRegistry.take(state))?.let {
                    check(it.error == null) { "授權未完成，請重試。" }
                    return it
                }
                delay(250)
            }
            error("等待授權結果逾時，請重試。")
        } finally {
            pendingState = null
            pastedCallback = null
            _waiting.value = false
        }
    }

    private suspend fun runBusy(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _error.value = null
        _syncMessage.value = null
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            _error.value = if (e is IllegalStateException) e.message else "操作失敗，請稍後再試。"
        } finally {
            _busy.value = false
        }
    }
}


private const val BANGUMI_WEB_LOGIN_URL = "https://bgm.tv/login"
