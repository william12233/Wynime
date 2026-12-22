package com.wynime.app.data.repository.player

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.wynime.app.data.models.player.EpisodeHistory
import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.data.network.WynimePlaybackChange
import com.wynime.app.data.network.WynimePlaybackServerChange
import com.wynime.app.data.network.WynimePlaybackSyncRequest
import com.wynime.app.data.repository.Repository
import com.wynime.app.data.repository.sync.CloudSyncParticipantStatus
import com.wynime.app.data.repository.sync.CloudSyncPhase
import com.wynime.app.data.repository.sync.PeriodicSyncParticipant
import com.wynime.app.data.repository.sync.SyncBackoff
import com.wynime.utils.platform.currentTimeMillis
import com.wynime.app.data.repository.Repository
import com.wynime.app.data.repository.sync.CloudSyncParticipantStatus
import com.wynime.app.data.repository.sync.CloudSyncPhase
import com.wynime.app.data.repository.sync.PeriodicSyncParticipant
import com.wynime.app.data.repository.sync.SyncBackoff
import com.wynime.utils.platform.currentTimeMillisException
import com.wynime.app.data.repository.user.SettingsRepository
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.domain.session.AccountSessionManager
import com.wynime.app.domain.session.SessionEvent
import com.wynime.app.domain.session.SessionState
import com.wynime.app.domain.session.SessionStateProvider
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.logging.info
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class PlaybackHistorySyncer(
    private val repository: EpisodePlayHistoryRepository,
    private val cloudClient: WynimeCloudClient,
    private val tokenRepository: TokenRepository,
    private val settingsRepository: SettingsRepository,
    private val sessionStateProvider: SessionStateProvider,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineContext = Dispatchers.IO_,
    requestCooldown: Duration = 5.seconds,
    private val accounts: AccountSessionManager? = null,
) : Repository(), PeriodicSyncParticipant {
    private suspend fun syncToken(): String? =
        if (accounts != null) accounts.syncToken() else tokenRepository.currentSyncToken()

    private val syncMutex = Mutex()
    private val foreground = MutableStateFlow(false)
    private val appliedBatches = MutableStateFlow(0L)
    private val progressCheckpoint = MutableStateFlow<(suspend () -> Unit)?>(null)
    private val _syncStatus = MutableStateFlow(CloudSyncParticipantStatus())
    override val syncStatus: StateFlow<CloudSyncParticipantStatus> = _syncStatus.asStateFlow()
    private var consecutiveFailures = 0
    private var retryJob: Job? = null

    private val requestGate = LeadingTrailingSyncGate(
        scope = scope,
        cooldown = requestCooldown,
        task = { syncOnceCatching(pendingOnly = !foreground.value) },
    )

    fun start() {
        scope.launch(CoroutineName("PlaybackHistorySyncer.pendingCount")) {
            repository.pendingOpsFlow.collect { ops ->
                _syncStatus.value = _syncStatus.value.copy(
                    pendingCount = ops.size,
                    phase = when {
                        _syncStatus.value.phase == CloudSyncPhase.SYNCING ||
                            _syncStatus.value.phase == CloudSyncPhase.FAILED -> _syncStatus.value.phase
                        ops.isNotEmpty() -> CloudSyncPhase.PENDING
                        else -> CloudSyncPhase.SYNCED
                    },
                )
            }
        }
        scope.launch(CoroutineName("PlaybackHistorySyncer.session")) {
            combine(foreground, sessionStateProvider.stateFlow, tokenRepository.syncIdentity) { active, state, identity ->
                identity?.takeIf {
                    active && (it.startsWith("account:") || (state is SessionState.Valid && state.bangumiConnected))
                }
            }.distinctUntilChanged().collect { shouldPull ->
                if (shouldPull != null) requestSync()
            }
        }
        scope.launch(CoroutineName("PlaybackHistorySyncer.login")) {
            sessionStateProvider.eventFlow.collect { event ->
                if (event is SessionEvent.NewLogin && foreground.value) requestSync()
            }
        }
    }

    fun setForeground(active: Boolean) {
        foreground.value = active
    }

    override fun requestSync() {
        requestGate.request()
    }

    fun registerProgressCheckpoint(checkpoint: suspend () -> Unit): () -> Unit {
        progressCheckpoint.value = checkpoint
        return { progressCheckpoint.compareAndSet(checkpoint, null) }
    }

    suspend fun saveCurrentProgress() {
        progressCheckpoint.value?.invoke()
    }

    suspend fun flushPending() = syncOnceCatching(pendingOnly = true)

    suspend fun syncOnce() {
        _syncStatus.value = _syncStatus.value.copy(phase = CloudSyncPhase.SYNCING)
        try {
            if (syncOnce(pendingOnly = false)) markSyncSuccess() else markSyncIdle()
        } catch (e: Exception) {
            RepositoryException.wrapOrThrowCancellation(e)
            markSyncFailure(e)
            throw e
        }
    }

    suspend fun pullBeforePlayback() {
        withTimeoutOrNull(2_000L) { syncOnceCatching(pendingOnly = false) }
    }

    private suspend fun syncOnce(pendingOnly: Boolean): Boolean {
        val generation = appliedBatches.value
        syncMutex.withLock {
            val state = sessionStateProvider.stateFlow.first()
            if (tokenRepository.accountSave.first() == null &&
                (state !is SessionState.Valid || !state.bangumiConnected)) return@withLock false

            val cloudSessionToken = syncToken()?.takeIf(String::isNotBlank)
                ?: return@withLock false
            val accountKey = playbackAccountKey(tokenRepository.syncIdentity.first())
            if (accountKey != null) repository.adoptUnscopedRows(accountKey)
            // subjectId 為 null 的 Delete 永遠送不出去（本機專屬 record），直接清掉不卡佇列。
            val unsendable = repository.pendingOpsFlow.first()
                .filter { it is PlaybackHistoryPendingOp.Delete && it.subjectId == null }
            if (unsendable.isNotEmpty()) repository.deletePendingOps(unsendable.map { it.id })
            val pendingOps = repository.pendingOpsFlow.first()
                .filter { isVisibleForAccount(it.accountKey, accountKey) }
            val changes = pendingOps.latestPerIdentity().mapNotNull { it.toCloudChange() }
            if (changes.isEmpty() && (pendingOnly || appliedBatches.value != generation)) return@withLock false

            val storedCursor = repository.cursorForAccount(accountKey)
            var cursor = storedCursor.takeUnless { it >= LEGACY_TIMESTAMP_THRESHOLD } ?: 0L
            val deviceId = settingsRepository.deviceIdentitySettings.flow.first().deviceId
            for (batch in changes.chunked(MAX_CHANGES_PER_REQUEST).ifEmpty { listOf(emptyList()) }) {
                if (tokenRepository.currentSyncToken() != cloudSessionToken) return@withLock false
                val identities = batch.mapTo(HashSet()) { it.subjectId to it.episodeId }
                val response = withContext(ioDispatcher) {
                    cloudClient.syncPlayback(
                        sessionToken = cloudSessionToken,
                        request = WynimePlaybackSyncRequest(deviceId = deviceId, cursor = cursor, changes = batch),
                    )
                }
                if (tokenRepository.currentSyncToken() != cloudSessionToken) return@withLock false

                val rejected = rejectedPlaybackIdentities(
                    sent = batch.map { it.subjectId to it.episodeId },
                    accepted = response.accepted.map { it.subjectId to it.episodeId },
                    serverChanges = response.serverChanges.map { it.subjectId to it.episodeId },
                )
                val resolvedIdentities = identities - rejected.toSet()
                repository.applySyncResult(
                    sentPendingOpIds = pendingOps.filter {
                        (it.subjectId to it.episodeId) in resolvedIdentities &&
                            it.toCloudChange() != null
                    }.map { it.id },
                    records = response.serverChanges.map { it.toEpisodeHistory() },
                    nextSyncAtMillis = response.cursor,
                )
                cursor = response.cursor
                appliedBatches.value += 1
                if (rejected.isNotEmpty()) {
                    // 未被接受的 pending 保留並以失敗呈現，不靜默遺失。
                    throw IllegalStateException(
                        "播放同步有 ${rejected.size} 筆未被伺服器接受，已保留待傳",
                    )
                }
            }
            true
        }
    }

    private suspend fun syncOnceCatching(pendingOnly: Boolean) {
        _syncStatus.value = _syncStatus.value.copy(phase = CloudSyncPhase.SYNCING)
        try {
            if (syncOnce(pendingOnly)) markSyncSuccess() else markSyncIdle()
        } catch (e: Exception) {
            RepositoryException.wrapOrThrowCancellation(e)
            logger.info { "Failed to sync playback histories: ${e.message}" }
            markSyncFailure(e)
        }
    }

    private fun markSyncSuccess() {
        consecutiveFailures = 0
        retryJob?.cancel()
        retryJob = null
        _syncStatus.value = _syncStatus.value.copy(
            phase = if (_syncStatus.value.pendingCount > 0) CloudSyncPhase.PENDING else CloudSyncPhase.SYNCED,
            lastSuccessAtMillis = currentTimeMillis(),
            lastError = null,
            nextRetryAtMillis = null,
        )
    }

    private fun markSyncIdle() {
        if (_syncStatus.value.phase == CloudSyncPhase.SYNCING) {
            _syncStatus.value = _syncStatus.value.copy(
                phase = if (_syncStatus.value.pendingCount > 0) CloudSyncPhase.PENDING else CloudSyncPhase.SYNCED,
            )
        }
    }

    private fun markSyncFailure(e: Exception) {
        consecutiveFailures += 1
        val delayMillis = SyncBackoff.delayMillis(consecutiveFailures)
        _syncStatus.value = _syncStatus.value.copy(
            phase = CloudSyncPhase.FAILED,
            lastError = e.message,
            nextRetryAtMillis = currentTimeMillis() + delayMillis,
        )
        retryJob?.cancel()
        retryJob = scope.launch(CoroutineName("PlaybackHistorySyncer.retry")) {
            delay(delayMillis)
            requestSync()
        }
    }

    private fun PlaybackHistoryPendingOp.toCloudChange(): WynimePlaybackChange? {
        return when (this) {
            is PlaybackHistoryPendingOp.Upsert -> WynimePlaybackChange(
                subjectId = subjectId,
                episodeId = episodeId,
                positionMs = positionMillis,
                durationMs = durationMillis,
                completed = durationMillis > 0 && positionMillis >= durationMillis,
                lastPlayedAt = updatedAtMillis,
                baseRevision = baseRevision,
            )

            is PlaybackHistoryPendingOp.Delete -> {
                val subjectId = subjectId ?: return null
                WynimePlaybackChange(
                    subjectId = subjectId,
                    episodeId = episodeId,
                    positionMs = 0,
                    durationMs = 0,
                    completed = false,
                    lastPlayedAt = deletedAtMillis,
                    baseRevision = baseRevision,
                    deleted = true,
                )
            }
        }
    }

    private fun WynimePlaybackServerChange.toEpisodeHistory(): EpisodeHistory {
        return EpisodeHistory(
            episodeId = episodeId,
            positionMillis = positionMs,
            subjectId = subjectId,
            durationMillis = durationMs.takeIf { it > 0 },
            updatedAtMillis = lastPlayedAt,
            deletedAtMillis = lastPlayedAt.takeIf { deleted },
            serverRevision = revision,
            isDirty = false,
        )
    }

    private companion object {
        const val MAX_CHANGES_PER_REQUEST = 100
        const val LEGACY_TIMESTAMP_THRESHOLD = 100_000_000_000L
    }
}

