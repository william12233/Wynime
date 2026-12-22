package com.wynime.app.data.network

import com.wynime.cloud.apis.DefaultApi
import com.wynime.cloud.models.BangumiLinkCompleteRequest
import com.wynime.cloud.models.BangumiLinkStartRequest
import com.wynime.cloud.models.BangumiWebSessionCookie
import com.wynime.cloud.models.BangumiWebSessionStatus
import com.wynime.cloud.models.BangumiWebSessionUpload
import com.wynime.cloud.models.GoogleTicketExchangeRequest
import com.wynime.cloud.models.MatureChange
import com.wynime.cloud.models.MatureCoverTransform
import com.wynime.cloud.models.MaturePayload
import com.wynime.cloud.models.MatureSyncRequest
import com.wynime.cloud.models.OAuthTicketExchangeRequest
import com.wynime.cloud.models.RemovalJob
import com.wynime.cloud.models.CollectionRemoval
import com.wynime.cloud.models.CollectionStorageProbe
import com.wynime.cloud.models.CollectionSyncRequest
import com.wynime.cloud.models.CollectionSyncResponse
import com.wynime.cloud.models.AccountDevices
import com.wynime.cloud.models.AccountProfile
import com.wynime.cloud.models.AccountSession
import com.wynime.cloud.models.AccountTokens
import com.wynime.cloud.models.AuthorizeUrl
import com.wynime.cloud.models.BangumiLinkStatus
import com.wynime.cloud.models.DeleteAccountRequest
import com.wynime.cloud.models.GoogleLoginRequest
import com.wynime.cloud.models.Healthz
import com.wynime.cloud.models.RefreshRequest
import com.wynime.cloud.models.RevokeDeviceRequest
import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import com.wynime.utils.ktor.ScopedHttpClient
import com.wynime.utils.ktor.UnsafeScopedHttpClientApi

/**
 * 成熟模式同步的雲端通道。只接受 Wynime 帳號 access token；
 * legacy Bangumi-only session 會被後端以 403 account_required 拒絕。
 */
interface MatureCloudGateway {
    suspend fun syncMatureLibrary(
        accessToken: String,
        request: WynimeMatureSyncRequest,
    ): WynimeMatureSyncResponse

    suspend fun clearMatureLibrary(accessToken: String): WynimeMatureClearResponse
}

