package com.wynime.app.domain.mature

import androidx.datastore.core.DataStore
import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.wynime.app.data.network.MatureCloudGateway
import com.wynime.app.data.network.WynimeMatureChange
import com.wynime.app.data.network.WynimeMatureCoverTransform
import com.wynime.app.data.network.WynimeMaturePayload
import com.wynime.app.data.network.WynimeMatureRecord
import com.wynime.app.data.network.WynimeMatureSyncRequest
import com.wynime.app.data.repository.player.LeadingTrailingSyncGate
import com.wynime.app.data.repository.sync.CloudSyncParticipantStatus
import com.wynime.app.data.repository.sync.CloudSyncPhase
import com.wynime.app.data.repository.sync.PeriodicSyncParticipant
import com.wynime.app.data.repository.sync.SyncBackoff
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import com.wynime.utils.platform.Uuid
import com.wynime.utils.platform.currentTimeMillis
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** 目前登入的 Wynime 帳號身分；成熟同步只綁這個身分，不綁 Bangumi。 */
data class MatureAccountIdentity(
    val accountId: String,
    val email: String? = null,
    val displayName: String? = null,
)

enum class MatureSyncPhase {
    SYNCED,
    SYNCING,
    PENDING,
    FAILED,
    /** 未登入 Wynime 帳號，僅存本機。 */
    SIGNED_OUT,
    /** 只有 legacy Bangumi session，後端拒絕成熟同步，需登入 Wynime 帳號。 */
    ACCOUNT_REQUIRED,
    /** 使用者關閉同步，或清雲端後暫停同步。 */
    DISABLED,
    /** 本機資料綁定其他帳號，選定處理方式前暫停同步。 */
    ACCOUNT_CONFLICT,
    /** 首次同步明示尚未確認，確認前不傳任何成熟資料。 */
    NEEDS_FIRST_SYNC_NOTICE,
}

enum class MatureSyncError {
    NETWORK,
    UNAUTHORIZED,
    ACCOUNT_REQUIRED,
    REJECTED,
    UNKNOWN,
}

data class MatureSyncState(
    val phase: MatureSyncPhase = MatureSyncPhase.SIGNED_OUT,
    val pendingCount: Int = 0,
    val lastSyncAtMillis: Long? = null,
    val lastError: MatureSyncError? = null,
    val signedInAccountId: String? = null,
    val signedInEmail: String? = null,
    val ownerAccountId: String? = null,
    val syncEnabled: Boolean = true,
    val firstSyncNoticeShown: Boolean = false,
)

internal class MatureSyncException(val error: MatureSyncError) : Exception(error.name)

/**
 * 成熟模式收藏＋歷史的 Cloudflare 同步器，形狀與一般模式同步器一致：
 * 本機 pending 佇列持久化、5 秒 gate 合併請求、cursor 增量拉取、
 * accepted 檢查、失敗退避重試。同步錯誤只反映在 [state]，不拋給收藏操作。
 *
 * 帳號規則：本機資料未綁定時登入自動合併；已綁定其他帳號時禁止自動合併，
 * 由 UI 二選一；登出保留本機資料與待傳佇列，只停止同步。
 */