internal class LeadingTrailingSyncGate(
    scope: CoroutineScope,
    private val cooldown: Duration,
    private val task: suspend () -> Unit,
) {
    private val requests = Channel<Unit>(Channel.CONFLATED)

    init {
        require(cooldown.isPositive()) { "cooldown must be positive" }
        scope.launch(CoroutineName("PlaybackHistorySyncer.requestGate")) {
            while (currentCoroutineContext().isActive) {
                requests.receive()
                do {
                    task()
                    delay(cooldown)
                } while (requests.tryReceive().isSuccess)
            }
        }
    }

    fun request() {
        requests.trySend(Unit)
    }
}

internal fun List<PlaybackHistoryPendingOp>.latestPerIdentity(): List<PlaybackHistoryPendingOp> {
    return groupBy { it.subjectId to it.episodeId }
        .values
        .map { episodeOps ->
            episodeOps.maxWith(
                compareBy(PlaybackHistoryPendingOp::versionMillis, PlaybackHistoryPendingOp::id),
            )
        }
        .sortedBy(PlaybackHistoryPendingOp::id)
}

internal fun List<PlaybackHistoryPendingOp>.latestPerEpisode(): List<PlaybackHistoryPendingOp> {
    return groupBy(PlaybackHistoryPendingOp::episodeId)
        .values
        .map { episodeOps ->
            episodeOps.maxWith(
                compareBy(PlaybackHistoryPendingOp::versionMillis, PlaybackHistoryPendingOp::id),
            )
        }
        .sortedBy(PlaybackHistoryPendingOp::id)
}


/** 送出但既未 accepted、也未回 serverChange 的身分，視為被伺服器拒絕。 */
internal fun rejectedPlaybackIdentities(
    sent: List<Pair<Int, Int>>,
    accepted: List<Pair<Int, Int>>,
    serverChanges: List<Pair<Int, Int>>,
): List<Pair<Int, Int>> {
    val resolved = accepted.toSet() + serverChanges.toSet()
    return sent.filterNot { it in resolved }
}
