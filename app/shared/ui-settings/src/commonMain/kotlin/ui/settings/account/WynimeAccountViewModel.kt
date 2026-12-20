package com.wynime.app.ui.settings.account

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

    private val _devices = MutableStateFlow<List<AccountDeviceInfo>>(emptyList())
    val devices: StateFlow<List<AccountDeviceInfo>> = _devices.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _waiting = MutableStateFlow(false)
    val waiting = _waiting.asStateFlow()
    private var cancelled = false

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
        _waiting.value = true
        try {
            val deadline = Clock.System.now() + 5.minutes
            while (Clock.System.now() < deadline) {
                check(!cancelled) { "已取消授權，可重新嘗試。" }
                OAuthCallbackRegistry.take(state)?.let {
                    check(it.error == null) { "授權未完成，請重試。" }
                    return it
                }
                delay(250)
            }
            error("等待授權結果逾時，請重試。")
        } finally {
            _waiting.value = false
        }
    }

    private suspend fun runBusy(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _error.value = null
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
