package com.wynime.app.domain.media.playability

import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.retry
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import com.wynime.app.domain.foundation.HttpClientProvider
import com.wynime.app.domain.foundation.ScopedHttpClientUserAgent
import com.wynime.app.domain.foundation.get
import com.wynime.utils.httpdownloader.m3u.DefaultM3u8Parser
import com.wynime.utils.httpdownloader.m3u.M3u8Playlist
import com.wynime.utils.ktor.UrlHelpers
import com.wynime.utils.logging.info
import com.wynime.utils.ktor.ScopedHttpClient
import com.wynime.utils.logging.logger
import com.wynime.utils.platform.currentTimeMillis

sealed interface ProbeOutcome {
    data class Verified(val isLive: Boolean = false, val detectedFormat: StreamFormat? = null) : ProbeOutcome

    data class Unknown(
        val reason: PlayabilityFailureReason,
        val retryAfterMillis: Long? = null,
        val host: String? = null,
    ) : ProbeOutcome

    data class Failed(val reason: PlayabilityFailureReason) : ProbeOutcome
}

/** L3 probe: resolve output is only playable once real media bytes answer. */
interface StreamProber {
    suspend fun probe(stream: VerifiedStream): ProbeOutcome
}

internal fun classifyHttpStatus(status: Int): ProbeOutcome? = when {
    status in 200..299 -> null
    status == 401 || status == 403 -> ProbeOutcome.Unknown(PlayabilityFailureReason.HttpForbidden)
    status == 404 || status == 410 -> ProbeOutcome.Failed(PlayabilityFailureReason.HttpNotFound)
    status == 429 -> ProbeOutcome.Unknown(PlayabilityFailureReason.RateLimited)
    status in 500..599 -> ProbeOutcome.Unknown(PlayabilityFailureReason.ServerError)
    status in 400..499 -> ProbeOutcome.Failed(PlayabilityFailureReason.HttpNotFound)
    else -> ProbeOutcome.Unknown(PlayabilityFailureReason.Unknown)
}

internal fun hostOf(uri: String): String? =
    uri.substringAfter("://", "").substringBefore('/').substringBefore('?')
        .substringAfter('@').substringBefore(':').takeIf { it.isNotEmpty() }

internal fun isTsSegment(bytes: ByteArray): Boolean {
    if (bytes.size < 189) return bytes.isNotEmpty() && bytes[0] == 0x47.toByte()
    return bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte() &&
        (bytes.size <= 376 || bytes[376] == 0x47.toByte())
}

internal fun isFmp4(bytes: ByteArray): Boolean {
    if (bytes.size < 8) return false
    val box = bytes.decodeToString(4, 8)
    return box == "ftyp" || box == "styp" || box == "moof" || box == "free" || box == "skip"
}

internal fun looksLikeHtml(bytes: ByteArray): Boolean {
    val head = bytes.decodeToString(0, minOf(bytes.size, 64)).trimStart()
    return head.startsWith("<")
}

