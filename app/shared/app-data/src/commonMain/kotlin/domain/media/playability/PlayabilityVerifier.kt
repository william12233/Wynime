package com.wynime.app.domain.media.playability

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.isLocalCache
import com.wynime.datasources.api.source.MediaSourceKind
import com.wynime.datasources.api.topic.ResourceLocation
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.platform.currentTimeMillis
import kotlin.random.Random

/**
 * Background L3 verification for selector candidates. Owned by the episode
 * selection session scope: cancelling the scope cancels verification, and a
 * generation bump (episode change) drops pending work so late results cannot
 * pollute the next episode. Manual selection is never blocked by this class;
 * the playback path joins the single-flight deferred instead of re-resolving.
 */
class PlayabilityVerifier(
    private val scope: CoroutineScope,
    private val resolveStream: suspend (Media) -> VerifiedStream,
    private val prober: StreamProber,
    private val clock: () -> Long = ::currentTimeMillis,
    private val jitterMillis: () -> Long = { Random.nextLong(0, 300) },
) {
    private val _states = MutableStateFlow<Map<String, PlayabilityState>>(emptyMap())
    val states: StateFlow<Map<String, PlayabilityState>> = _states.asStateFlow()

    private val lock = SynchronizedObject()
    private val jobs = HashMap<String, Deferred<PlayabilityState>>()
    private val pluginSemaphores = HashMap<String, Semaphore>()
    private val hostSemaphores = HashMap<String, Semaphore>()
    private val hostCooldownUntil = HashMap<String, Long>()
    private var generation = 0

    private val globalSemaphore = Semaphore(MAX_GLOBAL_CONCURRENT)
    private val webExtractionSemaphore = Semaphore(MAX_WEB_EXTRACTION_CONCURRENT)

    fun stateOf(mediaId: String): PlayabilityState? = _states.value[mediaId]

    /**
     * Queues candidates for verification in the given order (callers sort by
     * preference/tier/match quality). Already-known fresh results are kept.
     */
    fun submit(candidates: List<Media>) {
        for (candidate in candidates) {
            ensureVerification(candidate)
        }
    }

    /** Single-flight: concurrent callers share one resolve+probe. */
    fun ensureVerification(candidate: Media): Deferred<PlayabilityState> {
        val mediaId = candidate.mediaId
        PlayabilityCache.getFresh(mediaId, clock())?.let { cached ->
            _states.update { it + (mediaId to cached) }
            return CompletableDeferred(cached)
        }
        synchronized(lock) {
            jobs[mediaId]?.let { return it }
            val gen = generation
            _states.update { it + (mediaId to PlayabilityState.Checking) }
            val deferred = scope.async {
                try {
                    verify(candidate, gen)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    PlayabilityState.Unknown(PlayabilityFailureReason.Unknown)
                }
            }
            jobs[mediaId] = deferred
            PlayabilityCache.registerInFlight(mediaId, deferred)
            scope.launch {
                try {
                    val result = deferred.await()
                    synchronized(lock) {
                        if (gen == generation) {
                            _states.update { it + (mediaId to result) }
                        }
                    }
                } catch (_: CancellationException) {
                    // Generation bump or session end: drop silently.
                } finally {
                    synchronized(lock) {
                        if (jobs[mediaId] === deferred) jobs.remove(mediaId)
                    }
                    PlayabilityCache.unregisterInFlight(mediaId, deferred)
                }
            }
            return deferred
        }
    }

    suspend fun awaitState(candidate: Media): PlayabilityState = ensureVerification(candidate).await()

    /** Raises a candidate to the front by starting (or joining) its verification now. */
    fun prioritize(candidate: Media) {
        ensureVerification(candidate)
    }

    fun markPlaybackFailed(mediaId: String, reason: PlayabilityFailureReason = PlayabilityFailureReason.SegmentDead) {
        PlayabilityCache.markPlaybackFailed(mediaId, reason, clock())
        _states.update { it + (mediaId to PlayabilityState.Failed(reason)) }
    }

    /** Episode changed: cancel pending verification and forget checking states. */
    fun newGeneration() {
        val pending: List<Deferred<PlayabilityState>>
        synchronized(lock) {
            generation++
            pending = jobs.values.toList()
            jobs.clear()
            _states.value = _states.value.filterValues { it is PlayabilityState.Verified }
        }
        pending.forEach { it.cancel() }
    }

    fun cancelAll() {
        val pending: List<Deferred<PlayabilityState>>
        synchronized(lock) {
            generation++
            pending = jobs.values.toList()
            jobs.clear()
        }
        pending.forEach { it.cancel() }
    }

    private suspend fun verify(candidate: Media, gen: Int): PlayabilityState {
        if (candidate.isLocalCache() || candidate.kind == MediaSourceKind.LocalCache) {
            val state = PlayabilityState.Verified(
                VerifiedStream(uri = candidate.download.uri, isLocal = true),
                clock(),
            )
            PlayabilityCache.put(candidate.mediaId, state, PlayabilityCache.ttlFor(state, clock()), clock())
            return state
        }
        val isWebExtraction = candidate.download is ResourceLocation.WebVideo
        val budgetMillis = if (isWebExtraction) WEB_BUDGET_MILLIS else BUDGET_MILLIS
        val result = withTimeoutOrNull(budgetMillis) {
            globalSemaphore.withPermit {
                pluginSemaphore(candidate.mediaSourceId).withPermit {
                    delay(jitterMillis())
                    verifyWithForbiddenRetry(candidate, isWebExtraction)
                }
            }
        } ?: PlayabilityState.Unknown(PlayabilityFailureReason.Timeout)
        if (gen == synchronized(lock) { generation }) {
            PlayabilityCache.put(
                candidate.mediaId, result, PlayabilityCache.ttlFor(result, clock()), clock(),
            )
        }
        logger.info {
            "source_trace phase=PLAYABILITY_PROBE mediaSource=${candidate.mediaSourceId} " +
                "state=${result::class.simpleName}"
        }
        return result
    }

    private suspend fun verifyWithForbiddenRetry(
        candidate: Media,
        isWebExtraction: Boolean,
    ): PlayabilityState {
        var attempt = 0
        while (true) {
            attempt++
            val stream = try {
                if (isWebExtraction) {
                    webExtractionSemaphore.withPermit { resolveStream(candidate) }
                } else {
                    resolveStream(candidate)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PlayabilityResolveException) {
                return when (e.reason) {
                    PlayabilityFailureReason.Timeout,
                    PlayabilityFailureReason.RateLimited,
                    PlayabilityFailureReason.ServerError,
                    PlayabilityFailureReason.Challenge,
                    -> PlayabilityState.Unknown(e.reason)
                    else -> PlayabilityState.Failed(e.reason)
                }
            } catch (e: Throwable) {
                return PlayabilityState.Failed(PlayabilityFailureReason.ResolveFailed)
            }
            if (stream.isLocal) {
                return PlayabilityState.Verified(stream, clock())
            }
            val host = hostOf(stream.uri)
            if (host != null) {
                val cooldownUntil = synchronized(lock) { hostCooldownUntil[host] ?: 0L }
                if (clock() < cooldownUntil) {
                    return PlayabilityState.Unknown(PlayabilityFailureReason.RateLimited)
                }
            }
            val outcome = if (host != null) {
                hostSemaphore(host).withPermit { prober.probe(stream) }
            } else {
                prober.probe(stream)
            }
            when (outcome) {
                is ProbeOutcome.Verified -> return PlayabilityState.Verified(
                    stream.copy(isLive = stream.isLive || outcome.isLive),
                    clock(),
                )
                is ProbeOutcome.Failed -> return PlayabilityState.Failed(outcome.reason)
                is ProbeOutcome.Unknown -> {
                    if (outcome.reason == PlayabilityFailureReason.RateLimited) {
                        val cooldownHost = outcome.host ?: host
                        if (cooldownHost != null) {
                            val cooldown = (outcome.retryAfterMillis ?: RATE_LIMIT_COOLDOWN_MILLIS)
                                .coerceIn(RATE_LIMIT_COOLDOWN_MILLIS, MAX_RATE_LIMIT_COOLDOWN_MILLIS)
                            synchronized(lock) {
                                hostCooldownUntil[cooldownHost] = clock() + cooldown
                            }
                        }
                        return PlayabilityState.Unknown(PlayabilityFailureReason.RateLimited)
                    }
                    // 403 usually means an expired token or missing headers:
                    // re-resolve once for a fresh URL before giving up.
                    if (outcome.reason == PlayabilityFailureReason.HttpForbidden && attempt == 1) {
                        continue
                    }
                    return PlayabilityState.Unknown(outcome.reason)
                }
            }
        }
    }

    private fun pluginSemaphore(mediaSourceId: String): Semaphore = synchronized(lock) {
        pluginSemaphores.getOrPut(mediaSourceId) { Semaphore(MAX_PER_PLUGIN_CONCURRENT) }
    }

    private fun hostSemaphore(host: String): Semaphore = synchronized(lock) {
        hostSemaphores.getOrPut(host) { Semaphore(MAX_PER_HOST_CONCURRENT) }
    }

    companion object {
        const val MAX_GLOBAL_CONCURRENT = 4
        const val MAX_PER_HOST_CONCURRENT = 2
        const val MAX_PER_PLUGIN_CONCURRENT = 2
        const val MAX_WEB_EXTRACTION_CONCURRENT = 2
        const val BUDGET_MILLIS = 8_000L
        const val WEB_BUDGET_MILLIS = 12_000L
        const val RATE_LIMIT_COOLDOWN_MILLIS = 60_000L
        const val MAX_RATE_LIMIT_COOLDOWN_MILLIS = 5 * 60_000L
        private val logger = logger<PlayabilityVerifier>()
    }
}