class WynimeCloudClient(
    private val client: ScopedHttpClient,
) : MatureCloudGateway {
    suspend fun health(): Healthz = use { http ->
        DefaultApi(BASE_URL, http).getHealthz().body()
    }

    suspend fun testCollectionStorage(sessionToken: String): CollectionStorageProbe = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(sessionToken) }
            .testCollectionStorage().body()
    }

    suspend fun syncCollections(
        sessionToken: String,
        request: CollectionSyncRequest,
    ): CollectionSyncResponse = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(sessionToken) }
            .syncCollections(request).body()
    }

    suspend fun createCollectionRemoval(sessionToken: String, subjectId: Int): CollectionRemoval = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(sessionToken) }
            .createCollectionRemoval(subjectId).body()
    }

    suspend fun confirmCollectionRemoval(sessionToken: String, subjectId: Int): CollectionRemoval = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(sessionToken) }
            .confirmCollectionRemoval(subjectId).body()
    }


    suspend fun loginWithGoogle(request: GoogleLoginRequest): AccountSession = use { http ->
        DefaultApi(BASE_URL, http).loginWithGoogle(request).body()
    }

    suspend fun refreshAccountSession(refreshToken: String): AccountTokens = use { http ->
        DefaultApi(BASE_URL, http).refreshAccountSession(RefreshRequest(refreshToken)).body()
    }

    suspend fun logoutAccountSession(refreshToken: String) {
        use { http -> DefaultApi(BASE_URL, http).logoutAccountSession(RefreshRequest(refreshToken)).body() }
    }

    suspend fun getAccount(accessToken: String): AccountProfile = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(accessToken) }.getAccount().body()
    }

    suspend fun listAccountDevices(accessToken: String): AccountDevices = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(accessToken) }.listAccountDevices().body()
    }

    suspend fun revokeAccountDevice(accessToken: String, deviceId: String) {
        use { http ->
            DefaultApi(BASE_URL, http).apply { setBearerToken(accessToken) }
                .revokeAccountDevice(RevokeDeviceRequest(deviceId)).body()
        }
    }

    suspend fun deleteAccount(accessToken: String, email: String) {
        use { http ->
            DefaultApi(BASE_URL, http).apply { setBearerToken(accessToken) }
                .deleteAccount(DeleteAccountRequest(email)).body()
        }
    }


    /**
     * Polls the Google sign-in result for [state]. Pending (425) and
     * not-yet-started (404, the browser has not reached the broker start
     * route yet) both return a pending response; authorization failures
     * throw [WynimeApiException] with the broker error code.
     */
    suspend fun pollGoogleOAuthResult(state: String): WynimeOAuthPollResponse = try {
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).pollGoogleOAuthResult(state).body().let {
                WynimeOAuthPollResponse(it.status?.value ?: "unknown", it.ticket, it.error)
            }
        }
    } catch (e: ClientRequestException) {
        when (e.response.status) {
            HttpStatusCode.NotFound -> {
                val failure = e.toWynimeApiException()
                if (failure.code != "oauth_ticket_unavailable") throw failure
                WynimeOAuthPollResponse(status = "pending")
            }
            HttpStatusCode.TooEarly ->
                WynimeOAuthPollResponse(status = "pending")
            else -> throw e.toWynimeApiException()
        }
    }

    /**
     * Exchanges the completed Google ticket bound to [state] for an account
     * session. [codeVerifier] must match the challenge sent at start.
     * Throws [WynimeApiException] with status 425 while still pending.
     */
    suspend fun exchangeGoogleTicket(
        state: String,
        deviceId: String,
        deviceName: String?,
        codeVerifier: String,
    ): AccountSession = try {
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).exchangeGoogleTicket(
                GoogleTicketExchangeRequest(state, deviceId, deviceName, codeVerifier),
            ).body()
        }
    } catch (e: ClientRequestException) {
        throw e.toWynimeApiException()
    }

    /**
     * Hands a Google authorization code delivered to the app by App Link
     * interception to the broker, which exchanges it and stores the ticket
     * for polling. The response is a browser completion page and is ignored.
     */
    suspend fun forwardGoogleAuthorizationCode(state: String, code: String) {
        use { httpClient ->
            httpClient.get("$BASE_URL/app/oauth-complete") {
                parameter("state", state)
                parameter("code", code)
            }.bodyAsText()
        }
    }

    suspend fun startBangumiLink(
        accessToken: String,
        state: String,
        redirectUri: String? = null,
        codeChallenge: String? = null,
    ): AuthorizeUrl = try {
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.startBangumiLink(
                BangumiLinkStartRequest(
                    state, redirectUri, codeChallenge,
                    codeChallenge?.let { BangumiLinkStartRequest.CodeChallengeMethod.S256 },
                ),
            ).body()
        }
    } catch (e: ClientRequestException) {
        throw e.toWynimeApiException()
    }

    /**
     * Polls the Bangumi binding ticket for [state]; null while pending.
     * The state is created by link/start before the browser opens, so a
     * missing result is terminal and throws [WynimeApiException].
     */
    suspend fun pollBangumiLinkTicket(state: String): String? = try {
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).pollBangumiOAuthResult(state).body().ticket
        }
    } catch (e: ClientRequestException) {
        if (e.response.status == HttpStatusCode.TooEarly) null else throw e.toWynimeApiException()
    }

    suspend fun completeBangumiLink(
        accessToken: String,
        ticket: String,
        codeVerifier: String? = null,
    ): BangumiLinkStatus = try {
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.completeBangumiLink(
                BangumiLinkCompleteRequest(ticket, codeVerifier),
            ).body()
        }
    } catch (e: ClientRequestException) {
        throw e.toWynimeApiException()
    }

    suspend fun unlinkBangumi(accessToken: String): BangumiLinkStatus = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(accessToken) }.unlinkBangumi().body()
    }

    suspend fun getBangumiLinkStatus(accessToken: String): BangumiLinkStatus = use { http ->
        DefaultApi(BASE_URL, http).apply { setBearerToken(accessToken) }.getBangumiLinkStatus().body()
    }

    suspend fun startBangumiOAuth(
        state: String,
        mode: String,
        platform: String,
        arch: String,
        redirectUri: String? = null,
        codeChallenge: String? = null,
    ): String = use { httpClient ->
        httpClient.get("$BASE_URL/api/v1/oauth/bangumi/start") {
            parameter("state", state)
            parameter("mode", mode)
            parameter("platform", platform)
            parameter("arch", arch)
            redirectUri?.let { parameter("redirectUri", it) }
            codeChallenge?.let {
                parameter("code_challenge", it)
                parameter("code_challenge_method", "S256")
            }
        }.body<WynimeOAuthStartResponse>().url
    }

    suspend fun pollBangumiOAuthTicket(state: String): String? = try {
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).pollBangumiOAuthResult(state).body().ticket
        }
    } catch (e: ClientRequestException) {
        if (e.response.status == HttpStatusCode.TooEarly) null else throw e
    }

    suspend fun exchangeBangumiOAuthTicket(
        ticket: String,
        codeVerifier: String? = null,
    ): WynimeSessionResponse = use { httpClient ->
        DefaultApi(BASE_URL, httpClient).exchangeBangumiTicket(OAuthTicketExchangeRequest(ticket, codeVerifier)).body().let {
            WynimeSessionResponse(it.sessionToken, it.bangumiAccessToken, it.expiresAtMillis)
        }
    }

    suspend fun refreshSession(sessionToken: String): WynimeSessionResponse = use { httpClient ->
        httpClient.post("$BASE_URL/api/v1/session/refresh") {
            bearerAuth(sessionToken)
        }.body()
    }

    suspend fun uploadBangumiWebSession(
        accessToken: String,
        request: BangumiWebSessionUploadRequest,
    ): BangumiWebSessionStatusResponse = use { httpClient ->
        DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.putBangumiWebSession(
            BangumiWebSessionUpload(
                request.cookies.map { BangumiWebSessionCookie(it.name, it.value) },
                request.userAgent, request.expiresAt,
            ),
        ).body().toAppStatus()
    }

    suspend fun getBangumiWebSessionStatus(accessToken: String): BangumiWebSessionStatusResponse =
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.getBangumiWebSessionStatus().body().toAppStatus()
        }

    suspend fun deleteBangumiWebSession(accessToken: String): BangumiWebSessionDeleteResponse =
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.deleteBangumiWebSession().body().let {
                BangumiWebSessionDeleteResponse(it.ok, it.deleted, it.pausedJobs)
            }
        }

    suspend fun listBangumiRemovalJobs(accessToken: String): BangumiRemovalJobListResponse =
        use { httpClient ->
            val jobs = DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.listBangumiRemovalJobs().body().jobs
            BangumiRemovalJobListResponse(jobs.map { it.toAppJob() })
        }

    suspend fun retryBangumiRemovalJob(accessToken: String, subjectId: Int): BangumiRemovalJobResponse =
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.retryBangumiRemovalJob(subjectId).body().toAppJob()
        }

    suspend fun cancelBangumiRemovalJob(accessToken: String, subjectId: Int): BangumiRemovalJobResponse =
        use { httpClient ->
            DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.cancelBangumiRemovalJob(subjectId).body().toAppJob()
        }

    suspend fun syncPlayback(
        sessionToken: String,
        request: WynimePlaybackSyncRequest,
    ): WynimePlaybackSyncResponse = use { httpClient ->
        httpClient.post("$BASE_URL/api/v1/playback/sync") {
            bearerAuth(sessionToken)
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()
    }

    override suspend fun syncMatureLibrary(
        accessToken: String,
        request: WynimeMatureSyncRequest,
    ): WynimeMatureSyncResponse = use { httpClient ->
        val changes = request.changes.map { change ->
            MatureChange(
                change.mutationId, MatureChange.Kind.valueOf(change.kind), change.pluginId,
                change.subjectId, change.modifiedAt, change.deleted,
                change.payload?.run {
                    MaturePayload(
                        title, coverUrl, coverTransform?.run { MatureCoverTransform(kind, keyBase64, ivBase64) },
                        addedAt, episodeId, episodeTitle,
                        positionMs.takeIf { change.kind == "history" },
                        durationMs.takeIf { change.kind == "history" },
                    )
                },
            )
        }
        val result = DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }
            .syncMatureLibrary(MatureSyncRequest(request.deviceId, request.cursor, changes)).body()
        WynimeMatureSyncResponse(
            result.cursor,
            result.records.map { record ->
                WynimeMatureRecord(
                    record.kind.value, record.pluginId, record.subjectId, record.modifiedAt,
                    record.deleted, record.revision,
                    record.payload?.run {
                        WynimeMaturePayload(
                            title, coverUrl, coverTransform?.run { WynimeMatureCoverTransform(kind, keyBase64, ivBase64) },
                            addedAt, episodeId, episodeTitle, positionMs ?: 0L, durationMs ?: 0L,
                        )
                    },
                )
            },
            result.accepted.map { WynimeMatureAccepted(it.mutationId, it.revision) },
        )
    }

    override suspend fun clearMatureLibrary(
        accessToken: String,
    ): WynimeMatureClearResponse = use { httpClient ->
        DefaultApi(BASE_URL, httpClient).apply { setBearerToken(accessToken) }.clearMatureLibrary().body().let {
            WynimeMatureClearResponse(it.ok, it.cleared)
        }
    }

    private suspend fun ClientRequestException.toWynimeApiException(): WynimeApiException {
        val body = runCatching { response.bodyAsText() }.getOrDefault("")
        val code = ERROR_CODE_REGEX.find(body)?.groupValues?.getOrNull(1)
        return WynimeApiException(response.status.value, code, this)
    }

    @OptIn(UnsafeScopedHttpClientApi::class)
    private suspend fun <T> use(block: suspend (io.ktor.client.HttpClient) -> T): T {
        val ticket = client.borrow()
        try {
            return block(ticket.client)
        } finally {
            client.returnClient(ticket)
        }
    }

    companion object {
        // Single source of truth for broker hosts. To move to a custom domain,
        // change these two constants (and the matching gradle.properties values
        // used by Android app-links); see docs/broker-domain.md.
        const val PRODUCTION_BROKER_HOST = "wynime-bangumi-broker.wzhou785.workers.dev"
        const val STAGING_BROKER_HOST = "wynime-bangumi-broker-staging.wzhou785.workers.dev"

        var brokerHost: String = PRODUCTION_BROKER_HOST
            private set

        val staging: Boolean get() = brokerHost == STAGING_BROKER_HOST

        fun storageName(name: String): String =
            if (staging) "staging-$name" else name

        fun useStaging() {
            brokerHost = STAGING_BROKER_HOST
        }

        private val BASE_URL get() = "https://$brokerHost"

        private val ERROR_CODE_REGEX = Regex(""""error"\s*:\s*"([A-Za-z0-9_]+)"""")
    }
}

