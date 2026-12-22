package com.wynime.app.domain.session

import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.data.persistent.MemoryDataStore
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.data.repository.user.TokenSave
import com.wynime.utils.ktor.asScopedHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Ticket polling flows against a fake broker (MockEngine). */
class AccountTicketFlowTest {
    @Test
    fun missingBrokerRouteStopsPollingAndOffersRetry() = runTest {
        var requests = 0
        val client = mockBroker {
            requests++
            respondJson("""{"error":"not_found"}""", HttpStatusCode.NotFound)
        }
        try {
            val manager = AccountSessionManager(
                TokenRepository(MemoryDataStore(TokenSave())),
                WynimeCloudClient(client.asScopedHttpClient()),
            )
            val failure = assertFailsWith<AccountFlowException> {
                manager.loginWithGoogleTicket("state", "verifier", timeoutMillis = 100, intervalMillis = 1)
            }
            assertEquals(1, requests)
            assertEquals(AccountErrorKind.ServerNotConfigured, failure.error.kind)
            assertTrue(failure.error.retryable)
        } finally {
            client.close()
        }
    }

    @Test
    fun failedCodeSubmissionReachesCaller() = runTest {
        val client = mockBroker { respondJson("{}", HttpStatusCode.ServiceUnavailable) }
        try {
            val manager = AccountSessionManager(
                TokenRepository(MemoryDataStore(TokenSave())),
                WynimeCloudClient(client.asScopedHttpClient()),
            )
            val failure = assertFailsWith<Exception> { manager.forwardGoogleAuthorizationCode("state", "code") }
            assertEquals(AccountErrorKind.Server, classifyAccountError(failure).kind)
        } finally {
            client.close()
        }
    }

    @Test
    fun googleLoginPollsPendingThenExchangesWithVerifier() = runTest {
        var resultPolls = 0
        var exchangeBody = ""
        val client = mockBroker { request ->
            when (request.url.encodedPath) {
                "/api/v1/oauth/google/result" -> {
                    resultPolls++
                    assertEquals("state-1", request.url.parameters["state"])
                    if (resultPolls == 1) {
                        // Browser has not reached the broker start route yet.
                        respondJson(
                            """{"status":"missing","error":"oauth_ticket_unavailable"}""",
                            HttpStatusCode.NotFound,
                        )
                    } else if (resultPolls == 2) {
                        respondJson("""{"status":"pending","ticket":null}""", HttpStatusCode.TooEarly)
                    } else {
                        respondJson("""{"status":"complete","ticket":null}""")
                    }
                }
                "/api/v1/oauth/google/ticket/exchange" -> {
                    exchangeBody = (request.body as TextContent).text
                    respondJson(
                        """{"accessToken":"access","accessExpiresAtMillis":9999999999999,""" +
                            """"refreshToken":"refresh","refreshExpiresAtMillis":9999999999999,""" +
                            """"accountId":"account-1","email":"user@example.test",""" +
                            """"displayName":"User","avatarUrl":null,"isNewAccount":false,""" +
                            """"bangumiLinked":true}""",
                    )
                }
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        try {
            val tokens = TokenRepository(MemoryDataStore(TokenSave()))
            val manager = AccountSessionManager(tokens, WynimeCloudClient(client.asScopedHttpClient()))
            val save = manager.loginWithGoogleTicket(
                state = "state-1",
                codeVerifier = "verifier-1234567890-verifier-1234567890-abc",
                timeoutMillis = 60_000,
                intervalMillis = 1,
            )
            assertEquals("account-1", save.accountId)
            assertEquals(true, save.bangumiLinked)
            assertEquals(save, manager.account.first())
            assertTrue(""""codeVerifier":"verifier-1234567890-verifier-1234567890-abc"""" in exchangeBody)
            assertTrue(""""deviceName":""" in exchangeBody)
        } finally {
            client.close()
        }
    }

    @Test
    fun googleLoginDenialIsClassified() = runTest {
        val client = mockBroker { request ->
            assertEquals("/api/v1/oauth/google/result", request.url.encodedPath)
            respondJson(
                """{"status":"error","error":"access_denied"}""",
                HttpStatusCode.BadRequest,
            )
        }
        try {
            val manager = AccountSessionManager(
                TokenRepository(MemoryDataStore(TokenSave())),
                WynimeCloudClient(client.asScopedHttpClient()),
            )
            val error = assertFailsWith<AccountFlowException> {
                manager.loginWithGoogleTicket(
                    state = "state-2",
                    codeVerifier = "verifier-1234567890-verifier-1234567890-abc",
                    timeoutMillis = 60_000,
                    intervalMillis = 1,
                )
            }
            assertEquals(AccountErrorKind.Denied, error.error.kind)
        } finally {
            client.close()
        }
    }

    @Test
    fun bangumiLinkSendsChallengeAndCompletesWithVerifier() = runTest {
        var startBody = ""
        var completeBody = ""
        var resultPolls = 0
        val client = mockBroker { request ->
            when (request.url.encodedPath) {
                "/api/v1/account/bangumi/link/start" -> {
                    startBody = (request.body as TextContent).text
                    respondJson("""{"url":"https://bgm.tv/oauth/authorize?state=state-3"}""")
                }
                "/api/v1/oauth/bangumi/result" -> {
                    resultPolls++
                    if (resultPolls == 1) {
                        respondJson("""{"ticket":null}""", HttpStatusCode.TooEarly)
                    } else {
                        respondJson("""{"ticket":"link-ticket"}""")
                    }
                }
                "/api/v1/account/bangumi/link/complete" -> {
                    completeBody = (request.body as TextContent).text
                    respondJson("""{"bangumiLinked":true}""")
                }
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        try {
            val tokens = TokenRepository(MemoryDataStore(TokenSave()))
            tokens.setAccountSave(
                TokenSave.AccountSave(
                    accountId = "account-1",
                    accessToken = "access",
                    accessExpiresAtMillis = Long.MAX_VALUE,
                    refreshToken = "refresh",
                    refreshExpiresAtMillis = Long.MAX_VALUE,
                    deviceId = "device-1",
                ),
            )
            val manager = AccountSessionManager(tokens, WynimeCloudClient(client.asScopedHttpClient()))
            val pkce = Pkce.generate { size -> ByteArray(size) { 7 } }
            val url = manager.startBangumiLink("state-3", pkce.codeChallenge)
            assertTrue(url != null && "bgm.tv" in url)
            val linked = manager.linkBangumiWithTicketPolling(
                state = "state-3",
                codeVerifier = pkce.codeVerifier,
                timeoutMillis = 60_000,
                intervalMillis = 1,
            )
            assertEquals(true, linked)
            assertEquals(true, manager.account.first()?.bangumiLinked)
            assertTrue(""""codeChallenge":"${pkce.codeChallenge}"""" in startBody)
            assertTrue(""""codeChallengeMethod":"S256"""" in startBody)
            assertTrue(""""ticket":"link-ticket"""" in completeBody)
            assertTrue(""""codeVerifier":"${pkce.codeVerifier}"""" in completeBody)
        } finally {
            client.close()
        }
    }

    private fun TestScope.mockBroker(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): HttpClient = HttpClient(MockEngine) {
        engine {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler(handler)
        }
        expectSuccess = true
        install(ContentNegotiation) { json() }
    }

    private fun MockRequestHandleScope.respondJson(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ): HttpResponseData = respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
}
