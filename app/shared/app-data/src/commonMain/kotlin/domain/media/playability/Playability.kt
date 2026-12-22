package com.wynime.app.domain.media.playability

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Deferred
import com.wynime.utils.platform.currentTimeMillis

enum class StreamFormat { HLS, MP4, UNKNOWN }

enum class PlayabilityFailureReason {
    HttpForbidden,
    HttpNotFound,
    RateLimited,
    Timeout,
    ServerError,
    Challenge,
    BadManifest,
    SegmentDead,
    UnsupportedFormat,
    ResolveFailed,
    NoEpisode,
    Unknown,
}

/**
 * A stream URL obtained by resolving a candidate, together with the exact
 * headers playback must use. Probing and playback share this object so the
 * probe result describes the same request playback will make.
 */
data class VerifiedStream(
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
    val format: StreamFormat = StreamFormat.UNKNOWN,
    val expiresAtMillis: Long? = null,
    val isLive: Boolean = false,
    /** Local cache/file candidates need no network probe. */
    val isLocal: Boolean = false,
)

sealed interface PlayabilityState {
    data object Checking : PlayabilityState

    data class Verified(
        val stream: VerifiedStream,
        val verifiedAtMillis: Long,
    ) : PlayabilityState

    /** Not proven playable and not proven dead (timeout, rate limit, unextracted WEB, ...). */
    data class Unknown(val reason: PlayabilityFailureReason) : PlayabilityState

    /** Definitively unplayable right now (404, bad manifest, dead segment, resolve failure). */
    data class Failed(val reason: PlayabilityFailureReason) : PlayabilityState
}

class PlayabilityResolveException(
    val reason: PlayabilityFailureReason,
    cause: Throwable? = null,
) : Exception("Playability resolve failed: $reason", cause)

/**
 * Process-wide in-memory playability cache keyed by mediaId. Signed URLs are
 * never persisted or uploaded; entries only live for their TTL.
 */
object PlayabilityCache {
    private data class Entry(
        val state: PlayabilityState,
        val expiresAtMillis: Long,
    )

    private val lock = SynchronizedObject()
    private val entries = HashMap<String, Entry>()
    private val inFlight = HashMap<String, Deferred<PlayabilityState>>()

    fun getFresh(mediaId: String, nowMillis: Long = currentTimeMillis()): PlayabilityState? = synchronized(lock) {
        val entry = entries[mediaId] ?: return@synchronized null
        if (nowMillis >= entry.expiresAtMillis) {
            entries.remove(mediaId)
            null
        } else {
            entry.state
        }
    }

    fun put(mediaId: String, state: PlayabilityState, ttlMillis: Long, nowMillis: Long = currentTimeMillis()) {
        if (ttlMillis <= 0) return
        synchronized(lock) {
            entries[mediaId] = Entry(state, nowMillis + ttlMillis)
        }
    }

    /** Playback failure is stronger evidence than a probe: negative-cache immediately. */
    fun markPlaybackFailed(
        mediaId: String,
        reason: PlayabilityFailureReason = PlayabilityFailureReason.SegmentDead,
        nowMillis: Long = currentTimeMillis(),
    ) {
        put(mediaId, PlayabilityState.Failed(reason), NEGATIVE_TTL_NOT_FOUND_MILLIS, nowMillis)
    }

    internal fun registerInFlight(mediaId: String, deferred: Deferred<PlayabilityState>) {
        synchronized(lock) { inFlight[mediaId] = deferred }
    }

    internal fun unregisterInFlight(mediaId: String, deferred: Deferred<PlayabilityState>) {
        synchronized(lock) {
            if (inFlight[mediaId] === deferred) inFlight.remove(mediaId)
        }
    }

    /** Lets the playback path join an in-progress verification instead of resolving twice. */
    fun inFlight(mediaId: String): Deferred<PlayabilityState>? = synchronized(lock) { inFlight[mediaId] }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            inFlight.clear()
        }
    }

    const val VERIFIED_TTL_MILLIS: Long = 5 * 60 * 1000L
    const val VERIFIED_MAX_TTL_MILLIS: Long = 15 * 60 * 1000L
    const val VERIFIED_LIVE_TTL_MILLIS: Long = 60 * 1000L
    const val NEGATIVE_TTL_NOT_FOUND_MILLIS: Long = 2 * 60 * 1000L
    const val NEGATIVE_TTL_FORBIDDEN_MILLIS: Long = 60 * 1000L
    const val NEGATIVE_TTL_TRANSIENT_MILLIS: Long = 30 * 1000L

    /** TTL for a finished verification, following the probe cache policy. */
    fun ttlFor(state: PlayabilityState, nowMillis: Long = currentTimeMillis()): Long = when (state) {
        is PlayabilityState.Verified -> {
            val stream = state.stream
            when {
                stream.isLocal -> VERIFIED_MAX_TTL_MILLIS
                stream.isLive -> VERIFIED_LIVE_TTL_MILLIS
                stream.expiresAtMillis != null ->
                    (stream.expiresAtMillis - nowMillis - 30_000L).coerceIn(0L, VERIFIED_MAX_TTL_MILLIS)
                else -> VERIFIED_TTL_MILLIS
            }
        }
        is PlayabilityState.Failed -> when (state.reason) {
            PlayabilityFailureReason.HttpNotFound -> NEGATIVE_TTL_NOT_FOUND_MILLIS
            PlayabilityFailureReason.HttpForbidden -> NEGATIVE_TTL_FORBIDDEN_MILLIS
            else -> NEGATIVE_TTL_NOT_FOUND_MILLIS
        }
        is PlayabilityState.Unknown -> when (state.reason) {
            PlayabilityFailureReason.HttpForbidden -> NEGATIVE_TTL_FORBIDDEN_MILLIS
            else -> NEGATIVE_TTL_TRANSIENT_MILLIS
        }
        PlayabilityState.Checking -> 0L
    }
}
