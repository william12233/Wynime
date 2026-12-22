package com.wynime.app.domain.session

import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.wynime.app.data.network.BangumiRemovalJobResponse
import com.wynime.app.data.network.BangumiWebSessionCookieInput
import com.wynime.app.data.network.BangumiWebSessionStatusResponse
import com.wynime.app.data.network.BangumiWebSessionUploadRequest
import com.wynime.app.data.network.WynimeApiException
import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.data.repository.user.TokenSave
import com.wynime.cloud.models.AccountProfile
import com.wynime.cloud.models.AccountSession
import com.wynime.cloud.models.GoogleLoginRequest
import com.wynime.utils.platform.Uuid
import kotlin.time.Clock

/**
 * Wynime account session backed by Google sign-in.
 *
 * The refresh token is long-lived and rotates on every refresh; the account
 * survives app updates and long disuse as long as the refresh token is used
 * within its lifetime. Bangumi binding is separate state on the account.
 */
class AccountSessionManager(
    private val tokenRepository: TokenRepository,
    private val cloudClient: WynimeCloudClient,
    private val clock: Clock = Clock.System,
    private val onClearLocalAccountData: suspend (accountId: String?) -> Unit = {},
) {
    val account: Flow<TokenSave.AccountSave?> = tokenRepository.accountSave

    private val refreshMutex = Mutex()

    suspend fun loginWithGoogleIdToken(idToken: String): TokenSave.AccountSave {
        val deviceId = currentDeviceId()
        val session = cloudClient.loginWithGoogle(
            GoogleLoginRequest(
                deviceId = deviceId,
                idToken = idToken,
                deviceName = deviceName(),
            ),
        )
        return saveSession(session, deviceId)
    }

    /**
     * Collects a Google sign-in started in the browser: polls the broker
     * result for [state] and exchanges the ticket with [codeVerifier]
     * (PKCE) once authorization completes.
     */
    suspend fun loginWithGoogleTicket(
        state: String,
        codeVerifier: String,
        isCancelled: () -> Boolean = { false },
        wakeup: suspend () -> Boolean = { false },
        timeoutMillis: Long = OAuthTicketPolling.DEFAULT_TIMEOUT_MILLIS,
        intervalMillis: Long = OAuthTicketPolling.DEFAULT_INTERVAL_MILLIS,
    ): TokenSave.AccountSave {
        val deviceId = currentDeviceId()
        val session = OAuthTicketPolling.awaitResult(
            timeoutMillis = timeoutMillis,
            intervalMillis = intervalMillis,
            isCancelled = isCancelled,
            wakeup = wakeup,
        ) {
            val result = cloudClient.pollGoogleOAuthResult(state)
            when (result.status) {
                "complete" -> try {
                    cloudClient.exchangeGoogleTicket(state, deviceId, deviceName(), codeVerifier)
                } catch (e: WynimeApiException) {
                    // The ticket can lag the result status by a moment.
                    if (e.status == 425) null else throw e
                }
                "error" -> throw AccountFlowException(
                    accountErrorForHttp(400, result.error ?: "oauth_failed"),
                )
                "pending" -> null
                else -> throw AccountFlowException(AccountErrorKind.Server, "登入服務回應異常，請重新嘗試。")
            }
        }
        return saveSession(session, deviceId)
    }

    /**
     * Forwards a Google authorization code that reached the app through
     * App Link interception to the broker so polling can collect the
     * ticket. Transport failures end the current attempt.
     */
    suspend fun forwardGoogleAuthorizationCode(state: String, code: String) {
        cloudClient.forwardGoogleAuthorizationCode(state, code)
    }

    private suspend fun saveSession(
        session: AccountSession,
        deviceId: String,
    ): TokenSave.AccountSave {
        val save = TokenSave.AccountSave(
            accountId = session.accountId,
            email = session.email,
            displayName = session.displayName,
            avatarUrl = session.avatarUrl,
            accessToken = session.accessToken,
            accessExpiresAtMillis = session.accessExpiresAtMillis,
            refreshToken = session.refreshToken,
            refreshExpiresAtMillis = session.refreshExpiresAtMillis,
            deviceId = deviceId,
            bangumiLinked = session.bangumiLinked,
        )
        tokenRepository.setAccountSave(save)
        return save
    }

    /** Whether a legacy Bangumi-only session is still stored on this device. */
    suspend fun hasLegacySession(): Boolean =
        tokenRepository.getTokenSaveSnapshot().refreshToken != null

    suspend fun syncToken(): String? {
        val snapshot = tokenRepository.getTokenSaveSnapshot()
        if (snapshot.account == null) return snapshot.refreshToken?.takeUnless { snapshot.usesWynimeAccount }
        return validAccessToken()
    }

    /**
     * Returns a valid access token, refreshing first when it is expired or
     * close to expiry. Returns null when there is no account session or the
     * refresh token has expired; network failures propagate so the caller can
     * keep the local session and retry later.
     */
    suspend fun validAccessToken(): String? = refreshMutex.withLock {
        val save = tokenRepository.accountSave.first() ?: return null
        val now = clock.now().toEpochMilliseconds()
        if (save.accessExpiresAtMillis > now + ACCESS_REFRESH_MARGIN_MS) {
            return save.accessToken
        }
        if (save.refreshExpiresAtMillis <= now) {
            tokenRepository.clearAccountIfCurrent(save.refreshToken)
            return null
        }
        val tokens = try {
            cloudClient.refreshAccountSession(save.refreshToken)
        } catch (e: ClientRequestException) {
            if (e.response.status != HttpStatusCode.Unauthorized) throw e
            tokenRepository.clearAccountIfCurrent(save.refreshToken)
            return null
        }
        tokenRepository.updateAccountSave {
            check(it.accountId == save.accountId && it.refreshToken == save.refreshToken) { "帳號已變更，請重試。" }
            it.copy(
                accessToken = tokens.accessToken,
                accessExpiresAtMillis = tokens.accessExpiresAtMillis,
                refreshToken = tokens.refreshToken,
                refreshExpiresAtMillis = tokens.refreshExpiresAtMillis,
            )
        }
        tokens.accessToken
    }

    /** Refreshes the stored profile snapshot from the server. */
    suspend fun refreshProfile(): AccountProfile? {
        val token = validAccessToken() ?: return null
        val profile = cloudClient.getAccount(token)
        tokenRepository.updateAccountSave {
            if (it.accountId != profile.accountId) return@updateAccountSave it
            it.copy(
                email = profile.email,
                displayName = profile.displayName,
                avatarUrl = profile.avatarUrl,
                bangumiLinked = profile.bangumiLinked,
            )
        }
        return profile
    }

    suspend fun logout() {
        val save = refreshMutex.withLock {
            val current = tokenRepository.accountSave.first()
            tokenRepository.setAccountSave(null)
            current
        }
        // 本機帳號資料與 legacy session 一併清除（雲端資料保留，重新登入可同步回）。
        onClearLocalAccountData(save?.accountId)
        if (save != null) {
            runCatching { cloudClient.logoutAccountSession(save.refreshToken) }
        }
    }

    suspend fun listDevices(): List<AccountDeviceInfo> {
        val token = validAccessToken() ?: return emptyList()
        return cloudClient.listAccountDevices(token).devices.map { device ->
            AccountDeviceInfo(
                deviceId = device.deviceId,
                deviceName = device.deviceName,
                current = device.current,
                lastUsedAtMillis = device.lastUsedAtMillis,
            )
        }
    }

    suspend fun revokeDevice(deviceId: String) {
        val token = validAccessToken() ?: return
        cloudClient.revokeAccountDevice(token, deviceId)
    }

    suspend fun deleteAccount(emailConfirmation: String) {
        val accountId = tokenRepository.accountSave.first()?.accountId
        val token = validAccessToken() ?: return
        cloudClient.deleteAccount(token, emailConfirmation)
        tokenRepository.setAccountSave(null)
        onClearLocalAccountData(accountId)
    }

    suspend fun startBangumiLink(state: String, codeChallenge: String): String? {
        val token = validAccessToken() ?: return null
        return cloudClient.startBangumiLink(
            accessToken = token,
            state = state,
            codeChallenge = codeChallenge,
        ).url
    }

    /**
     * Polls the Bangumi binding ticket for [state] and completes the link
     * with [codeVerifier] (PKCE) once authorization completes.
     */
    suspend fun linkBangumiWithTicketPolling(
        state: String,
        codeVerifier: String,
        isCancelled: () -> Boolean = { false },
        wakeup: suspend () -> Boolean = { false },
        timeoutMillis: Long = OAuthTicketPolling.DEFAULT_TIMEOUT_MILLIS,
        intervalMillis: Long = OAuthTicketPolling.DEFAULT_INTERVAL_MILLIS,
    ): Boolean? {
        val ticket = OAuthTicketPolling.awaitResult(
            timeoutMillis = timeoutMillis,
            intervalMillis = intervalMillis,
            isCancelled = isCancelled,
            wakeup = wakeup,
        ) {
            cloudClient.pollBangumiLinkTicket(state)
        }
        return completeBangumiLink(ticket, codeVerifier)
    }

    suspend fun completeBangumiLink(ticket: String, codeVerifier: String? = null): Boolean? {
        val token = validAccessToken() ?: return null
        val status = cloudClient.completeBangumiLink(token, ticket, codeVerifier)
        tokenRepository.updateAccountSave {
            it.copy(bangumiLinked = status.bangumiLinked, bangumiLinkEpoch = it.bangumiLinkEpoch + 1)
        }
        return status.bangumiLinked
    }

    suspend fun unlinkBangumi(): Boolean? {
        val token = validAccessToken() ?: return null
        val status = cloudClient.unlinkBangumi(token)
        tokenRepository.updateAccountSave {
            it.copy(bangumiLinked = status.bangumiLinked, bangumiLinkEpoch = it.bangumiLinkEpoch + 1)
        }
        return status.bangumiLinked
    }

    suspend fun bangumiLinkStatus(): Boolean? {
        val token = validAccessToken() ?: return null
        val status = cloudClient.getBangumiLinkStatus(token)
        tokenRepository.updateAccountSave { it.copy(bangumiLinked = status.bangumiLinked) }
        return status.bangumiLinked
    }

    suspend fun bangumiWebSessionStatus(): BangumiWebSessionStatusResponse? {
        val token = validAccessToken() ?: return null
        return cloudClient.getBangumiWebSessionStatus(token)
    }

    suspend fun uploadBangumiWebSession(
        cookies: List<BangumiWebSessionCookieInput>,
        userAgent: String?,
        expiresAtMillis: Long?,
    ): BangumiWebSessionStatusResponse? {
        val token = validAccessToken() ?: return null
        return cloudClient.uploadBangumiWebSession(
            token,
            BangumiWebSessionUploadRequest(
                cookies = cookies,
                userAgent = userAgent,
                expiresAt = expiresAtMillis,
            ),
        )
    }

    /** 撤銷並銷毀伺服器保存的 Bangumi web session；待刪 job 會暫停。 */
    suspend fun revokeBangumiWebSession(): Int? {
        val token = validAccessToken() ?: return null
        return cloudClient.deleteBangumiWebSession(token).pausedJobs
    }

    suspend fun bangumiRemovalJobs(): List<BangumiRemovalJobResponse> {
        val token = validAccessToken() ?: return emptyList()
        return cloudClient.listBangumiRemovalJobs(token).jobs
    }

    suspend fun retryBangumiRemovalJob(subjectId: Int) {
        val token = validAccessToken() ?: return
        cloudClient.retryBangumiRemovalJob(token, subjectId)
    }

    suspend fun cancelBangumiRemovalJob(subjectId: Int) {
        val token = validAccessToken() ?: return
        cloudClient.cancelBangumiRemovalJob(token, subjectId)
    }

    private suspend fun currentDeviceId(): String {
        return tokenRepository.accountSave.first()?.deviceId ?: Uuid.randomString()
    }

    private fun deviceName(): String = currentDeviceDisplayName().take(128)

    private companion object {
        const val ACCESS_REFRESH_MARGIN_MS = 60_000L
    }
}

data class AccountDeviceInfo(
    val deviceId: String,
    val deviceName: String?,
    val current: Boolean,
    val lastUsedAtMillis: Long,
)