/** Broker HTTP failure carrying the machine-readable `error` code. */
class WynimeApiException(
    val status: Int,
    val code: String?,
    cause: Throwable? = null,
) : Exception("Wynime broker error $status ${code.orEmpty()}".trim(), cause)

@Serializable
data class WynimeOAuthPollResponse(
    val status: String = "pending",
    val ticket: String? = null,
    val error: String? = null,
)

@Serializable
data class WynimeOAuthStartResponse(
    val url: String,
)

@Serializable
data class WynimeSessionResponse(
    val sessionToken: String,
    val bangumiAccessToken: String,
    val expiresAtMillis: Long,
)

@Serializable
data class WynimePlaybackSyncRequest(
    val deviceId: String,
    val cursor: Long,
    val changes: List<WynimePlaybackChange>,
)

@Serializable
data class WynimePlaybackChange(
    val subjectId: Int,
    val episodeId: Int,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val lastPlayedAt: Long,
    val baseRevision: Long,
    val deleted: Boolean = false,
)

@Serializable
data class WynimePlaybackSyncResponse(
    val cursor: Long,
    val serverChanges: List<WynimePlaybackServerChange> = emptyList(),
    val accepted: List<WynimePlaybackAcceptedChange> = emptyList(),
)

@Serializable
data class WynimePlaybackServerChange(
    val subjectId: Int,
    val episodeId: Int,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val lastPlayedAt: Long,
    val revision: Long,
    val deleted: Boolean = false,
)

