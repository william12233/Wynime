package com.wynime.app.data.repository.subject

import androidx.datastore.core.DataStore
import com.wynime.app.data.models.bangumi.BangumiSyncState
import com.wynime.app.data.network.SubjectService
import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.data.persistent.database.dao.EpisodeCollectionDao
import com.wynime.app.data.persistent.database.dao.SubjectCollectionDao
import com.wynime.app.data.models.subject.SelfRatingInfo
import com.wynime.app.data.repository.episode.EpisodeCollectionPendingChange
import com.wynime.app.data.repository.episode.EpisodeCollectionPendingChanges
import com.wynime.app.data.repository.episode.EpisodeCollectionSyncEnqueuer
import com.wynime.app.data.repository.player.LeadingTrailingSyncGate
import com.wynime.app.data.repository.sync.CloudSyncParticipantStatus
import com.wynime.app.data.repository.sync.CloudSyncPhase
import com.wynime.app.data.repository.sync.PeriodicSyncParticipant
import com.wynime.app.data.repository.sync.SyncBackoff
import com.wynime.app.data.repository.user.TokenRepository
import com.wynime.app.domain.session.AccountSessionManager
import com.wynime.app.domain.session.SessionEvent
import com.wynime.app.domain.session.SessionStateProvider
import com.wynime.cloud.models.CollectionSyncMutation
import com.wynime.cloud.models.CollectionSyncRecord
import com.wynime.cloud.models.CollectionSyncRequest
import com.wynime.cloud.models.CollectionSyncResponse
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import com.wynime.utils.platform.currentTimeMillis
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlin.uuid.ExperimentalUuidApi

@Serializable
enum class BangumiCollectionPendingKind {
    subject,
    episode,
}

@Serializable
data class BangumiCollectionPendingChange(
    val mutationId: String,
    val kind: BangumiCollectionPendingKind,
    val subjectId: Int,
    val episodeId: Int? = null,
    val modifiedAt: Long,
    val fieldModifiedAt: Map<String, Long> = emptyMap(),
    val changedFields: List<String>,
    val collectionType: String? = null,
    val rate: Int? = null,
    val comment: String? = null,
    val tags: List<String>? = null,
    val `private`: Boolean? = null,
    // 變更產生時的目标帳號；同步時與目前帳號/綁定世代不符者進 quarantine，不推錯帳號。
    val targetAccountKey: String? = null,
    val targetBangumiLinkEpoch: Long? = null,
)

@Serializable
data class BangumiCollectionSyncState(
    val accountKey: String? = null,
    val cursor: Long = 0,
    val changes: List<BangumiCollectionPendingChange> = emptyList(),
    val fieldModifiedAt: Map<String, Long> = emptyMap(),
    val bootstrapCompleted: Boolean = false,
    val deferredRecords: List<CollectionSyncRecord> = emptyList(),
    val quarantinedChanges: List<BangumiCollectionPendingChange> = emptyList(),
)

enum class BangumiCollectionUpstreamStatus {
    NOT_REQUESTED,
    PENDING,
    UNAVAILABLE,
    SYNCED,
}

data class BangumiCollectionSyncResult(
    val cloudSynced: Boolean,
    val upstreamStatus: BangumiCollectionUpstreamStatus,
    val pendingCount: Int,
    val appliedRecordCount: Int = 0,
    val bootstrapped: Boolean = false,
    val error: Throwable? = null,
    val summary: BangumiSyncState.Summary? = null,
) {
    val completed: Boolean
        get() = cloudSynced && (summary?.failed ?: 0) == 0 && upstreamStatus == BangumiCollectionUpstreamStatus.SYNCED && pendingCount == 0
}

data class BangumiSubjectCollectionChange(
    val subjectId: Int,
    val modifiedAt: Long,
    val fieldModifiedAt: Map<String, Long> = emptyMap(),
    val changedFields: List<String>,
    val collectionType: String? = null,
    val rate: Int? = null,
    val comment: String? = null,
    val tags: List<String>? = null,
    val `private`: Boolean? = null,
)

interface BangumiCollectionSyncEnqueuer {
    suspend fun enqueueSubject(change: BangumiSubjectCollectionChange)
}

interface BangumiCollectionSyncCoordinator {
    suspend fun prepareForCurrentAccount()
    suspend fun syncNow(reconcile: Boolean = true): BangumiCollectionSyncResult

    suspend fun refreshCollections(report: (BangumiSyncState) -> Unit): BangumiCollectionSyncResult =
        syncNow(reconcile = true)

    /** 換帳號/改綁時被隔離的待傳筆數；UI 可見，可重送或捨棄。 */
    val quarantinedCount: StateFlow<Int> get() = MutableStateFlow(0)

    /** 把隔離佇列改標目前帳號後重送（使用者確認這些變更屬於目前帳號）。 */
    suspend fun resendQuarantined() {}

    suspend fun discardQuarantined() {}
}

