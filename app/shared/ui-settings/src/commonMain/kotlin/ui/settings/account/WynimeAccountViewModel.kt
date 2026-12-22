package com.wynime.app.ui.settings.account

import com.wynime.app.data.network.BangumiRemovalJobResponse
import com.wynime.app.data.network.BangumiWebSessionCookieInput
import com.wynime.app.data.network.BangumiWebSessionStatusResponse
import com.wynime.app.data.repository.subject.BangumiCollectionSyncCoordinator
import com.wynime.app.domain.mediasource.web.captcha.CaptchaBrowser
import com.wynime.app.domain.mediasource.web.captcha.CaptchaBrowserFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import com.wynime.app.domain.session.AccountError
import com.wynime.app.domain.session.AccountErrorKind
import com.wynime.app.domain.session.AccountFlowException
import com.wynime.app.domain.session.AccountSessionManager
import com.wynime.app.domain.session.GoogleAccountConfig
import com.wynime.app.domain.session.Pkce
import com.wynime.app.domain.session.classifyAccountError
import com.wynime.app.domain.session.auth.OAuthCallbackRegistry
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.domain.session.AccountDeviceInfo
import com.wynime.utils.platform.Uuid
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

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
        runBusy(retry = { finishBangumiWebLogin() }) {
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
        runBusy(retry = { revokeBangumiWebSession() }) {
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
        runBusy(retry = { retryRemovalJob(subjectId) }) {
            accountManager.retryBangumiRemovalJob(subjectId)
            refreshWebSessionAndJobs()
        }
    }

    suspend fun cancelRemovalJob(subjectId: Int) {
        runBusy(retry = { cancelRemovalJob(subjectId) }) {
            accountManager.cancelBangumiRemovalJob(subjectId)
            refreshWebSessionAndJobs()
        }
    }
    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage = _syncMessage.asStateFlow()

    suspend fun syncCollections() {
        runBusy(retry = { syncCollections() }) {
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

    private val _accountError = MutableStateFlow<AccountError?>(null)
    val accountError: StateFlow<AccountError?> = _accountError.asStateFlow()

    private val _hasLegacySession = MutableStateFlow(false)
    val hasLegacySession: StateFlow<Boolean> = _hasLegacySession.asStateFlow()

    private val _waiting = MutableStateFlow(false)
    val waiting = _waiting.asStateFlow()
    private var cancelled = false
    private var retryAction: (suspend () -> Unit)? = null
    private var refreshing = false

    fun cancelAuthorization() {
        if (_waiting.value) cancelled = true
    }

    val googleConfigured: Boolean get() = GoogleAccountConfig.isConfigured

    /** Re-runs the last failed account operation, when it is retryable. */
    suspend fun retryLast() {
        val action = retryAction ?: return
        if (_accountError.value?.retryable != true) return
        action()
    }

    suspend fun loginWithGoogle(onOpenUrl: suspend (String) -> Unit) {
        if (!googleConfigured) {
            _accountError.value = AccountError(
                AccountErrorKind.ServerNotConfigured,
                "Google 登入尚未設定完成。",
            )
            retryAction = null
            return
        }
        runBusy(retry = { loginWithGoogle(onOpenUrl) }) {
            val state = Uuid.randomString()
            val pkce = Pkce.generate()
            onOpenUrl(GoogleAccountConfig.authorizeUrl(state, pkce.codeChallenge))
            awaitAuthorization {
                accountManager.loginWithGoogleTicket(
                    state = state,
                    codeVerifier = pkce.codeVerifier,
                    isCancelled = { cancelled },
                    wakeup = { googleCallbackWakeup(state) },
                )
            }
            refreshAccountPage()
        }
    }

    suspend fun linkBangumi(onOpenUrl: suspend (String) -> Unit) {
        runBusy(retry = { linkBangumi(onOpenUrl) }) {
            val state = Uuid.randomString()
            val pkce = Pkce.generate()
            val url = accountManager.startBangumiLink(state, pkce.codeChallenge)
                ?: throw AccountFlowException(
                    AccountErrorKind.Denied,
                    "請先登入 Wynime 帳號。",
                )
            onOpenUrl(url)
            val linked = awaitAuthorization {
                accountManager.linkBangumiWithTicketPolling(
                    state = state,
                    codeVerifier = pkce.codeVerifier,
                    isCancelled = { cancelled },
                    wakeup = { bangumiCallbackWakeup(state) },
                )
            }
            check(linked == true) { "綁定未完成，請重新登入。" }
        }
    }

    suspend fun unlinkBangumi() {
        runBusy(retry = { unlinkBangumi() }) {
            check(accountManager.unlinkBangumi() == false) { "解除綁定未完成，請重試。" }
        }
    }

    /**
     * Refreshes profile, binding state, device list, and legacy-session
     * presence for the account settings page. Failures stay visible in
     * [accountError] with a retry action; stale data remains on screen.
     */
    suspend fun refreshAccountPage() {
        if (refreshing) return
        refreshing = true
        try {
            _hasLegacySession.value = accountManager.hasLegacySession()
            if (accountManager.account.first() == null) {
                _devices.value = emptyList()
                if (!_busy.value) {
                    _accountError.value = null
                    retryAction = null
                }
                return
            }
            accountManager.refreshProfile()
            _devices.value = accountManager.listDevices()
            if (!_busy.value) {
                _accountError.value = null
                retryAction = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _accountError.value = classifyAccountError(e)
            retryAction = { refreshAccountPage() }
        } finally {
            refreshing = false
        }
    }

    suspend fun revokeDevice(deviceId: String) {
        runBusy(retry = { revokeDevice(deviceId) }) {
            accountManager.revokeDevice(deviceId)
            refreshAccountPage()
        }
    }

    suspend fun logout() {
        runBusy(retry = { logout() }) {
            accountManager.logout()
            _devices.value = emptyList()
            _hasLegacySession.value = accountManager.hasLegacySession()
        }
    }

    suspend fun deleteAccount(emailConfirmation: String) {
        runBusy(retry = { deleteAccount(emailConfirmation) }) {
            accountManager.deleteAccount(emailConfirmation)
            _devices.value = emptyList()
            _hasLegacySession.value = accountManager.hasLegacySession()
        }
    }

    /**
     * Android App Link delivery for the Google flow carries the
     * authorization code; forwarding it to the broker lets polling collect
     * the ticket. Other platforms simply keep polling.
     */
    private suspend fun googleCallbackWakeup(state: String): Boolean {
        val callback = OAuthCallbackRegistry.take(state) ?: return false
        callback.error?.let {
            throw AccountFlowException(
                AccountErrorKind.Denied,
                "授權被拒絕或已取消，請重新嘗試並完成授權。",
            )
        }
        callback.ticket?.let { code ->
            accountManager.forwardGoogleAuthorizationCode(state, code)
        }
        return true
    }

    /** The binding callback only wakes polling; the ticket comes from the broker. */
    private suspend fun bangumiCallbackWakeup(state: String): Boolean {
        val callback = OAuthCallbackRegistry.take(state) ?: return false
        callback.error?.let {
            throw AccountFlowException(
                AccountErrorKind.Denied,
                "授權被拒絕或已取消，請重新嘗試並完成授權。",
            )
        }
        return true
    }

    private suspend fun <T> awaitAuthorization(block: suspend () -> T): T {
        cancelled = false
        _waiting.value = true
        try {
            return block()
        } finally {
            _waiting.value = false
        }
    }

    private suspend fun runBusy(
        retry: (suspend () -> Unit)? = null,
        block: suspend () -> Unit,
    ) {
        if (_busy.value) return
        _busy.value = true
        _accountError.value = null
        _syncMessage.value = null
        try {
            block()
            // A refresh inside the block may have left a visible error
            // with its own retry action; keep that pair intact.
            if (_accountError.value == null) retryAction = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _accountError.value = classifyAccountError(e)
            retryAction = retry
        } finally {
            _busy.value = false
        }
    }
}


private const val BANGUMI_WEB_LOGIN_URL = "https://bgm.tv/login"
