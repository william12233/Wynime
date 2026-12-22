package com.wynime.app.ui.settings.account

import com.wynime.app.data.network.BangumiRemovalJobResponse
import com.wynime.app.data.network.BangumiWebSessionCookieInput
import com.wynime.app.data.network.BangumiWebSessionStatusResponse
import com.wynime.app.data.repository.subject.BangumiCollectionSyncCoordinator
import com.wynime.app.domain.mediasource.web.captcha.CaptchaBrowser
import com.wynime.app.domain.mediasource.web.captcha.CaptchaBrowserFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import com.wynime.app.domain.session.OAuthTicketPolling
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
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_wynime_account_google_not_configured
import com.wynime.app.ui.lang.settings_wynime_account_vm_authorization_denied
import com.wynime.app.ui.lang.settings_wynime_account_vm_cloud_sync_incomplete
import com.wynime.app.ui.lang.settings_wynime_account_vm_collections_synced
import com.wynime.app.ui.lang.settings_wynime_account_vm_link_incomplete
import com.wynime.app.ui.lang.settings_wynime_account_vm_login_first
import com.wynime.app.ui.lang.settings_wynime_account_vm_sync_pending
import com.wynime.app.ui.lang.settings_wynime_account_vm_sync_unfinished
import com.wynime.app.ui.lang.settings_wynime_account_vm_unlink_incomplete
import com.wynime.app.ui.lang.settings_wynime_account_vm_web_authorized
import com.wynime.app.ui.lang.settings_wynime_account_vm_web_login_not_detected
import com.wynime.app.ui.lang.settings_wynime_account_vm_web_revoked
import com.wynime.app.ui.lang.settings_wynime_account_vm_web_revoked_paused
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.jetbrains.compose.resources.getString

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
        _accountError.value = null
        retryAction = null
        val browser = browserFactory.create()
        _webLoginBrowser.value = browser
        browser.navigate(BANGUMI_WEB_LOGIN_URL)
    }

    fun cancelBangumiWebLogin() {
        _webLoginBrowser.value?.close()
        _webLoginBrowser.value = null
        _accountError.value = null
        retryAction = null
    }

    suspend fun finishBangumiWebLogin() {
        val browser = _webLoginBrowser.value ?: return
        runBusy(retry = { finishBangumiWebLogin() }) {
            val status = withTimeoutOrNull(30_000L) {
                val cookies = browser.collectCookies(
                    listOf("https://bgm.tv/", "https://bgm.tv/login"),
                ).filter { it.name.startsWith("chii_") && it.value.isNotBlank() }
                    .distinctBy { it.name }
                val webLoginNotDetected = getString(Lang.settings_wynime_account_vm_web_login_not_detected)
                if (cookies.isEmpty()) throw AccountFlowException(AccountErrorKind.Denied, webLoginNotDetected)
                accountManager.uploadBangumiWebSession(
                    cookies = cookies.map { BangumiWebSessionCookieInput(it.name, it.value) },
                    userAgent = browser.userAgent,
                    expiresAtMillis = cookies.mapNotNull { it.expiresEpochMillis }.minOrNull(),
                ) ?: throw AccountFlowException(AccountErrorKind.Denied, getString(Lang.settings_wynime_account_vm_login_first))
            } ?: throw AccountFlowException(AccountErrorKind.Timeout, "送出授權逾時，請檢查網路後重試。")
            if (!status.authorized) {
                throw AccountFlowException(AccountErrorKind.Denied, getString(Lang.settings_wynime_account_vm_web_login_not_detected))
            }
            _webSessionStatus.value = status
            cancelBangumiWebLogin()
            refreshWebSessionAndJobs()
            _syncMessage.value = getString(Lang.settings_wynime_account_vm_web_authorized)
        }
    }

    suspend fun revokeBangumiWebSession() {
        runBusy(retry = { revokeBangumiWebSession() }) {
            val paused = accountManager.revokeBangumiWebSession()
            refreshWebSessionAndJobs()
            _syncMessage.value = if (paused != null && paused > 0) {
                getString(Lang.settings_wynime_account_vm_web_revoked_paused, paused)
            } else {
                getString(Lang.settings_wynime_account_vm_web_revoked)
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
                !result.cloudSynced -> getString(Lang.settings_wynime_account_vm_cloud_sync_incomplete)
                result.completed -> getString(Lang.settings_wynime_account_vm_collections_synced)
                result.pendingCount > 0 -> getString(Lang.settings_wynime_account_vm_sync_pending, result.pendingCount)
                else -> getString(Lang.settings_wynime_account_vm_sync_unfinished)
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
                getString(Lang.settings_wynime_account_google_not_configured),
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
                    getString(Lang.settings_wynime_account_vm_login_first),
                )
            onOpenUrl(url)
            val linked = awaitAuthorization {
                accountManager.linkBangumiWithTicketPolling(
                    state = state,
                    codeVerifier = pkce.codeVerifier,
                    isCancelled = { cancelled },
                    wakeup = { bangumiCallbackWakeup(state) },
                ) ?: false
            }
            val linkIncomplete = getString(Lang.settings_wynime_account_vm_link_incomplete)
            check(linked) { linkIncomplete }
        }
    }

    suspend fun unlinkBangumi() {
        runBusy(retry = { unlinkBangumi() }) {
            val unlinkIncomplete = getString(Lang.settings_wynime_account_vm_unlink_incomplete)
            check(accountManager.unlinkBangumi() == false) { unlinkIncomplete }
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
                getString(Lang.settings_wynime_account_vm_authorization_denied),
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
                getString(Lang.settings_wynime_account_vm_authorization_denied),
            )
        }
        return true
    }

    private suspend fun <T : Any> awaitAuthorization(block: suspend () -> T): T {
        cancelled = false
        _waiting.value = true
        try {
            return withTimeoutOrNull(OAuthTicketPolling.DEFAULT_TIMEOUT_MILLIS) { block() }
                ?: throw AccountFlowException(AccountErrorKind.Timeout, "等待授權結果逾時，請重新開始授權。")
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
            retryAction = retry
            _accountError.value = classifyAccountError(e).copy(retryable = retry != null)
        } finally {
            _busy.value = false
        }
    }
}


private const val BANGUMI_WEB_LOGIN_URL = "https://bgm.tv/login"