@Serializable
data class WynimePlaybackAcceptedChange(
    val subjectId: Int,
    val episodeId: Int,
    val revision: Long,
)


@Serializable
data class BangumiWebSessionCookieInput(
    val name: String,
    val value: String,
)

@Serializable
data class BangumiWebSessionUploadRequest(
    val cookies: List<BangumiWebSessionCookieInput>,
    val userAgent: String? = null,
    val expiresAt: Long? = null,
)

@Serializable
data class BangumiWebSessionStatusResponse(
    val authorized: Boolean = false,
    val status: String = "missing",
    val cookieNames: List<String> = emptyList(),
    val userAgent: String? = null,
    val expiresAtMillis: Long? = null,
    val lastVerifiedAtMillis: Long? = null,
    val updatedAtMillis: Long? = null,
    val resumedJobs: Int = 0,
)

@Serializable
data class BangumiWebSessionDeleteResponse(
    val ok: Boolean = false,
    val deleted: Boolean = false,
    val pausedJobs: Int = 0,
)

@Serializable
data class BangumiRemovalJobResponse(
    val jobId: String = "",
    val subjectId: Int = 0,
    val mutationId: String? = null,
    val status: String = "queued",
    val attempts: Int = 0,
    val nextAttemptAtMillis: Long = 0,
    val createdAtMillis: Long = 0,
    val updatedAtMillis: Long = 0,
    val lastError: String? = null,
    val confirmedAtMillis: Long? = null,
    val webUrl: String = "",
)