class BangumiCollectionSyncer(
    private val pendingStore: DataStore<BangumiCollectionSyncState>,
    private val cloudClient: WynimeCloudClient,
    private val tokenRepository: TokenRepository,
    private val subjectCollectionDao: SubjectCollectionDao,
    private val episodeCollectionDao: EpisodeCollectionDao,
    private val deviceIdProvider: suspend () -> String,
    private val scope: CoroutineScope,
    private val sessionStateProvider: SessionStateProvider,
    private val legacyEpisodePendingStore: DataStore<EpisodeCollectionPendingChanges>? = null,
    private val metadata: SubjectService? = null,
    private val accounts: AccountSessionManager? = null,
    private val accountKeyProvider: suspend () -> String? = { null },
) : BangumiCollectionSyncEnqueuer,
    EpisodeCollectionSyncEnqueuer,
    BangumiCollectionSyncCoordinator,
    PeriodicSyncParticipant {

    private suspend fun syncToken(): String? =
        if (accounts != null) accounts.syncToken() else tokenRepository.currentSyncToken()

    private val syncMutex = Mutex()
    private val foreground = MutableStateFlow(false)
    private val requestGate = LeadingTrailingSyncGate(scope, cooldown = 5.seconds) {
        syncOnRequest(pendingOnly = !foreground.value)
    }
    private val _quarantinedCount = MutableStateFlow(0)
    override val quarantinedCount: StateFlow<Int> = _quarantinedCount.asStateFlow()
    private val _syncStatus = MutableStateFlow(CloudSyncParticipantStatus())
    override val syncStatus: StateFlow<CloudSyncParticipantStatus> = _syncStatus.asStateFlow()
    private var consecutiveFailures = 0
    private var retryJob: Job? = null
    private var sessionJob: Job? = null
    private var cloudApiVersion: Int? = null
    private var cloudHealthCheckedAt: Long = 0L

    fun start() {
        if (sessionJob != null) return
        scope.launch(CoroutineName("BangumiCollectionSyncer.migratePending")) {
            migrateLegacyEpisodeChanges()
        }
        sessionJob = scope.launch(CoroutineName("BangumiCollectionSyncer.session")) {
            combine(foreground, tokenRepository.syncIdentity) { active, identity ->
                identity?.takeIf { active && it.isNotBlank() }
            }.distinctUntilChanged().collect { shouldPull ->
                if (shouldPull != null) requestSync()
            }
        }
        scope.launch(CoroutineName("BangumiCollectionSyncer.pendingCount")) {
            pendingStore.data.collect { state ->
                _quarantinedCount.value = state.quarantinedChanges.size
                _syncStatus.value = _syncStatus.value.copy(
                    pendingCount = state.changes.size + state.deferredRecords.size,
                    phase = when {
                        _syncStatus.value.phase == CloudSyncPhase.SYNCING ||
                            _syncStatus.value.phase == CloudSyncPhase.FAILED -> _syncStatus.value.phase
                        state.changes.isNotEmpty() || state.deferredRecords.isNotEmpty() -> CloudSyncPhase.PENDING
                        else -> CloudSyncPhase.SYNCED
                    },
                )
            }
        }
        scope.launch(CoroutineName("BangumiCollectionSyncer.login")) {
            sessionStateProvider.eventFlow.collect { event ->
                if (event is SessionEvent.NewLogin && foreground.value) requestSync()
            }
        }
    }

    fun setForeground(active: Boolean) {
        foreground.value = active
    }

    override suspend fun flushPending() = syncOnRequest(pendingOnly = true)

    override suspend fun enqueueSubject(change: BangumiSubjectCollectionChange) {
        require(change.subjectId > 0) { "subjectId must be positive" }
        require(change.changedFields.isNotEmpty()) { "changedFields must not be empty" }
        val stamp = currentTargetStamp()
        syncMutex.withLock {
            addChange(
                BangumiCollectionPendingChange(
                    mutationId = newMutationId(),
                    kind = BangumiCollectionPendingKind.subject,
                    subjectId = change.subjectId,
                    modifiedAt = change.modifiedAt,
                    fieldModifiedAt = change.changedFields.associateWith {
                        change.fieldModifiedAt[it] ?: change.modifiedAt
                    },
                    changedFields = change.changedFields,
                    collectionType = change.collectionType,
                    rate = change.rate,
                    comment = change.comment,
                    tags = change.tags,
                    `private` = change.`private`,
                    targetAccountKey = stamp.first,
                    targetBangumiLinkEpoch = stamp.second,
                ),
            )
        }
    }

    override suspend fun enqueue(changes: Collection<EpisodeCollectionPendingChange>) {
        if (changes.isEmpty()) return
        val stamp = currentTargetStamp()
        syncMutex.withLock {
            val pending = changes.map { change ->
                BangumiCollectionPendingChange(
                    mutationId = newMutationId(),
                    kind = BangumiCollectionPendingKind.episode,
                    subjectId = change.subjectId,
                    episodeId = change.episodeId,
                    modifiedAt = change.modifiedAt,
                    fieldModifiedAt = mapOf("collectionType" to change.modifiedAt),
                    changedFields = listOf("collectionType"),
                    collectionType = change.collectionType.name,
                    targetAccountKey = stamp.first,
                    targetBangumiLinkEpoch = stamp.second,
                )
            }
            mergePendingChanges(pending)
        }
    }

    override suspend fun syncNow(reconcile: Boolean): BangumiCollectionSyncResult =
        runSync(reconcile, null)

    override suspend fun refreshCollections(report: (BangumiSyncState) -> Unit): BangumiCollectionSyncResult =
        runSync(true, report)

    private suspend fun runSync(
        reconcile: Boolean,
        report: ((BangumiSyncState) -> Unit)?,
    ): BangumiCollectionSyncResult {
        val token = syncToken()?.takeIf(String::isNotBlank)
            ?: return pendingStore.data.first().let { state ->
                BangumiCollectionSyncResult(
                    cloudSynced = false,
                    upstreamStatus = BangumiCollectionUpstreamStatus.UNAVAILABLE,
                    pendingCount = state.changes.size,
                    error = IllegalStateException("Cloud session is not available"),
                )
            }
        return syncMutex.withLock {
            _syncStatus.value = _syncStatus.value.copy(phase = CloudSyncPhase.SYNCING)
            try {
                syncOnce(token, bootstrap = true, reconcile = reconcile, report = report).also { markSyncSuccess() }
            } catch (e: CancellationException) {
                markSyncIdle()
                throw e
            } catch (e: Throwable) {
                markSyncFailure(e)
                val pendingCount = pendingStore.data.first().changes.size
                BangumiCollectionSyncResult(
                    cloudSynced = false,
                    upstreamStatus = BangumiCollectionUpstreamStatus.UNAVAILABLE,
                    pendingCount = pendingCount,
                    error = e,
                )
            }
        }
    }

    override fun requestSync() {
        requestGate.request()
    }

    override suspend fun prepareForCurrentAccount() {
        val token = syncToken()?.takeIf(String::isNotBlank) ?: return
        val accountKey = accountKey(token)
        syncMutex.withLock {
            scopeState(accountKey, resetLocalState = true)
        }
    }

    private suspend fun currentTargetStamp(): Pair<String?, Long?> {
        val account = tokenRepository.accountSave.first()
        return if (account != null) {
            "account:" + account.accountId to account.bangumiLinkEpoch
        } else {
            pendingStore.data.first().accountKey to null
        }
    }

    override suspend fun resendQuarantined() {
        val stamp = currentTargetStamp()
        syncMutex.withLock {
            var resend: List<BangumiCollectionPendingChange> = emptyList()
            pendingStore.updateData { state ->
                resend = state.quarantinedChanges.map {
                    it.copy(
                        targetAccountKey = stamp.first ?: state.accountKey,
                        targetBangumiLinkEpoch = stamp.second,
                    )
                }
                state.copy(quarantinedChanges = emptyList())
            }
            if (resend.isNotEmpty()) mergePendingChanges(resend)
        }
    }

    override suspend fun discardQuarantined() {
        syncMutex.withLock {
            pendingStore.updateData { it.copy(quarantinedChanges = emptyList()) }
        }
    }

    /** 目標帳號/綁定世代與目前不符的待傳變更移入 quarantine，不推向錯誤帳號。 */
    private suspend fun quarantineMismatchedTargets(accountKey: String) {
        val epoch = tokenRepository.accountSave.first()?.bangumiLinkEpoch
        pendingStore.updateData { state ->
            val (mismatched, kept) = state.changes.partition { change ->
                (change.targetAccountKey != null && change.targetAccountKey != accountKey) ||
                    (change.targetBangumiLinkEpoch != null && epoch != null &&
                        change.targetBangumiLinkEpoch != epoch)
            }
            if (mismatched.isEmpty()) {
                state
            } else {
                state.copy(
                    changes = kept,
                    quarantinedChanges = (state.quarantinedChanges + mismatched)
                        .takeLast(MAX_QUARANTINED_CHANGES),
                )
            }
        }
    }

    /** 登出清除：同步佇列/cursor/quarantine 與本機收藏狀態全清。 */
    suspend fun clearLocalAccountData() {
        syncMutex.withLock {
            pendingStore.updateData { BangumiCollectionSyncState() }
            clearLocalCollectionState()
        }
    }

    private suspend fun migrateLegacyEpisodeChanges() {
        val legacyStore = legacyEpisodePendingStore ?: return
        val legacy = legacyStore.data.first()
        if (legacy.changes.isEmpty()) return
        val migrated = legacy.changes.map { change ->
            BangumiCollectionPendingChange(
                mutationId = newMutationId(),
                kind = BangumiCollectionPendingKind.episode,
                subjectId = change.subjectId,
                episodeId = change.episodeId,
                modifiedAt = change.modifiedAt,
                fieldModifiedAt = mapOf("collectionType" to change.modifiedAt),
                changedFields = listOf("collectionType"),
                collectionType = change.collectionType.name,
            )
        }
        syncMutex.withLock {
            mergePendingChanges(migrated)
        }
        legacyStore.updateData { EpisodeCollectionPendingChanges() }
    }

    private suspend fun addChange(change: BangumiCollectionPendingChange) {
        mergePendingChanges(listOf(change))
    }

    private suspend fun mergePendingChanges(
        changes: Collection<BangumiCollectionPendingChange>,
        scheduleSync: Boolean = true,
    ) {
        if (changes.isEmpty()) return
        pendingStore.updateData { state ->
            val latest = state.changes
                .associateBy { it.kind to (it.subjectId to it.episodeId) }
                .toMutableMap()
            val clocks = state.fieldModifiedAt.toMutableMap()
            changes.forEach { change ->
                // rate-only 變更不得復活已刪收藏：已知 tombstone 時間不早於此變更時直接丟棄。
                val tombstoneAt = if (change.kind == BangumiCollectionPendingKind.subject) {
                    val clock = clocks[fieldClockKey(change.kind, change.subjectId, null, "collectionType")]
                    val pendingDelete = latest[change.kind to (change.subjectId to null)]
                        ?.takeIf { it.collectionType == "NOT_COLLECTED" }
                        ?.let { it.fieldModifiedAt["collectionType"] ?: it.modifiedAt }
                    maxOf(clock ?: Long.MIN_VALUE, pendingDelete ?: Long.MIN_VALUE)
                        .takeIf { it != Long.MIN_VALUE }
                } else {
                    null
                }
                if (isRateOnlyAgainstTombstone(change.changedFields, change.modifiedAt, tombstoneAt)) {
                    return@forEach
                }
                val key = change.kind to (change.subjectId to change.episodeId)
                val previous = latest[key]
                if (previous == null || change.hasNewerFieldThan(previous)) {
                    latest[key] = previous?.merge(change) ?: change
                }
                change.changedFields.forEach { field ->
                    val modifiedAt = change.fieldModifiedAt[field] ?: change.modifiedAt
                    val clockKey = fieldClockKey(change.kind, change.subjectId, change.episodeId, field)
                    if (modifiedAt >= (clocks[clockKey] ?: Long.MIN_VALUE)) clocks[clockKey] = modifiedAt
                }
            }
            state.copy(
                changes = latest.values.sortedBy { it.modifiedAt },
                fieldModifiedAt = clocks,
            )
        }
        if (scheduleSync) requestSync()
    }

    private suspend fun syncOnRequest(pendingOnly: Boolean) {
        try {
            val token = syncToken()?.takeIf(String::isNotBlank) ?: return
            _syncStatus.value = _syncStatus.value.copy(phase = CloudSyncPhase.SYNCING)
            val synced = syncMutex.withLock {
                if (pendingOnly && pendingStore.data.first().changes.isEmpty()) {
                    false
                } else {
                    syncOnce(token, bootstrap = !pendingOnly && tokenRepository.accountSave.first() != null, reconcile = true)
                    true
                }
            }
            if (synced) markSyncSuccess() else markSyncIdle()
        } catch (e: CancellationException) {
            markSyncIdle()
            throw e
        } catch (e: Throwable) {
            logger.info(e) { "Cloud collection sync failed; pending changes are retained" }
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

    private fun markSyncFailure(e: Throwable) {
        consecutiveFailures += 1
        val delayMillis = SyncBackoff.delayMillis(consecutiveFailures)
        _syncStatus.value = _syncStatus.value.copy(
            phase = CloudSyncPhase.FAILED,
            lastError = e.message,
            nextRetryAtMillis = currentTimeMillis() + delayMillis,
        )
        retryJob?.cancel()
        retryJob = scope.launch(CoroutineName("BangumiCollectionSyncer.retry")) {
            delay(delayMillis)
            requestSync()
        }
    }

    private suspend fun syncOnce(
        token: String,
        bootstrap: Boolean,
        reconcile: Boolean,
        report: ((BangumiSyncState) -> Unit)? = null,
    ): BangumiCollectionSyncResult {
        report?.invoke(BangumiSyncState.FetchingCloud)
        ensureCloudApiAvailable()
        val accountKey = accountKey(token)
        check(tokenRepository.currentSyncToken() == token) { "Cloud session changed during collection sync" }
        scopeState(accountKey, resetLocalState = true)
        quarantineMismatchedTargets(accountKey)
        var bootstrapped = pendingStore.data.first().bootstrapCompleted
        val before = if (report != null) collectionSnapshot() else null
        val attempted = mutableSetOf<Int>()
        val linkedAccount = tokenRepository.accountSave.first()?.bangumiLinked
        suspend fun exchange(fullSnapshot: Boolean, upstream: Boolean): CollectionSyncResponse {
            report?.invoke(if (upstream) BangumiSyncState.Reconciling else BangumiSyncState.FetchingCloud)
            return sendAndApply(token, fullSnapshot, upstream, report, attempted)
        }
        // 已綁定帳號在上游匯入後讀取完整快照，首次啟動仍先取得雲端基準。
        val refreshUpstream = report != null && linkedAccount == true
        var response = exchange((bootstrap && !bootstrapped) || (report != null && !refreshUpstream), false)
        var appliedRecordCount = response.records.size

        if (bootstrap && !bootstrapped) {
            // Only seed local-only rows. Replaying the cloud snapshot with fresh
            // timestamps could restore deletions or overwrite another device.
            val known = response.records.mapTo(hashSetOf()) { it.subjectId to it.episodeId }
            val removed = response.records.filter { it.deleted && it.episodeId == null }.mapTo(hashSetOf()) { it.subjectId }
            pendingStore.data.first().changes.mapTo(known) { it.subjectId to it.episodeId }
            val localChanges = localSnapshotChanges().filterNot {
                it.subjectId in removed || (it.subjectId to it.episodeId) in known
            }
            check(tokenRepository.currentSyncToken() == token) { "Cloud session changed during collection bootstrap" }
            if (localChanges.isNotEmpty()) {
                mergePendingChanges(localChanges, scheduleSync = false)
                response = exchange(false, false)
                appliedRecordCount += response.records.size
            }
            bootstrapped = true
            pendingStore.updateData { current ->
                if (current.accountKey == accountKey) current.copy(bootstrapCompleted = true) else current
            }
        }

        while (response.accepted.isNotEmpty() && pendingStore.data.first().changes.isNotEmpty()) {
            response = exchange(false, false)
            appliedRecordCount += response.records.size
        }

        if (reconcile) {
            val linked = linkedAccount
            if (linked == true && (refreshUpstream || response.pendingCount == 0)) {
                response = exchange(refreshUpstream, true)
                appliedRecordCount += response.records.size
            }
            while (response.pendingCount > 0 && linked != false) {
                val previousCount = response.pendingCount
                // 上游每批只推有限筆數；批次間留間隔，避免 pending 逐筆減少時無延遲連打。
                delay(RECONCILE_BATCH_DELAY_MILLIS)
                response = exchange(false, true)
                appliedRecordCount += response.records.size
                if (response.pendingCount >= previousCount) break
            }
        }

        val remaining = pendingStore.data.first()
        val summary = before?.let {
            val after = collectionSnapshot()
            BangumiSyncState.Summary(
                added = after.keys.count { it !in before },
                updated = before.count { (id, previous) -> after[id] != previous },
                failed = remaining.deferredRecords.map { it.subjectId }.distinct().size,
            )
        }
        return BangumiCollectionSyncResult(
            summary = summary,
            cloudSynced = true,
            upstreamStatus = if (reconcile && response.pendingCount == 0 && response.upstreamStatus != CollectionSyncResponse.UpstreamStatus.unavailable) {
                BangumiCollectionUpstreamStatus.SYNCED
            } else {
                response.upstreamStatus.toAppStatus()
            },
            pendingCount = response.pendingCount + remaining.changes.size,
            appliedRecordCount = appliedRecordCount,
            bootstrapped = bootstrapped,
        )
    }

    private suspend fun collectionSnapshot() = subjectCollectionDao.listAll()
        .filter { it.collectionType != UnifiedCollectionType.NOT_COLLECTED }
        .associate { it.subjectId to (it.collectionType to it.selfRatingInfo) }

    private suspend fun sendAndApply(
        token: String,
        fullSnapshot: Boolean,
        reconcile: Boolean,
        report: ((BangumiSyncState) -> Unit)?,
        attempted: MutableSet<Int>,
    ): CollectionSyncResponse {
        val state = pendingStore.data.first()
        val deviceId = deviceIdProvider()
        val request = CollectionSyncRequest(
            deviceId = deviceId,
            cursor = state.cursor,
            mode = if (reconcile) CollectionSyncRequest.Mode.reconcile else CollectionSyncRequest.Mode.fast,
            changes = state.changes.take(MAX_CHANGES_PER_REQUEST).map { it.toCloudMutation(deviceId) },
            fullSnapshot = fullSnapshot,
            includeEpisodes = true,
        )
        check(tokenRepository.currentSyncToken() == token) { "Cloud session changed during collection sync" }
        val response = cloudClient.syncCollections(token, request)
        check(tokenRepository.currentSyncToken() == token) { "Cloud session changed during collection sync" }
        val records = (state.deferredRecords + response.records)
            .associateBy { it.subjectId to it.episodeId }.values
        report?.invoke(BangumiSyncState.Comparing)
        val deferred = mutableListOf<CollectionSyncRecord>()
        if (metadata != null) {
            val gaps = missingMetadata(records)
            hydrateMissingSubjects(gaps.map { it.subjectId }, attempted, report) { id ->
                val dto = try {
                    metadata.getCloudSubjectMetadata(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(e) { "Cloud subject metadata fetch failed for subject $id; will retry on a later sync" }
                    null
                }
                check(tokenRepository.currentSyncToken() == token) { "Cloud session changed during collection sync" }
                if (dto != null && dto.id.toInt() == id) {
                    val now = currentTimeMillis()
                    if (subjectCollectionDao.findById(id).firstOrNull() == null) {
                        subjectCollectionDao.upsert(dto.toEntity(lastFetched = now))
                    }
                    val existing = episodeCollectionDao.listBySubjectIds(listOf(id)).mapTo(HashSet()) { it.episodeId }
                    val missingEpisodes = dto.episodes.filter { it.episodeId.toInt() !in existing }
                    if (missingEpisodes.isNotEmpty()) {
                        episodeCollectionDao.upsert(missingEpisodes.map { it.toEntity1(id, now) })
                    }
                }
            }
            deferred += missingMetadata(gaps)
        }
        check(tokenRepository.currentSyncToken() == token) { "Cloud session changed during collection sync" }
        val latest = pendingStore.data.first()
        check(latest.accountKey == state.accountKey) { "Cloud account changed during collection sync" }
        val clocks = applyRecords(response.copy(records = records.toList()), latest.changes, latest.fieldModifiedAt, report)
        val accepted = response.accepted.mapTo(HashSet()) { it.mutationId }
        pendingStore.updateData { current ->
            check(current.accountKey == state.accountKey) { "Cloud account changed during collection sync" }
            current.copy(
                cursor = maxOf(current.cursor, response.cursor),
                deferredRecords = deferred,
                changes = current.changes.filterNot { it.mutationId in accepted },
                fieldModifiedAt = clocks,
            )
        }
        return response
    }

    private suspend fun missingMetadata(records: Collection<CollectionSyncRecord>): List<CollectionSyncRecord> {
        val active = records.filterNot { it.deleted }
        val subjects = mutableSetOf<Int>()
        val episodes = mutableSetOf<Int>()
        // 分批查詢，避免完整快照為每條劇集記錄各建立一次 Room Flow。
        for (ids in active.map { it.subjectId }.distinct().chunked(500)) {
            subjectCollectionDao.listByIds(ids).mapTo(subjects) { it.subjectId }
        }
        for (ids in active.filter { it.episodeId != null }.map { it.subjectId }.distinct().chunked(500)) {
            episodeCollectionDao.listBySubjectIds(ids).mapTo(episodes) { it.episodeId }
        }
        return active.filter { it.subjectId !in subjects || (it.episodeId?.let { id -> id !in episodes } == true) }
    }

    private suspend fun ensureCloudApiAvailable() {
        val now = currentTimeMillis()
        if (cloudApiVersion != null && now - cloudHealthCheckedAt < HEALTH_CACHE_MILLIS) return
        val health = cloudClient.health()
        check(health.ok && health.apiVersion >= REQUIRED_CLOUD_API_VERSION) {
            "Unsupported Wynime Cloud collection API version: ${health.apiVersion}"
        }
        cloudApiVersion = health.apiVersion
        cloudHealthCheckedAt = now
    }

    private suspend fun accountKey(token: String): String =
        tokenRepository.accountSave.first()?.let { "account:" + it.accountId }
        ?: accountKeyProvider()?.takeIf(String::isNotBlank)
        ?: "token:${token.hashCode().toUInt().toString(16)}"

    private suspend fun scopeState(accountKey: String, resetLocalState: Boolean = false) {
        var accountChanged = false
        pendingStore.updateData { state ->
            if (state.accountKey == accountKey) return@updateData state
            val isProvisionalAccountUpgrade = state.accountKey?.startsWith("token:") == true &&
                accountKey.startsWith("id:")
            if (isProvisionalAccountUpgrade) {
                // The token hash is used before Bangumi's user identity has been
                // adopted. Promote it to the stable account key without throwing
                // away the cursor or pending mutations collected in the meantime.
                return@updateData state.copy(accountKey = accountKey)
            }
            if (state.accountKey == null) return@updateData state.copy(accountKey = accountKey)
            accountChanged = true
            state.copy(
                accountKey = accountKey,
                cursor = 0,
                deferredRecords = emptyList(),
                changes = emptyList(),
                fieldModifiedAt = emptyMap(),
                bootstrapCompleted = false,
                quarantinedChanges = (state.quarantinedChanges + state.changes).takeLast(MAX_QUARANTINED_CHANGES),
            )
        }
        if (resetLocalState && accountChanged) clearLocalCollectionState()
    }

    private suspend fun clearLocalCollectionState() {
        val subjects = subjectCollectionDao.listAll()
        if (subjects.isNotEmpty()) {
            subjectCollectionDao.upsert(subjects.map { entity ->
                entity.copy(
                    selfRatingInfo = SelfRatingInfo.Empty,
                    collectionType = UnifiedCollectionType.NOT_COLLECTED,
                    lastUpdated = 0L,
                )
            })
        }
        val episodes = episodeCollectionDao.all().first()
        if (episodes.isNotEmpty()) {
            episodeCollectionDao.upsert(episodes.map { it.copy(selfCollectionType = UnifiedCollectionType.NOT_COLLECTED) })
        }
    }

    private suspend fun localSnapshotChanges(): List<BangumiCollectionPendingChange> {
        // 種子沒有可信的修改時間時用 0：cloud 無 record 時仍會建立，
        // 但不以 now 壓過其他裝置的真實變更。
        val fallbackModifiedAt = 0L
        val subjectChanges = subjectCollectionDao.listAll()
            .asSequence()
            .filter { it.collectionType != UnifiedCollectionType.NOT_COLLECTED }
            .map { entity ->
                val modifiedAt = entity.lastUpdated.takeIf { it > 0 } ?: fallbackModifiedAt
                BangumiCollectionPendingChange(
                    mutationId = newMutationId(),
                    kind = BangumiCollectionPendingKind.subject,
                    subjectId = entity.subjectId,
                    modifiedAt = modifiedAt,
                    fieldModifiedAt = SNAPSHOT_SUBJECT_FIELDS.associateWith { modifiedAt },
                    changedFields = SNAPSHOT_SUBJECT_FIELDS,
                    collectionType = entity.collectionType.name,
                    rate = entity.selfRatingInfo.score,
                    comment = entity.selfRatingInfo.comment,
                    tags = entity.selfRatingInfo.tags,
                    `private` = entity.selfRatingInfo.isPrivate,
                )
            }
        val episodeChanges = episodeCollectionDao.all().first()
            .asSequence()
            .filter { it.selfCollectionType != UnifiedCollectionType.NOT_COLLECTED }
            .map { entity ->
                val modifiedAt = 0L
                BangumiCollectionPendingChange(
                    mutationId = newMutationId(),
                    kind = BangumiCollectionPendingKind.episode,
                    subjectId = entity.subjectId,
                    episodeId = entity.episodeId,
                    modifiedAt = modifiedAt,
                    fieldModifiedAt = mapOf("collectionType" to modifiedAt),
                    changedFields = listOf("collectionType"),
                    collectionType = entity.selfCollectionType.name,
                )
            }
        return (subjectChanges + episodeChanges).toList()
    }

    private suspend fun applyRecords(
        response: CollectionSyncResponse,
        pending: List<BangumiCollectionPendingChange>,
        fieldClocks: Map<String, Long>,
        report: ((BangumiSyncState) -> Unit)?,
    ): Map<String, Long> {
        val nextClocks = fieldClocks.toMutableMap()
        response.records.forEachIndexed { index, record ->
            if (index % 20 == 0) report?.invoke(BangumiSyncState.Inserting(index, response.records.size))
            when (record.kind) {
                CollectionSyncRecord.Kind.subject ->
                    applySubjectRecord(record, pending, fieldClocks)

                CollectionSyncRecord.Kind.episode ->
                    applyEpisodeRecord(record, pending, fieldClocks)
            }
            record.fieldModifiedAt.forEach { (field, modifiedAt) ->
                val key = fieldClockKey(record, field)
                if (modifiedAt >= (nextClocks[key] ?: Long.MIN_VALUE)) {
                    nextClocks[key] = modifiedAt
                }
            }
        }
        if (response.records.isNotEmpty()) {
            report?.invoke(BangumiSyncState.Inserting(response.records.size, response.records.size))
        }
        return nextClocks
    }

    private suspend fun applySubjectRecord(
        record: CollectionSyncRecord,
        pending: List<BangumiCollectionPendingChange>,
        fieldClocks: Map<String, Long>,
    ) {
        val entity = subjectCollectionDao.findById(record.subjectId).firstOrNull() ?: return
        val keyPending = pending.filter {
            it.kind == BangumiCollectionPendingKind.subject && it.subjectId == record.subjectId
        }
        fun mayApply(field: String): Boolean {
            val remoteTime = record.fieldModifiedAt[field] ?: return false
            val localTime = keyPending
                .filter { field in it.changedFields }
                .maxOfOrNull { it.fieldModifiedAt[field] ?: it.modifiedAt }
            val clockTime = fieldClocks[fieldClockKey(record, field)]
            return remoteTime >= maxOf(localTime ?: Long.MIN_VALUE, clockTime ?: Long.MIN_VALUE)
        }

        var next = entity
        if (mayApply("collectionType") && "collectionType" in record.fieldModifiedAt) {
            next = next.copy(collectionType = record.collectionType.toCollectionType())
        }
        // 已刪 record 的評分欄位不套用，避免 rate-only mutation 復活收藏。
        val tombstoned = record.deleted ||
            record.collectionType == UnifiedCollectionType.NOT_COLLECTED.name
        val currentRating = entity.selfRatingInfo
        next = next.copy(
            selfRatingInfo = currentRating.copy(
                score = if (!tombstoned && mayApply("rate")) record.rate ?: 0 else currentRating.score,
                comment = if (!tombstoned && mayApply("comment")) record.comment else currentRating.comment,
                tags = if (!tombstoned && mayApply("tags")) record.tags.orEmpty() else currentRating.tags,
                isPrivate = if (!tombstoned && mayApply("private")) record.`private` ?: false else currentRating.isPrivate,
            ),
            lastUpdated = maxOf(entity.lastUpdated, record.fieldModifiedAt.values.maxOrNull() ?: entity.lastUpdated),
        )
        if (next != entity) subjectCollectionDao.upsert(next)
    }

    private suspend fun applyEpisodeRecord(
        record: CollectionSyncRecord,
        pending: List<BangumiCollectionPendingChange>,
        fieldClocks: Map<String, Long>,
    ) {
        val episodeId = record.episodeId ?: return
        val remoteTime = record.fieldModifiedAt["collectionType"] ?: return
        val pendingTime = pending
            .filter {
                it.kind == BangumiCollectionPendingKind.episode &&
                    it.subjectId == record.subjectId && it.episodeId == episodeId
            }
            .maxOfOrNull { it.fieldModifiedAt["collectionType"] ?: it.modifiedAt }
        val localTime = maxOf(
            pendingTime ?: Long.MIN_VALUE,
            fieldClocks[fieldClockKey(record, "collectionType")] ?: Long.MIN_VALUE,
        )
        if (remoteTime < localTime) return
        val entity = episodeCollectionDao.findByEpisodeId(episodeId).firstOrNull() ?: return
        val type = record.collectionType.toCollectionType()
        if (entity.selfCollectionType != type) {
            episodeCollectionDao.updateSelfCollectionType(record.subjectId, episodeId, type)
        }
    }

    private fun BangumiCollectionPendingChange.toCloudMutation(deviceId: String) = CollectionSyncMutation(
        mutationId = mutationId,
        deviceId = deviceId,
        kind = when (kind) {
            BangumiCollectionPendingKind.subject -> CollectionSyncMutation.Kind.subject
            BangumiCollectionPendingKind.episode -> CollectionSyncMutation.Kind.episode
        },
        subjectId = subjectId,
        episodeId = episodeId,
        modifiedAt = modifiedAt,
        fieldModifiedAt = fieldModifiedAt.ifEmpty {
            changedFields.associateWith { modifiedAt }
        },
        changedFields = changedFields,
        collectionType = collectionType,
        rate = rate,
        comment = comment,
        tags = tags,
        `private` = this.`private`,
    )

    private fun String?.toCollectionType(): UnifiedCollectionType = runCatching {
        UnifiedCollectionType.valueOf(this ?: UnifiedCollectionType.NOT_COLLECTED.name)
    }.getOrDefault(UnifiedCollectionType.NOT_COLLECTED)

    @OptIn(ExperimentalUuidApi::class)
    private fun newMutationId(): String = Uuid.random().toString()

    private companion object {
        const val MAX_CHANGES_PER_REQUEST = 200
        val logger = logger<BangumiCollectionSyncer>()
    }
}

private fun BangumiCollectionPendingChange.merge(
    newer: BangumiCollectionPendingChange,
): BangumiCollectionPendingChange {
    require(kind == newer.kind && subjectId == newer.subjectId && episodeId == newer.episodeId)
    val fields = (changedFields + newer.changedFields).distinct()
    fun timestamp(change: BangumiCollectionPendingChange, field: String): Long =
        change.fieldModifiedAt[field] ?: change.modifiedAt
    fun useNewer(field: String): Boolean =
        field in newer.changedFields &&
            (field !in changedFields || timestamp(newer, field) >= timestamp(this, field))
    fun <T> mergedValue(field: String, old: T?, next: T?): T? =
        if (useNewer(field)) next else old
    val mergedFieldModifiedAt = fields.associateWith { field ->
        if (useNewer(field)) timestamp(newer, field) else timestamp(this, field)
    }
    return newer.copy(
        modifiedAt = mergedFieldModifiedAt.values.maxOrNull() ?: newer.modifiedAt,
        fieldModifiedAt = mergedFieldModifiedAt,
        changedFields = fields,
        collectionType = mergedValue("collectionType", collectionType, newer.collectionType),
        rate = mergedValue("rate", rate, newer.rate),
        comment = mergedValue("comment", comment, newer.comment),
        tags = mergedValue("tags", tags, newer.tags),
        `private` = mergedValue("private", `private`, newer.`private`),
    )
}

private fun BangumiCollectionPendingChange.hasNewerFieldThan(
    previous: BangumiCollectionPendingChange,
): Boolean = changedFields.any { field ->
    field !in previous.changedFields ||
        (fieldModifiedAt[field] ?: modifiedAt) >=
            (previous.fieldModifiedAt[field] ?: previous.modifiedAt)
}

private fun fieldClockKey(
    kind: BangumiCollectionPendingKind,
    subjectId: Int,
    episodeId: Int?,
    field: String,
): String = "$kind:$subjectId:${episodeId ?: 0}:$field"

private fun fieldClockKey(
    record: CollectionSyncRecord,
    field: String,
): String = fieldClockKey(
    kind = when (record.kind) {
        CollectionSyncRecord.Kind.subject -> BangumiCollectionPendingKind.subject
        CollectionSyncRecord.Kind.episode -> BangumiCollectionPendingKind.episode
    },
    subjectId = record.subjectId,
    episodeId = record.episodeId,
    field = field,
)

private fun CollectionSyncResponse.UpstreamStatus.toAppStatus(): BangumiCollectionUpstreamStatus = when (this) {
    CollectionSyncResponse.UpstreamStatus.not_requested -> BangumiCollectionUpstreamStatus.NOT_REQUESTED
    CollectionSyncResponse.UpstreamStatus.pending -> BangumiCollectionUpstreamStatus.PENDING
    CollectionSyncResponse.UpstreamStatus.unavailable -> BangumiCollectionUpstreamStatus.UNAVAILABLE
    CollectionSyncResponse.UpstreamStatus.synced -> BangumiCollectionUpstreamStatus.SYNCED
}

private const val REQUIRED_CLOUD_API_VERSION = 1
private const val HEALTH_CACHE_MILLIS = 60_000L
private const val RECONCILE_BATCH_DELAY_MILLIS = 1_000L
private const val MAX_QUARANTINED_CHANGES = 500
private val SNAPSHOT_SUBJECT_FIELDS = listOf("collectionType", "rate", "comment", "tags", "private")


/** changedFields 不含 collectionType 且 tombstone 時間不早於變更時間時，視為復活嘗試。 */
internal fun isRateOnlyAgainstTombstone(
    changedFields: List<String>,
    modifiedAt: Long,
    tombstoneAt: Long?,
): Boolean = tombstoneAt != null &&
    "collectionType" !in changedFields &&
    tombstoneAt >= modifiedAt

/** 手動同步逐批補齊所有缺項，背景同步每次只處理一批。 */
internal suspend fun hydrateMissingSubjects(
    ids: List<Int>,
    attempted: MutableSet<Int>,
    report: ((BangumiSyncState) -> Unit)?,
    fetch: suspend (Int) -> Unit,
) {
    val remaining = ids.distinct().filterNot { it in attempted }
    if (remaining.isEmpty()) return
    var processed = 0
    report?.invoke(BangumiSyncState.Hydrating(processed, remaining.size))
    for (batch in remaining.chunked(10)) {
        for (id in batch) {
            attempted.add(id)
            fetch(id)
            processed++
            report?.invoke(BangumiSyncState.Hydrating(processed, remaining.size))
        }
        if (report == null) break
    }
}