class KtorStreamProber private constructor(
    private val clientSupplier: () -> ScopedHttpClient,
) : StreamProber {
    constructor(httpClientProvider: HttpClientProvider) : this(
        { httpClientProvider.get(ScopedHttpClientUserAgent.BROWSER) },
    )

    internal constructor(client: ScopedHttpClient) : this({ client })
    private data class Fetched(
        val status: Int,
        val bytes: ByteArray,
        val finalUrl: String,
        val retryAfterMillis: Long?,
    )

    override suspend fun probe(stream: VerifiedStream): ProbeOutcome {
        if (stream.isLocal) return ProbeOutcome.Verified()
        val started = currentTimeMillisCompat()
        val outcome = try {
            when (stream.format) {
                StreamFormat.HLS -> probeHls(stream, stream.uri, depth = 0)
                StreamFormat.MP4 -> probeMp4(stream)
                StreamFormat.UNKNOWN -> probeUnknown(stream)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Network-layer failures are transient evidence, not proof of death.
            ProbeOutcome.Unknown(PlayabilityFailureReason.Unknown)
        }
        logger.info {
            "source_trace phase=PLAYABILITY_PROBE host=${hostOf(stream.uri)} format=${stream.format} " +
                "outcome=${outcome::class.simpleName} elapsed_ms=${currentTimeMillisCompat() - started}"
        }
        return outcome
    }

    private suspend fun probeUnknown(stream: VerifiedStream): ProbeOutcome {
        val fetched = fetch(stream.uri, stream.headers, SEGMENT_READ_LIMIT, rangeEnd = SEGMENT_READ_LIMIT - 1L)
            ?: return ProbeOutcome.Unknown(PlayabilityFailureReason.Timeout)
        classifyHttpStatus(fetched.status)?.let { return it.withHost(stream.uri, fetched) }
        val text = fetched.bytes.decodeToString(0, minOf(fetched.bytes.size, 64)).trimStart()
        return when {
            text.startsWith("#EXTM3U") -> probeHls(stream, stream.uri, depth = 0)
            isFmp4(fetched.bytes) -> ProbeOutcome.Verified(detectedFormat = StreamFormat.MP4)
            isTsSegment(fetched.bytes) -> ProbeOutcome.Verified(detectedFormat = StreamFormat.HLS)
            looksLikeHtml(fetched.bytes) -> ProbeOutcome.Unknown(PlayabilityFailureReason.Challenge)
            else -> ProbeOutcome.Unknown(PlayabilityFailureReason.UnsupportedFormat)
        }
    }

    private suspend fun probeMp4(stream: VerifiedStream): ProbeOutcome {
        val fetched = fetch(stream.uri, stream.headers, SEGMENT_READ_LIMIT, rangeEnd = SEGMENT_READ_LIMIT - 1L)
            ?: return ProbeOutcome.Unknown(PlayabilityFailureReason.Timeout)
        classifyHttpStatus(fetched.status)?.let { return it.withHost(stream.uri, fetched) }
        return when {
            isFmp4(fetched.bytes) -> ProbeOutcome.Verified()
            looksLikeHtml(fetched.bytes) -> ProbeOutcome.Failed(PlayabilityFailureReason.BadManifest)
            else -> ProbeOutcome.Failed(PlayabilityFailureReason.UnsupportedFormat)
        }
    }

    private suspend fun probeHls(stream: VerifiedStream, playlistUrl: String, depth: Int): ProbeOutcome {
        val fetched = fetch(playlistUrl, stream.headers, PLAYLIST_READ_LIMIT, rangeEnd = null)
            ?: return ProbeOutcome.Unknown(PlayabilityFailureReason.Timeout)
        classifyHttpStatus(fetched.status)?.let { return it.withHost(playlistUrl, fetched) }
        val content = fetched.bytes.decodeToString()
        if (!content.trimStart().startsWith("#EXTM3U")) {
            return if (looksLikeHtml(fetched.bytes)) {
                ProbeOutcome.Failed(PlayabilityFailureReason.BadManifest)
            } else {
                ProbeOutcome.Failed(PlayabilityFailureReason.BadManifest)
            }
        }
        val playlist = try {
            DefaultM3u8Parser.parse(content, fetched.finalUrl)
        } catch (e: Throwable) {
            return ProbeOutcome.Failed(PlayabilityFailureReason.BadManifest)
        }
        return when (playlist) {
            is M3u8Playlist.MasterPlaylist -> {
                if (depth >= 2) return ProbeOutcome.Failed(PlayabilityFailureReason.BadManifest)
                val variants = playlist.variants
                if (variants.isEmpty()) return ProbeOutcome.Failed(PlayabilityFailureReason.BadManifest)
                // Median bandwidth: cheapest variant can hide a broken high tier,
                // the highest costs the most bytes to sample.
                val sorted = variants.sortedBy { it.bandwidth }
                val variant = sorted[sorted.size / 2]
                probeHls(stream, variant.uri, depth + 1)
            }
            is M3u8Playlist.MediaPlaylist -> probeMediaPlaylist(stream, playlist, content, fetched.finalUrl)
        }
    }

    private suspend fun probeMediaPlaylist(
        stream: VerifiedStream,
        playlist: M3u8Playlist.MediaPlaylist,
        rawContent: String,
        playlistUrl: String,
    ): ProbeOutcome {
        val segments = playlist.segments
        if (segments.isEmpty()) return ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
        val isLive = !playlist.isEndlist
        // Live edge segments may not be published yet; sample slightly behind it.
        val segment = if (isLive && segments.size > 3) segments[segments.size - 3] else segments.first()

        segment.encryption?.let { encryption ->
            val method = encryption.method.uppercase()
            if (method != "NONE" && method != "AES-128") {
                return ProbeOutcome.Failed(PlayabilityFailureReason.UnsupportedFormat)
            }
            if (method == "AES-128") {
                val keyUrl = encryption.uri.takeIf { it.isNotBlank() }
                    ?: return ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
                val key = fetch(keyUrl, stream.headers, KEY_READ_LIMIT, rangeEnd = null)
                    ?: return ProbeOutcome.Unknown(PlayabilityFailureReason.Timeout)
                classifyHttpStatus(key.status)?.let {
                    return if (it is ProbeOutcome.Unknown && it.reason == PlayabilityFailureReason.HttpForbidden) {
                        it.withHost(keyUrl, key)
                    } else {
                        ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
                    }
                }
                if (key.bytes.size != 16) return ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
            }
        }

        extractMapUri(rawContent)?.let { mapUri ->
            val absolute = UrlHelpers.computeAbsoluteUrlOrNull(playlistUrl, mapUri) ?: mapUri
            val init = fetch(absolute, stream.headers, SEGMENT_READ_LIMIT, rangeEnd = SEGMENT_READ_LIMIT - 1L)
                ?: return ProbeOutcome.Unknown(PlayabilityFailureReason.Timeout)
            classifyHttpStatus(init.status)?.let { return it.withHost(absolute, init) }
            if (!isFmp4(init.bytes) && !isTsSegment(init.bytes)) {
                return ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
            }
        }

        val byteRange = segment.byteRange
        val rangeEnd = if (byteRange != null) {
            val start = byteRange.offset ?: 0L
            start + minOf(byteRange.length, SEGMENT_READ_LIMIT.toLong()) - 1
        } else {
            SEGMENT_READ_LIMIT - 1L
        }
        val rangeStart = byteRange?.offset ?: 0L
        val fetched = fetch(segment.uri, stream.headers, SEGMENT_READ_LIMIT, rangeStart = rangeStart, rangeEnd = rangeEnd)
            ?: return ProbeOutcome.Unknown(PlayabilityFailureReason.Timeout)
        classifyHttpStatus(fetched.status)?.let { return it.withHost(segment.uri, fetched) }
        val encrypted = segment.encryption?.method?.uppercase() == "AES-128"
        return when {
            encrypted -> if (fetched.bytes.isNotEmpty()) {
                ProbeOutcome.Verified(isLive)
            } else {
                ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
            }
            isTsSegment(fetched.bytes) || isFmp4(fetched.bytes) -> ProbeOutcome.Verified(isLive)
            looksLikeHtml(fetched.bytes) -> ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
            else -> ProbeOutcome.Failed(PlayabilityFailureReason.SegmentDead)
        }
    }

    private fun extractMapUri(content: String): String? {
        for (line in content.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXT-X-MAP:")) {
                val match = MAP_URI_REGEX.find(trimmed) ?: return null
                return match.groupValues[1]
            }
        }
        return null
    }

    private fun ProbeOutcome.withHost(url: String, fetched: Fetched): ProbeOutcome =
        if (this is ProbeOutcome.Unknown) {
            copy(host = hostOf(url), retryAfterMillis = fetched.retryAfterMillis ?: retryAfterMillis)
        } else {
            this
        }

    private suspend fun fetch(
        url: String,
        headers: Map<String, String>,
        maxBytes: Int,
        rangeStart: Long = 0L,
        rangeEnd: Long?,
    ): Fetched? {
        return withTimeoutOrNull(REQUEST_TIMEOUT_MILLIS) {
            clientSupplier().use {
                prepareGet(url) {
                    expectSuccess = false
                    retry { noRetry() }
                    headers.forEach { (name, value) -> header(name, value) }
                    if (rangeEnd != null) {
                        header(HttpHeaders.Range, "bytes=$rangeStart-$rangeEnd")
                    }
                }.execute { response ->
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(16 * 1024)
                    var collected = ByteArray(0)
                    while (collected.size < maxBytes) {
                        val read = channel.readAvailable(
                            buffer, 0, minOf(buffer.size, maxBytes - collected.size),
                        )
                        if (read < 0) break
                        if (read == 0) continue
                        collected += buffer.copyOf(read)
                    }
                    Fetched(
                        status = response.status.value,
                        bytes = collected,
                        finalUrl = response.call.request.url.toString(),
                        retryAfterMillis = response.headers[HttpHeaders.RetryAfter]
                            ?.toLongOrNull()?.times(1000L),
                    )
                }
            }
        }
    }

    private companion object {
        val logger = logger<KtorStreamProber>()
        const val PLAYLIST_READ_LIMIT = 512 * 1024
        const val SEGMENT_READ_LIMIT = 64 * 1024
        const val KEY_READ_LIMIT = 1024
        const val REQUEST_TIMEOUT_MILLIS = 5_000L
        val MAP_URI_REGEX = Regex("""URI="([^"]+)"""")
    }
}

private fun currentTimeMillisCompat(): Long = currentTimeMillis()