class MatureSyncer(
    private val store: DataStore<MatureLibraryData>,
    private val cloud: MatureCloudGateway,
    private val accountFlow: Flow<MatureAccountIdentity?>,
    private val accessTokenProvider: suspend () -> String?,
    private val deviceIdProvider: suspend () -> String,
    private val scope: CoroutineScope,
    private val legacySessionFlow: Flow<Boolean> = MutableStateFlow(false),
    private val ioDispatcher: CoroutineContext = Dispatchers.IO_,
    requestCooldown: Duration = 5.seconds,
    private val now: () -> Long = { currentTimeMillis() },
    private val mutationIdProvider: () -> String = { Uuid.randomString() },
) : PeriodicSyncParticipant {
    private val syncMutex = Mutex()
    private val _state = MutableStateFlow(MatureSyncState())
    val state: StateFlow<MatureSyncState> = _state.asStateFlow()
    private val _syncStatus = MutableStateFlow(CloudSyncParticipantStatus())
    override val syncStatus: StateFlow<CloudSyncParticipantStatus> = _syncStatus.asStateFlow()

    /** 成熟同步不進一般模式的聚合同步指示。 */
    override val includeInAggregateStatus: Boolean = false

    private var currentAccount: MatureAccountIdentity? = null
    private var legacySession: Boolean = false
    private var lastData: MatureLibraryData? = null
    private var syncing: Boolean = false
    private var lastError: MatureSyncError? = null
    private var consecutiveFailures: Int = 0
    private var retryJob: Job? = null

    private val requestGate = LeadingTrailingSyncGate(
        scope = scope,
        cooldown = requestCooldown,
        task = { syncOnceCatching(pendingOnly = false) },
    )

    fun start() {
        scope.launch(CoroutineName("MatureSyncer.store")) {
            store.data.collect { data ->
                lastData = data
                refreshState()
            }
        }
        scope.launch(CoroutineName("MatureSyncer.account")) {
            accountFlow.distinctUntilChanged { old, new -> old?.accountId == new?.accountId }
                .collect { account ->
                    val changed = currentAccount?.accountId != account?.accountId
                    currentAccount = account
                    if (changed) {
                        lastError = null
                        consecutiveFailures = 0
                        retryJob?.cancel()
                        retryJob = null
                    }
                    refreshState()
                    // 登入完成觸發 pull / 首次合併；未登入只停同步，本機資料保留。
                    if (account != null) requestSync()
                }
        }
        scope.launch(CoroutineName("MatureSyncer.legacy")) {
            legacySessionFlow.distinctUntilChanged().collect { legacy ->
                legacySession = legacy
                refreshState()
            }
        }
    }

    override fun requestSync() {
        requestGate.request()
    }

    override fun onForegroundChanged(active: Boolean) {
        if (active) requestSync()
    }

    /** 立即推送待傳變更（暫停/離開播放/切集/離開 app 時呼叫）。 */
    override suspend fun flushPending() {
        syncOnceCatching(pendingOnly = true)
    }

    /** 立即同步（含 pull），設定頁與失敗重試使用。 */
    suspend fun syncNow() {
        lastError = null
        refreshState()
        syncOnceCatching(pendingOnly = false)
    }

    /** 播放前拉取其他裝置最新進度，2 秒逾時用本機進度不擋播放。 */
    suspend fun pullBeforePlayback() {
        withTimeoutOrNull(2_000L) { syncOnceCatching(pendingOnly = false) }
    }

    suspend fun confirmFirstSyncNotice(enableSync: Boolean) {
        store.updateData { it.copy(firstSyncNoticeShown = true, syncEnabled = enableSync) }
        if (enableSync) requestSync()
    }

    suspend fun setSyncEnabled(enabled: Boolean) {
        val accountId = currentAccount?.accountId
        store.updateData { data ->
            var updated = data.copy(syncEnabled = enabled, firstSyncNoticeShown = true)
            if (enabled && accountId != null && data.ownerAccountId == accountId &&
                data.syncCursor == 0L
            ) {
                // 清雲端後重新開啟：本機全量重新上傳，避免只 pull 空雲端造成分歧。
                updated = updated.copy(pendingOps = enqueueAllRecords(updated))
            }
            updated
        }
        if (enabled) {
            lastError = null
            refreshState()
            requestSync()
        }
    }

    /**
     * 異帳號衝突處理：[mergeIntoCurrent] 為 true 把本機資料併入目前帳號
     * （全量上傳含墓碑 + LWW 拉取）；false 保留本機並關閉同步。
     */
    suspend fun resolveAccountConflict(mergeIntoCurrent: Boolean) {
        val accountId = currentAccount?.accountId ?: return
        store.updateData { data ->
            if (mergeIntoCurrent) {
                val bound = data.copy(
                    ownerAccountId = accountId,
                    syncCursor = 0,
                    syncEnabled = true,
                    firstSyncNoticeShown = true,
                )
                bound.copy(pendingOps = enqueueAllRecords(bound))
            } else {
                data.copy(syncEnabled = false, firstSyncNoticeShown = true)
            }
        }
        if (mergeIntoCurrent) {
            lastError = null
            refreshState()
            requestSync()
        }
    }

    /**
     * 清除雲端成熟資料。[alsoClearLocal] 為 false 時只清雲端並關閉同步，
     * 本機保留且不會被自動推回；true 時雲端與本機一起清。
     * 回傳雲端清除筆數；失敗拋 [MatureSyncException] 供 UI 呈現。
     */
    suspend fun clearCloud(alsoClearLocal: Boolean): Int {
        val account = currentAccount ?: throw MatureSyncException(
            if (legacySession) MatureSyncError.ACCOUNT_REQUIRED else MatureSyncError.UNAUTHORIZED,
        )
        val token = accessTokenProvider() ?: throw MatureSyncException(MatureSyncError.UNAUTHORIZED)
        return syncMutex.withLock {
            val response = try {
                withContext(ioDispatcher) { cloud.clearMatureLibrary(token) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw MatureSyncException(classify(e))
            }
            store.updateData { data ->
                if (alsoClearLocal) {
                    data.copy(
                        favorites = emptyList(),
                        watchedEpisodes = emptyMap(),
                        history = emptyList(),
                        searchHistory = emptyList(),
                        pendingOps = emptyList(),
                        syncCursor = 0,
                        lastSyncAt = now(),
                        ownerAccountId = account.accountId,
                        firstSyncNoticeShown = true,
                    )
                } else {
                    data.copy(
                        pendingOps = emptyList(),
                        syncCursor = 0,
                        lastSyncAt = now(),
                        ownerAccountId = account.accountId,
                        syncEnabled = false,
                        firstSyncNoticeShown = true,
                    )
                }
            }
            lastError = null
            refreshState()
            logger.info { "Mature cloud cleared: records=${response.cleared} local=$alsoClearLocal" }
            response.cleared
        }
    }

    /** 清除本機成熟資料（收藏/歷史/搜尋/待傳），雲端與綁定不動。 */
    suspend fun clearLocalData() {
        syncMutex.withLock {
            store.updateData { data ->
                data.copy(
                    favorites = emptyList(),
                    watchedEpisodes = emptyMap(),
                    history = emptyList(),
                    searchHistory = emptyList(),
                    pendingOps = emptyList(),
                )
            }
        }
    }

    private suspend fun syncOnceCatching(pendingOnly: Boolean) {
        syncing = true
        refreshState()
        try {
            if (syncOnce(pendingOnly)) {
                consecutiveFailures = 0
                retryJob?.cancel()
                retryJob = null
                lastError = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = (e as? MatureSyncException)?.error ?: classify(e)
            lastError = error
            logger.warn { "Mature sync failed: category=$error" }
            if (error == MatureSyncError.NETWORK || error == MatureSyncError.REJECTED ||
                error == MatureSyncError.UNKNOWN
            ) {
                consecutiveFailures += 1
                val delayMillis = SyncBackoff.delayMillis(consecutiveFailures)
                retryJob?.cancel()
                retryJob = scope.launch(CoroutineName("MatureSyncer.retry")) {
                    delay(delayMillis)
                    requestSync()
                }
            }
        } finally {
            syncing = false
            refreshState()
        }
    }

    /** 回傳 true 表示有完成一次網路同步。 */
    private suspend fun syncOnce(pendingOnly: Boolean): Boolean = syncMutex.withLock {
        val account = currentAccount ?: return@withLock false
        var data = store.data.first()
        if (!data.syncEnabled || !data.firstSyncNoticeShown) return@withLock false
        val owner = data.ownerAccountId
        if (owner != null && owner != account.accountId) return@withLock false
        val wasBound = owner != null
        if (!wasBound) {
            // 首次合併：綁定帳號並把本機全量（含墓碑）入佇列，cursor=0 全量拉取 LWW。
            data = store.updateData { current ->
                if (current.ownerAccountId != null) {
                    current
                } else {
                    val bound = current.copy(ownerAccountId = account.accountId, syncCursor = 0)
                    bound.copy(pendingOps = enqueueAllRecords(bound))
                }
            }
            if (data.ownerAccountId != account.accountId) return@withLock false
        }
        val pendingSnapshot = data.pendingOps
        val changes = pendingSnapshot.latestPerSubject()
        if (pendingOnly && changes.isEmpty() && wasBound) return@withLock false

        val token = accessTokenProvider()
            ?: throw MatureSyncException(MatureSyncError.UNAUTHORIZED)
        val deviceId = deviceIdProvider()
        var cursor = data.syncCursor
        var sentCount = 0
        var receivedCount = 0
        for (batch in changes.chunked(MAX_CHANGES_PER_REQUEST).ifEmpty { listOf(emptyList()) }) {
            val requestCursor = cursor
            val response = withContext(ioDispatcher) {
                cloud.syncMatureLibrary(
                    accessToken = token,
                    request = WynimeMatureSyncRequest(
                        deviceId = deviceId,
                        cursor = requestCursor,
                        changes = batch.map { it.toWireChange() },
                    ),
                )
            }
            sentCount += batch.size
            receivedCount += response.records.size
            if (requestCursor > 0 && response.cursor < requestCursor &&
                batch.isEmpty() && response.records.isEmpty()
            ) {
                // 雲端已被清除（另一台清雲端）：本機一併清除，不把舊資料推回。
                store.updateData { current ->
                    current.copy(
                        favorites = emptyList(),
                        watchedEpisodes = emptyMap(),
                        history = emptyList(),
                        pendingOps = emptyList(),
                        syncCursor = 0,
                        lastSyncAt = now(),
                    )
                }
                logger.info { "Mature cloud clear detected; local library cleared" }
                return@withLock true
            }
            val acceptedIds = response.accepted.mapTo(HashSet()) { it.mutationId }
            val rejected = batch.filter { it.mutationId !in acceptedIds }
            val acceptedSubjects = batch
                .filter { it.mutationId in acceptedIds }
                .mapTo(HashSet()) { it.kind to it.ref }
            val resolvedOpIds = pendingSnapshot
                .filter { (it.kind to it.ref) in acceptedSubjects }
                .mapTo(HashSet()) { it.mutationId }
            cursor = response.cursor
            store.updateData { current ->
                applyRecords(current, response.records).copy(
                    pendingOps = current.pendingOps.filter { it.mutationId !in resolvedOpIds },
                    syncCursor = response.cursor,
                    lastSyncAt = now(),
                )
            }
            if (rejected.isNotEmpty()) {
                // 未被接受的待傳保留並以失敗呈現，不靜默遺失。
                throw MatureSyncException(MatureSyncError.REJECTED)
            }
        }
        logger.info {
            "Mature sync completed: sent=$sentCount received=$receivedCount " +
                "pending=${store.data.first().pendingOps.size}"
        }
        true
    }

    private fun enqueueAllRecords(data: MatureLibraryData): List<MaturePendingOp> {
        var pending = data.pendingOps
        for (favorite in data.favorites) {
            pending = pending.enqueueMatureOp(favorite.toPendingOp(mutationIdProvider()))
        }
        for (entry in data.history) {
            pending = pending.enqueueMatureOp(entry.toPendingOp(mutationIdProvider()))
        }
        return pending
    }

    private fun applyRecords(
        data: MatureLibraryData,
        records: List<WynimeMatureRecord>,
    ): MatureLibraryData {
        if (records.isEmpty()) return data
        var favorites = data.favorites
        var history = data.history
        for (record in records) {
            val ref = MatureSubjectRef(record.pluginId, record.subjectId)
            when (record.kind) {
                WIRE_KIND_FAVORITE -> {
                    val existing = favorites.firstOrNull { it.ref == ref }
                    if (existing == null || record.modifiedAt >= existing.updatedAt) {
                        val payload = record.payload
                        favorites = favorites.filter { it.ref != ref } + MatureFavorite(
                            ref = ref,
                            category = existing?.takeUnless { it.deleted }?.category ?: MatureFavoriteCategory.WISH,
                            title = payload?.title ?: existing?.title ?: "",
                            coverUrl = payload?.coverUrl ?: existing?.coverUrl,
                            coverTransform = payload?.coverTransform?.toDomain()
                                ?: existing?.coverTransform,
                            addedAt = payload?.addedAt ?: existing?.addedAt ?: record.modifiedAt,
                            updatedAt = record.modifiedAt,
                            deleted = record.deleted,
                        )
                    }
                }
                WIRE_KIND_HISTORY -> {
                    val existing = history.firstOrNull { it.ref == ref }
                    if (existing == null || record.modifiedAt >= existing.updatedAt) {
                        val payload = record.payload
                        history = history.filter { it.ref != ref } + MatureHistoryEntry(
                            ref = ref,
                            title = payload?.title ?: existing?.title ?: "",
                            coverUrl = payload?.coverUrl ?: existing?.coverUrl,
                            coverTransform = payload?.coverTransform?.toDomain()
                                ?: existing?.coverTransform,
                            episodeId = payload?.episodeId ?: existing?.episodeId,
                            episodeTitle = payload?.episodeTitle ?: existing?.episodeTitle,
                            positionMs = payload?.positionMs ?: existing?.positionMs ?: 0,
                            durationMs = payload?.durationMs ?: existing?.durationMs ?: 0,
                            updatedAt = record.modifiedAt,
                            deleted = record.deleted,
                        )
                    }
                }
                else -> Unit // 未知 kind 跳過，向前相容。
            }
        }
        return data.copy(favorites = favorites, history = history)
    }

    private fun refreshState() {
        val data = lastData
        val account = currentAccount
        val pendingCount = data?.pendingOps?.size ?: 0
        val phase = when {
            account == null ->
                if (legacySession) MatureSyncPhase.ACCOUNT_REQUIRED else MatureSyncPhase.SIGNED_OUT
            data != null && !data.syncEnabled -> MatureSyncPhase.DISABLED
            data?.ownerAccountId != null && data.ownerAccountId != account.accountId ->
                MatureSyncPhase.ACCOUNT_CONFLICT
            data != null && !data.firstSyncNoticeShown ->
                MatureSyncPhase.NEEDS_FIRST_SYNC_NOTICE
            syncing -> MatureSyncPhase.SYNCING
            lastError != null -> MatureSyncPhase.FAILED
            pendingCount > 0 -> MatureSyncPhase.PENDING
            else -> MatureSyncPhase.SYNCED
        }
        _state.value = MatureSyncState(
            phase = phase,
            pendingCount = pendingCount,
            lastSyncAtMillis = data?.lastSyncAt,
            lastError = lastError,
            signedInAccountId = account?.accountId,
            signedInEmail = account?.email,
            ownerAccountId = data?.ownerAccountId,
            syncEnabled = data?.syncEnabled ?: true,
            firstSyncNoticeShown = data?.firstSyncNoticeShown ?: false,
        )
        _syncStatus.value = CloudSyncParticipantStatus(
            phase = when (phase) {
                MatureSyncPhase.SYNCING -> CloudSyncPhase.SYNCING
                MatureSyncPhase.FAILED -> CloudSyncPhase.FAILED
                MatureSyncPhase.PENDING -> CloudSyncPhase.PENDING
                else -> CloudSyncPhase.SYNCED
            },
            pendingCount = pendingCount,
            lastSuccessAtMillis = data?.lastSyncAt,
            lastError = lastError?.name,
        )
    }

    private fun classify(e: Exception): MatureSyncError = when {
        e is ClientRequestException && e.response.status == HttpStatusCode.Unauthorized ->
            MatureSyncError.UNAUTHORIZED
        e is ClientRequestException && e.response.status == HttpStatusCode.Forbidden ->
            MatureSyncError.ACCOUNT_REQUIRED
        e is ClientRequestException -> MatureSyncError.UNKNOWN
        else -> MatureSyncError.NETWORK
    }

    private companion object {
        val logger = logger<MatureSyncer>()
        const val MAX_CHANGES_PER_REQUEST = 100
        const val WIRE_KIND_FAVORITE = "favorite"
        const val WIRE_KIND_HISTORY = "history"
    }
}

/** 同一作品同一種類只送最新一筆（歷史進度合併）。 */
internal fun List<MaturePendingOp>.latestPerSubject(): List<MaturePendingOp> =
    groupBy { it.kind to it.ref }
        .values
        .map { ops -> ops.maxBy { it.modifiedAt } }
        .sortedBy { it.modifiedAt }

/**
 * 待傳變更轉 wire 格式。刪除不帶 payload；payload 欄位依 kind 白名單
 * 只帶該 kind 欄位，超長欄位截斷/捨棄，避免整批被後端拒絕。
 */
internal fun MaturePendingOp.toWireChange(): WynimeMatureChange {
    val wirePayload = if (deleted) {
        null
    } else {
        (payload ?: MatureSyncPayload(title = ref.subjectId)).let { snapshot ->
            WynimeMaturePayload(
                title = snapshot.title.ifBlank { ref.subjectId }.take(512),
                coverUrl = snapshot.coverUrl?.takeIf { it.length <= 2048 },
                coverTransform = snapshot.coverTransform
                    ?.takeIf {
                        (it.keyBase64?.length ?: 0) <= 512 && (it.ivBase64?.length ?: 0) <= 512
                    }
                    ?.let {
                        WynimeMatureCoverTransform(
                            kind = it.kind.name,
                            keyBase64 = it.keyBase64,
                            ivBase64 = it.ivBase64,
                        )
                    },
                addedAt = snapshot.addedAt.takeIf { kind == MatureSyncKind.FAVORITE },
                episodeId = snapshot.episodeId?.take(256)
                    .takeIf { kind == MatureSyncKind.HISTORY },
                episodeTitle = snapshot.episodeTitle?.take(512)
                    .takeIf { kind == MatureSyncKind.HISTORY },
                positionMs = if (kind == MatureSyncKind.HISTORY) {
                    snapshot.positionMs.coerceAtLeast(0)
                } else {
                    0
                },
                durationMs = if (kind == MatureSyncKind.HISTORY) {
                    snapshot.durationMs.coerceAtLeast(0)
                } else {
                    0
                },
            )
        }
    }
    return WynimeMatureChange(
        mutationId = mutationId,
        kind = when (kind) {
            MatureSyncKind.FAVORITE -> "favorite"
            MatureSyncKind.HISTORY -> "history"
        },
        pluginId = ref.pluginId,
        subjectId = ref.subjectId,
        modifiedAt = modifiedAt.coerceAtLeast(0),
        deleted = deleted,
        payload = wirePayload,
    )
}

internal fun WynimeMatureCoverTransform.toDomain(): MatureCoverTransform? {
    val domainKind = MatureCoverTransform.Kind.entries.firstOrNull { it.name == kind }
        ?: return null
    return MatureCoverTransform(kind = domainKind, keyBase64 = keyBase64, ivBase64 = ivBase64)
}
