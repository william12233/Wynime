package com.wynime.app.domain.media.playability

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import com.wynime.app.domain.media.createTestDefaultMedia
import com.wynime.app.domain.media.createTestMediaProperties
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.source.MediaSourceKind
import com.wynime.datasources.api.source.MediaSourceLocation
import com.wynime.datasources.api.topic.EpisodeRange
import com.wynime.datasources.api.topic.ResourceLocation
import com.wynime.utils.ktor.asScopedHttpClient
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayabilityTest {
    @BeforeTest
    fun clearCache() = PlayabilityCache.clear()

    private fun media(id: String, source: String = "src-$id") = createTestDefaultMedia(
        mediaId = id,
        mediaSourceId = source,
        originalUrl = "https://example.com/$id",
        download = ResourceLocation.HttpStreamingFile("https://cdn.example.com/$id.m3u8"),
        originalTitle = "title $id",
        publishedTime = 1,
        properties = createTestMediaProperties(),
        episodeRange = EpisodeRange.single(EpisodeSort(1)),
        location = MediaSourceLocation.Online,
        kind = MediaSourceKind.WEB,
    )

    @Test
    fun playbackFailureOverridesPendingVerification() = runTest {
        val gate = CompletableDeferred<Unit>()
        val verifier = PlayabilityVerifier(
            scope = backgroundScope,
            resolveStream = {
                gate.await()
                VerifiedStream("https://cdn.example.com/a.m3u8", format = StreamFormat.HLS)
            },
            prober = object : StreamProber {
                override suspend fun probe(stream: VerifiedStream) = ProbeOutcome.Verified()
            },
            jitterMillis = { 0 },
        )
        val candidate = media("dead")
        verifier.submit(listOf(candidate))
        runCurrent()
        verifier.markPlaybackFailed(candidate.mediaId)
        gate.complete(Unit)
        runCurrent()
        val failed = PlayabilityState.Failed(PlayabilityFailureReason.SegmentDead)
        assertEquals(failed, verifier.stateOf(candidate.mediaId))
        assertEquals(failed, PlayabilityCache.getFresh(candidate.mediaId))
    }

    @Test
    fun panelLimitsWebExtractionUntilClosed() = runTest {
        val gate = CompletableDeferred<Unit>()
        var started = 0
        val verifier = PlayabilityVerifier(
            scope = backgroundScope,
            resolveStream = {
                started++
                gate.await()
                VerifiedStream("https://cdn.example.com/a.m3u8", format = StreamFormat.HLS)
            },
            prober = object : StreamProber {
                override suspend fun probe(stream: VerifiedStream) = ProbeOutcome.Verified()
            },
            jitterMillis = { 0 },
        )
        val candidates = listOf("a", "b", "c").map {
            media(it).copy(download = ResourceLocation.WebVideo("https://example.com/$it"))
        }
        verifier.panelVisibilityChanged(true)
        verifier.submit(candidates)
        assertEquals(candidates.associate { it.mediaId to PlayabilityState.Checking }, verifier.states.value)
        runCurrent()
        assertEquals(1, started)
        verifier.panelVisibilityChanged(false)
        runCurrent()
        assertEquals(2, started)
        gate.complete(Unit)
        runCurrent()
        assertEquals(3, started)
    }

    private fun tsSegment(): ByteArray {
        val bytes = ByteArray(564)
        bytes[0] = 0x47; bytes[188] = 0x47; bytes[376] = 0x47
        return bytes
    }

    private fun TestScope.prober(handler: (String) -> Pair<HttpStatusCode, ByteArray>): KtorStreamProber {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val (status, body) = handler(request.url.encodedPath)
                    respond(body, status, headersOf("Content-Type", "application/octet-stream"))
                }
            }
        }
        return KtorStreamProber(client.asScopedHttpClient())
    }

    @Test
    fun `hls master variant segment verified`() = runTest {
        val prober = prober { path ->
            when (path) {
                "/master.m3u8" -> HttpStatusCode.OK to
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow.m3u8\n".encodeToByteArray()
                "/low.m3u8" -> HttpStatusCode.OK to
                    "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg1.ts\n#EXT-X-ENDLIST\n".encodeToByteArray()
                "/seg1.ts" -> HttpStatusCode.OK to tsSegment()
                else -> HttpStatusCode.NotFound to ByteArray(0)
            }
        }
        val outcome = prober.probe(
            VerifiedStream("https://cdn.example.com/master.m3u8", format = StreamFormat.HLS),
        )
        assertIs<ProbeOutcome.Verified>(outcome)
    }

    @Test
    fun `hls segment 404 failed and html playlist failed`() = runTest {
        val deadSegment = prober { path ->
            when (path) {
                "/a.m3u8" -> HttpStatusCode.OK to
                    "#EXTM3U\n#EXTINF:6,\nseg.ts\n#EXT-X-ENDLIST\n".encodeToByteArray()
                else -> HttpStatusCode.NotFound to ByteArray(0)
            }
        }
        assertIs<ProbeOutcome.Failed>(
            deadSegment.probe(VerifiedStream("https://cdn.example.com/a.m3u8", format = StreamFormat.HLS)),
        )
        val html = prober { HttpStatusCode.OK to "<html>challenge</html>".encodeToByteArray() }
        assertIs<ProbeOutcome.Failed>(
            html.probe(VerifiedStream("https://cdn.example.com/a.m3u8", format = StreamFormat.HLS)),
        )
    }

    @Test
    fun `mp4 ftyp verified html failed unknown classified`() = runTest {
        val ftyp = byteArrayOf(0, 0, 0, 24) + "ftypisom".encodeToByteArray() + ByteArray(16)
        val mp4 = prober { HttpStatusCode.OK to ftyp }
        assertIs<ProbeOutcome.Verified>(
            mp4.probe(VerifiedStream("https://cdn.example.com/v.mp4", format = StreamFormat.MP4)),
        )
        val unknown = mp4.probe(VerifiedStream("https://cdn.example.com/v", format = StreamFormat.UNKNOWN))
        assertEquals(StreamFormat.MP4, assertIs<ProbeOutcome.Verified>(unknown).detectedFormat)
        val html = prober { HttpStatusCode.OK to "<html></html>".encodeToByteArray() }
        assertIs<ProbeOutcome.Failed>(
            html.probe(VerifiedStream("https://cdn.example.com/v.mp4", format = StreamFormat.MP4)),
        )
    }

    @Test
    fun `http status classification`() {
        assertIs<ProbeOutcome.Unknown>(classifyHttpStatus(403))
        assertIs<ProbeOutcome.Unknown>(classifyHttpStatus(429))
        assertIs<ProbeOutcome.Unknown>(classifyHttpStatus(503))
        assertIs<ProbeOutcome.Failed>(classifyHttpStatus(404))
        assertNull(classifyHttpStatus(200))
    }

    @Test
    fun `verifier 403 re-resolves once then unknown`() = runTest {
        var resolves = 0
        val verifier = PlayabilityVerifier(
            scope = backgroundScope,
            resolveStream = {
                resolves++
                VerifiedStream("https://cdn.example.com/${it.mediaId}.m3u8", format = StreamFormat.HLS)
            },
            prober = object : StreamProber {
                override suspend fun probe(stream: VerifiedStream) =
                    ProbeOutcome.Unknown(PlayabilityFailureReason.HttpForbidden)
            },
            jitterMillis = { 0 },
        )
        val state = verifier.awaitState(media("a"))
        assertEquals(2, resolves)
        assertEquals(
            PlayabilityFailureReason.HttpForbidden,
            assertIs<PlayabilityState.Unknown>(state).reason,
        )
    }

    @Test
    fun `verifier 429 cools down host`() = runTest {
        var probes = 0
        val verifier = PlayabilityVerifier(
            scope = backgroundScope,
            resolveStream = {
                VerifiedStream("https://cdn.example.com/${it.mediaId}.m3u8", format = StreamFormat.HLS)
            },
            prober = object : StreamProber {
                override suspend fun probe(stream: VerifiedStream): ProbeOutcome {
                    probes++
                    return ProbeOutcome.Unknown(
                        PlayabilityFailureReason.RateLimited, host = "cdn.example.com",
                    )
                }
            },
            jitterMillis = { 0 },
        )
        assertIs<PlayabilityState.Unknown>(verifier.awaitState(media("a")))
        assertIs<PlayabilityState.Unknown>(verifier.awaitState(media("b")))
        assertEquals(1, probes)
    }

    @Test
    fun `single flight shares one resolve`() = runTest {
        var resolves = 0
        val gate = CompletableDeferred<Unit>()
        val verifier = PlayabilityVerifier(
            scope = backgroundScope,
            resolveStream = {
                resolves++
                gate.await()
                VerifiedStream("https://cdn.example.com/a.m3u8", format = StreamFormat.HLS)
            },
            prober = object : StreamProber {
                override suspend fun probe(stream: VerifiedStream) = ProbeOutcome.Verified()
            },
            jitterMillis = { 0 },
        )
        val candidate = media("a")
        val first = async { verifier.awaitState(candidate) }
        val second = async { verifier.awaitState(candidate) }
        runCurrent()
        assertEquals(PlayabilityState.Checking, verifier.stateOf("a"))
        gate.complete(Unit)
        assertIs<PlayabilityState.Verified>(first.await())
        assertIs<PlayabilityState.Verified>(second.await())
        assertEquals(1, resolves)
    }

    @Test
    fun `generation bump cancels pending and drops late result`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val verifier = PlayabilityVerifier(
            scope = backgroundScope,
            resolveStream = {
                gate.await()
                VerifiedStream("https://cdn.example.com/a.m3u8", format = StreamFormat.HLS)
            },
            prober = object : StreamProber {
                override suspend fun probe(stream: VerifiedStream) = ProbeOutcome.Verified()
            },
            jitterMillis = { 0 },
        )
        verifier.submit(listOf(media("a")))
        runCurrent()
        verifier.newGeneration()
        gate.complete(Unit)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(verifier.stateOf("a") !is PlayabilityState.Verified)
    }

    @Test
    fun `cache ttl and negative cache`() {
        val verified = PlayabilityState.Verified(
            VerifiedStream("https://cdn.example.com/a.m3u8", format = StreamFormat.HLS), 0,
        )
        PlayabilityCache.put("a", verified, PlayabilityCache.ttlFor(verified, 0), nowMillis = 0)
        assertEquals(verified, PlayabilityCache.getFresh("a", PlayabilityCache.VERIFIED_TTL_MILLIS - 1))
        assertNull(PlayabilityCache.getFresh("a", PlayabilityCache.VERIFIED_TTL_MILLIS + 1))
        PlayabilityCache.markPlaybackFailed("a", nowMillis = 0)
        assertIs<PlayabilityState.Failed>(PlayabilityCache.getFresh("a", 1_000))
    }
}
