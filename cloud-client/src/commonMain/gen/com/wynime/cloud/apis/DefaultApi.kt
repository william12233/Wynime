@file:Suppress(
    "ArrayInDataClass",
    "EnumEntryName",
    "RemoveRedundantQualifierName",
    "UnusedImport"
)

package com.wynime.cloud.apis

import com.wynime.cloud.models.AccountDevices
import com.wynime.cloud.models.AccountProfile
import com.wynime.cloud.models.AccountSession
import com.wynime.cloud.models.AccountTokens
import com.wynime.cloud.models.AuthorizeUrl
import com.wynime.cloud.models.BangumiAccessToken
import com.wynime.cloud.models.BangumiLinkCompleteRequest
import com.wynime.cloud.models.BangumiLinkStartRequest
import com.wynime.cloud.models.BangumiLinkStatus
import com.wynime.cloud.models.BangumiWebSessionDeleteResponse
import com.wynime.cloud.models.BangumiWebSessionStatus
import com.wynime.cloud.models.BangumiWebSessionUpload
import com.wynime.cloud.models.CollectionRemoval
import com.wynime.cloud.models.CollectionStorageProbe
import com.wynime.cloud.models.CollectionSyncRequest
import com.wynime.cloud.models.CollectionSyncResponse
import com.wynime.cloud.models.DeleteAccountRequest
import com.wynime.cloud.models.GoogleLoginRequest
import com.wynime.cloud.models.GoogleTicketExchangeRequest
import com.wynime.cloud.models.Healthz
import com.wynime.cloud.models.LegacySession
import com.wynime.cloud.models.MatureClearResponse
import com.wynime.cloud.models.MatureSyncRequest
import com.wynime.cloud.models.MatureSyncResponse
import com.wynime.cloud.models.OAuthPollResponse
import com.wynime.cloud.models.OAuthTicketExchangeRequest
import com.wynime.cloud.models.Ok
import com.wynime.cloud.models.RefreshRequest
import com.wynime.cloud.models.RemovalJob
import com.wynime.cloud.models.RemovalJobList
import com.wynime.cloud.models.RevokeDeviceRequest

import com.wynime.cloud.infrastructure.*
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.request.forms.formData
import io.ktor.client.engine.HttpClientEngine
import kotlinx.serialization.json.Json
import io.ktor.http.ParametersBuilder
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.encoding.*

open class DefaultApi : ApiClient {

    constructor(
        baseUrl: String = ApiClient.BASE_URL,
        httpClientEngine: HttpClientEngine? = null,
        httpClientConfig: ((HttpClientConfig<*>) -> Unit)? = null,
        jsonSerializer: Json = ApiClient.JSON_DEFAULT
    ) : super(baseUrl = baseUrl, httpClientEngine = httpClientEngine, httpClientConfig = httpClientConfig, jsonBlock = jsonSerializer)

    constructor(
        baseUrl: String,
        httpClient: HttpClient
    ): super(baseUrl = baseUrl, httpClient = httpClient)

