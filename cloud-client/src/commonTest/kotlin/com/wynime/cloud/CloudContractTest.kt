package com.wynime.cloud

import com.wynime.cloud.infrastructure.ApiClient
import com.wynime.cloud.models.AccountSession
import com.wynime.cloud.models.CollectionSyncRequest
import com.wynime.cloud.models.GoogleLoginRequest
import com.wynime.cloud.models.Healthz
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/**
 * Contract tests pinning the generated client to backend/wynime-bangumi-broker/openapi.json.
 * If the backend renames a field, these fail instead of silently breaking sync/login.
 * NOTE: written in phase 5/6, not yet run (no compile in that pass).
 */
class CloudContractTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun healthzParsesBackendPayload() {
        val health = json.decodeFromString<Healthz>(
            """{"ok":true,"serverTimeMillis":1735689600000,"apiVersion":1}""",
        )
        assertTrue(health.ok)
        assertEquals(1, health.apiVersion)
    }

    @Test
    fun googleLoginRequestSerializesContractFields() {
        val body = json.encodeToString(
            GoogleLoginRequest.serializer(),
            GoogleLoginRequest(deviceId = "device-1", idToken = "token"),
        )
        assertTrue(""""deviceId":"device-1"""" in body, body)
        assertTrue(""""idToken":"token"""" in body, body)
    }

    @Test
    fun collectionSyncRequestModeWireValues() {
        val fast = json.encodeToString(
            CollectionSyncRequest.serializer(),
            CollectionSyncRequest(
                deviceId = "device-1",
                cursor = 0,
                mode = CollectionSyncRequest.Mode.fast,
                changes = emptyList(),
            ),
        )
        assertTrue(""""mode":"fast"""" in fast, fast)
        val reconcile = json.decodeFromString<CollectionSyncRequest>(
            """{"deviceId":"d","cursor":42,"mode":"reconcile","changes":[]}""",
        )
        assertEquals(CollectionSyncRequest.Mode.reconcile, reconcile.mode)
        assertEquals(42, reconcile.cursor)
    }

    @Test
    fun accountSessionRequiresContractFields() {
        // Missing refreshToken must fail loudly, not produce a half-session.
        assertFails {
            json.decodeFromString<AccountSession>(
                """{"accessToken":"a","accessExpiresAtMillis":1,"refreshExpiresAtMillis":2,""" +
                    """"accountId":"acc","isNewAccount":false}""",
            )
        }
    }

    @Test
    fun baseUrlIsHttpsBroker() {
        // Host is configured in WynimeCloudClient/gradle.properties; the generated
        // default must stay an https broker URL (see docs/broker-domain.md).
        assertTrue(ApiClient.BASE_URL.startsWith("https://"), ApiClient.BASE_URL)
        assertTrue("broker" in ApiClient.BASE_URL, ApiClient.BASE_URL)
    }
}