@Serializable
data class BangumiRemovalJobListResponse(
    val jobs: List<BangumiRemovalJobResponse> = emptyList(),
)

/**
 * 成熟模式同步 wire 格式，對應後端 POST /api/v1/mature/sync。
 * kind 為 "favorite" / "history"；payload 欄位依 kind 有白名單：
 * 收藏只帶 title/coverUrl/coverTransform/addedAt，
 * 歷史只帶 title/coverUrl/coverTransform/episodeId/episodeTitle/positionMs/durationMs。
 * 不屬於該 kind 的欄位必須維持預設值，序列化時才會省略。
 */
@Serializable
data class WynimeMatureSyncRequest(
    val deviceId: String,
    val cursor: Long,
    val changes: List<WynimeMatureChange>,
)

@Serializable
data class WynimeMatureChange(
    val mutationId: String,
    val kind: String,
    val pluginId: String,
    val subjectId: String,
    val modifiedAt: Long,
    val deleted: Boolean,
    val payload: WynimeMaturePayload? = null,
)

@Serializable
data class WynimeMaturePayload(
    val title: String,
    val coverUrl: String? = null,
    val coverTransform: WynimeMatureCoverTransform? = null,
    val addedAt: Long? = null,
    val episodeId: String? = null,
    val episodeTitle: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
)

@Serializable
data class WynimeMatureCoverTransform(
    val kind: String,
    val keyBase64: String? = null,
    val ivBase64: String? = null,
)

@Serializable
data class WynimeMatureSyncResponse(
    val cursor: Long,
    val records: List<WynimeMatureRecord> = emptyList(),
    val accepted: List<WynimeMatureAccepted> = emptyList(),
)

@Serializable
data class WynimeMatureRecord(
    val kind: String,
    val pluginId: String,
    val subjectId: String,
    val modifiedAt: Long,
    val deleted: Boolean,
    val revision: Long,
    val payload: WynimeMaturePayload? = null,
)

@Serializable
data class WynimeMatureAccepted(
    val mutationId: String,
    val revision: Long,
)

@Serializable
data class WynimeMatureClearResponse(
    val ok: Boolean = false,
    val cleared: Int = 0,
)

private fun BangumiWebSessionStatus.toAppStatus() = BangumiWebSessionStatusResponse(
    authorized, status.value, cookieNames, userAgent, expiresAtMillis, lastVerifiedAtMillis,
    updatedAtMillis, resumedJobs ?: 0,
)

private fun RemovalJob.toAppJob() = BangumiRemovalJobResponse(
    jobId, subjectId, mutationId, status.value, attempts, nextAttemptAtMillis, createdAtMillis,
    updatedAtMillis, lastError, confirmedAtMillis, webUrl,
)
