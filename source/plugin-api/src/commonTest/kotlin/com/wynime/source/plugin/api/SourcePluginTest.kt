@file:Suppress("DEPRECATION")

package com.wynime.source.plugin.api

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourcePluginTest {
    @Test
    fun mediaIdentityIsStableAndUnambiguous() {
        val first = SourceResolveRequest("subject/1", "channel", "episode").mediaIdentity("plugin")
        val second = SourceResolveRequest("subject", "1/channel", "episode").mediaIdentity("plugin")

        assertEquals(first.asStableId(), first.asStableId())
        assertNotEquals(first.asStableId(), second.asStableId())
        assertTrue(first.asStableId().startsWith("6:plugin"))
    }

    @Test
    fun resolvedMediaRoundTripsRequestContext() {
        val media = ResolvedMedia(
            stableIdentity = "plugin-media",
            url = "https://media.example/playlist.m3u8",
            format = ResolvedMediaFormat.HLS,
            headers = mapOf(
                "User-Agent" to "WynimeTest/1",
            ),
            originalPageUrl = "https://site.example/watch/episode",
            expiresAt = Instant.parse("2030-01-02T03:04:05Z"),
            requestContext = SourceMediaRequestContext(
                cookies = mapOf("session" to "opaque"),
                referrer = "https://site.example/watch/episode",
                origin = "https://site.example",
            ),
        )

        val json = Json { encodeDefaults = true }
        val decoded = json.decodeFromString(ResolvedMedia.serializer(), json.encodeToString(media))

        assertEquals(media, decoded)
        assertEquals(
            mapOf(
                "User-Agent" to "WynimeTest/1",
                "Referer" to "https://site.example/watch/episode",
                "Origin" to "https://site.example",
                "Cookie" to "session=opaque",
            ),
            decoded.requestHeaders(),
        )
        assertEquals(media.expiresAt, decoded.expiresAt)
    }

    @Test
    fun pluginExceptionCarriesClassification() {
        val cause = IllegalStateException("upstream")
        val error = SourcePluginException(
            status = SourceResultStatus.HTTP_ERROR,
            message = "site returned HTTP 503",
            cause = cause,
            httpStatusCode = 503,
        )

        assertEquals(SourceResultStatus.HTTP_ERROR, error.status)
        assertEquals(503, error.httpStatusCode)
        assertEquals("site returned HTTP 503", error.message)
        assertEquals(cause, error.cause)

        // Status alone is enough for plugins that cannot classify further.
        val minimal = SourcePluginException(SourceResultStatus.AUTH_REQUIRED)
        assertEquals(SourceResultStatus.AUTH_REQUIRED, minimal.status)
        assertNull(minimal.httpStatusCode)
        assertNull(minimal.cause)
    }

    @Test
    fun apiVersionCompatibilityAcceptsPreviousMajorAndRejectsOthers() {
        assertEquals(4, SourcePluginApi.CURRENT_VERSION)
        assertTrue(SourcePluginApi.isCompatible(3))
        assertTrue(SourcePluginApi.isCompatible(4))
        assertFalse(SourcePluginApi.isCompatible(2))
        assertFalse(SourcePluginApi.isCompatible(5))
    }

    @Test
    fun legacyConstructorsKeepApi3Defaults() {
        @Suppress("DEPRECATION")
        val metadata = SourcePluginMetadata(
            id = "legacy",
            displayName = "Legacy",
            version = "1.0.0",
            website = "https://example.com",
            pluginApiVersion = 3,
            minHostVersion = "0.1.3",
            supportedPlatforms = setOf(SourcePluginPlatform.DESKTOP),
        )
        assertFalse(metadata.mature)
        assertTrue(metadata.capabilities.isEmpty())

        @Suppress("DEPRECATION")
        val subject = SourceSubject(id = "1", title = "Title", coverUrl = "https://example.com/c.jpg")
        assertNull(subject.coverTransform)
        assertNull(subject.coverAspectRatio)
        assertNull(subject.episodeCount)

        @Suppress("DEPRECATION")
        val details = SourceSubjectDetails(subject = subject, channels = emptyList())
        assertNull(details.description)
        assertTrue(details.tags.isEmpty())
    }

    @Test
    fun coverTransformRoundTripsAndValidatesKeyAndIvLength() {
        val subject = SourceSubject(
            id = "1",
            title = "Title",
            coverUrl = "https://example.com/c.jpg",
            coverTransform = SourceCoverTransform.AesCbc(
                key = "0123456789abcdef",
                iv = "fedcba9876543210",
            ),
            coverAspectRatio = 0.75f,
            episodeCount = 21,
        )
        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(subject)
        assertTrue(encoded.contains("\"type\":\"aes-cbc\""))
        assertEquals(subject, json.decodeFromString(SourceSubject.serializer(), encoded))

        assertFailsWith<IllegalArgumentException> {
            SourceCoverTransform.AesCbc(key = "short", iv = "fedcba9876543210")
        }
        assertFailsWith<IllegalArgumentException> {
            SourceCoverTransform.AesCbc(key = "0123456789abcdef", iv = "short")
        }
    }

    @Test
    fun browseDefaultsMeanUnsupported() = kotlinx.coroutines.test.runTest {
        val plugin = object : SourcePlugin {
            override val metadata: SourcePluginMetadata = SourcePluginMetadata(
                id = "legacy",
                displayName = "Legacy",
                version = "1.0.0",
                website = "https://example.com",
                pluginApiVersion = 3,
                minHostVersion = "0.1.3",
                supportedPlatforms = setOf(SourcePluginPlatform.DESKTOP),
            )

            override suspend fun checkConnection(): SourceConnectionStatus =
                SourceConnectionStatus(SourceConnectionState.CONNECTED)

            override suspend fun search(request: SourceSearchRequest): List<SourceSubject> = emptyList()

            override suspend fun getSubject(subjectId: String): SourceSubjectDetails =
                SourceSubjectDetails(SourceSubject(subjectId, subjectId), emptyList())

            override suspend fun resolve(request: SourceResolveRequest): ResolvedMedia =
                ResolvedMedia("id", "https://example.com/v.m3u8", ResolvedMediaFormat.HLS)

            override fun close() = Unit
        }

        assertNull(plugin.browseHome())
        assertTrue(plugin.listCategories().isEmpty())
        assertNull(plugin.browse(SourceBrowseRequest()))
    }
}