    @Suppress("UNCHECKED_CAST")
    open suspend fun cancelBangumiRemovalJob(subjectId: kotlin.Int): HttpResponse<RemovalJob> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/bangumi/removal-jobs/{subjectId}/cancel".replace("{" + "subjectId" + "}", "$subjectId"),
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun clearMatureLibrary(): HttpResponse<MatureClearResponse> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/mature/clear",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun completeBangumiLink(bangumiLinkCompleteRequest: BangumiLinkCompleteRequest): HttpResponse<BangumiLinkStatus> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody = bangumiLinkCompleteRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/bangumi/link/complete",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun confirmCollectionRemoval(subjectId: kotlin.Int): HttpResponse<CollectionRemoval> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/collections/{subjectId}/removal/confirm".replace("{" + "subjectId" + "}", "$subjectId"),
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun createCollectionRemoval(subjectId: kotlin.Int): HttpResponse<CollectionRemoval> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/collections/{subjectId}/removal".replace("{" + "subjectId" + "}", "$subjectId"),
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun deleteAccount(deleteAccountRequest: DeleteAccountRequest): HttpResponse<Ok> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody = deleteAccountRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/delete",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun deleteBangumiWebSession(): HttpResponse<BangumiWebSessionDeleteResponse> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.DELETE,
            "/api/v1/account/bangumi/web-session",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun exchangeBangumiTicket(oauthTicketExchangeRequest: OAuthTicketExchangeRequest): HttpResponse<LegacySession> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody = oauthTicketExchangeRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/oauth/bangumi/ticket/exchange",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun exchangeGoogleTicket(googleTicketExchangeRequest: GoogleTicketExchangeRequest): HttpResponse<AccountSession> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody = googleTicketExchangeRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/oauth/google/ticket/exchange",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun getAccount(): HttpResponse<AccountProfile> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/account",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun getBangumiAccessToken(): HttpResponse<BangumiAccessToken> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/bangumi/access-token",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun getBangumiLinkStatus(): HttpResponse<BangumiLinkStatus> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/account/bangumi/status",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun getBangumiWebSessionStatus(): HttpResponse<BangumiWebSessionStatus> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/account/bangumi/web-session",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun getCollectionRemoval(subjectId: kotlin.Int): HttpResponse<CollectionRemoval> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/collections/{subjectId}/removal".replace("{" + "subjectId" + "}", "$subjectId"),
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun getHealthz(): HttpResponse<Healthz> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/healthz",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun listAccountDevices(): HttpResponse<AccountDevices> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/account/devices",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun listBangumiRemovalJobs(): HttpResponse<RemovalJobList> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/account/bangumi/removal-jobs",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun loginWithGoogle(googleLoginRequest: GoogleLoginRequest): HttpResponse<AccountSession> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody = googleLoginRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/auth/google",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun logoutAccountSession(refreshRequest: RefreshRequest): HttpResponse<Ok> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody = refreshRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/auth/logout",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun pollBangumiOAuthResult(state: kotlin.String): HttpResponse<OAuthPollResponse> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        state?.apply { localVariableQuery["state"] = listOf("$state") }
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/oauth/bangumi/result",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun pollGoogleOAuthResult(state: kotlin.String): HttpResponse<OAuthPollResponse> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        state?.apply { localVariableQuery["state"] = listOf("$state") }
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/oauth/google/result",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun putBangumiWebSession(bangumiWebSessionUpload: BangumiWebSessionUpload): HttpResponse<BangumiWebSessionStatus> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody = bangumiWebSessionUpload

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/bangumi/web-session",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun refreshAccountSession(refreshRequest: RefreshRequest): HttpResponse<AccountTokens> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody = refreshRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/auth/refresh",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun retryBangumiRemovalJob(subjectId: kotlin.Int): HttpResponse<RemovalJob> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/bangumi/removal-jobs/{subjectId}/retry".replace("{" + "subjectId" + "}", "$subjectId"),
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun revokeAccountDevice(revokeDeviceRequest: RevokeDeviceRequest): HttpResponse<Ok> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody = revokeDeviceRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/devices/revoke",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun startBangumiLink(bangumiLinkStartRequest: BangumiLinkStartRequest): HttpResponse<AuthorizeUrl> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody = bangumiLinkStartRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/bangumi/link/start",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Serializable
    enum class CodeChallengeMethodStartGoogleOAuth(val value: kotlin.String) {

        @SerialName(value = "S256")
        S256("S256")

    }

    open suspend fun startGoogleOAuth(state: kotlin.String, codeChallenge: kotlin.String? = null, codeChallengeMethod: CodeChallengeMethodStartGoogleOAuth? = null, deviceId: kotlin.String? = null, deviceName: kotlin.String? = null): HttpResponse<Unit> {

        val localVariableAuthNames = listOf<String>()

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        state?.apply { localVariableQuery["state"] = listOf("$state") }
        codeChallenge?.apply { localVariableQuery["code_challenge"] = listOf("$codeChallenge") }
        codeChallengeMethod?.apply { localVariableQuery["code_challenge_method"] = listOf("${ codeChallengeMethod.value }") }
        deviceId?.apply { localVariableQuery["deviceId"] = listOf("$deviceId") }
        deviceName?.apply { localVariableQuery["deviceName"] = listOf("$deviceName") }
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.GET,
            "/api/v1/oauth/google/start",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = false,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun syncCollections(collectionSyncRequest: CollectionSyncRequest): HttpResponse<CollectionSyncResponse> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody = collectionSyncRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/collections/sync",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun syncMatureLibrary(matureSyncRequest: MatureSyncRequest): HttpResponse<MatureSyncResponse> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody = matureSyncRequest

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/mature/sync",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return jsonRequest(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun testCollectionStorage(): HttpResponse<CollectionStorageProbe> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/diagnostics/storage-test",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

    @Suppress("UNCHECKED_CAST")
    open suspend fun unlinkBangumi(): HttpResponse<BangumiLinkStatus> {

        val localVariableAuthNames = listOf<String>("cloudSession")

        val localVariableBody =
            io.ktor.client.utils.EmptyContent

        val localVariableQuery = mutableMapOf<String, List<String>>()
        val localVariableHeaders = mutableMapOf<String, String>()

        val localVariableConfig = RequestConfig<kotlin.Any?>(
            RequestMethod.POST,
            "/api/v1/account/bangumi/unlink",
            query = localVariableQuery,
            headers = localVariableHeaders,
            requiresAuthentication = true,
        )

        return request(
            localVariableConfig,
            localVariableBody,
            localVariableAuthNames
        ).wrap()
    }

}
