package com.wynime.app.data.repository.player

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import com.wynime.app.data.models.player.EpisodeHistory
import com.wynime.app.data.persistent.database.dao.PlaybackHistoryDao
import com.wynime.app.data.persistent.database.dao.toEntity
import com.wynime.app.data.persistent.database.dao.toEpisodeHistory
import com.wynime.app.data.persistent.database.dao.toPendingOp
import com.wynime.app.data.repository.Repository
import com.wynime.utils.logging.info
import com.wynime.utils.platform.currentTimeMillis

@Serializable
data class EpisodeHistories(

    val histories: List<EpisodeHistory> = emptyList(),
    val lastSyncAtMillis: Long = 0,
    // 播放同步 cursor 依帳號分開保存，換帳號不共用 cursor 跳過變更。
    val cursorByAccountKey: Map<String, Long> = emptyMap(),
    val activeAccountKey: String? = null,
) {
    companion object {
        val Empty = EpisodeHistories()
    }
}

sealed class PlaybackHistoryPendingOp {
    abstract val id: Long
    abstract val episodeId: Int
    abstract val subjectId: Int?
    abstract val baseRevision: Long
    abstract val versionMillis: Long
    abstract val accountKey: String?

    data class Upsert(
        override val id: Long,
        override val episodeId: Int,
        override val subjectId: Int,
        val episodeSort: Float? = null,
        val subjectName: String? = null,
        val subjectImageUrl: String? = null,
        val episodeName: String? = null,
        val positionMillis: Long,
        val durationMillis: Long,
        val updatedAtMillis: Long,
        override val baseRevision: Long = 0,
        override val accountKey: String? = null,
    ) : PlaybackHistoryPendingOp() {
        override val versionMillis: Long get() = updatedAtMillis
    }

    data class Delete(
        override val id: Long,
        override val episodeId: Int,
        val deletedAtMillis: Long,
        override val subjectId: Int? = null,
        override val baseRevision: Long = 0,
        override val accountKey: String? = null,
    ) : PlaybackHistoryPendingOp() {
        override val versionMillis: Long get() = deletedAtMillis
    }
}

interface EpisodePlayHistoryRepository {
    val flow: Flow<List<EpisodeHistory>>
    val allHistoriesFlow: Flow<List<EpisodeHistory>>

    fun flowByEpisodeIds(episodeIds: Collection<Int>): Flow<List<EpisodeHistory>>
    val pendingOpsFlow: Flow<List<PlaybackHistoryPendingOp>>
    val lastSyncAtMillisFlow: Flow<Long>

    suspend fun clear()

    suspend fun remove(episodeId: Int)

    suspend fun removeAll(episodeIds: Collection<Int>)

    suspend fun saveOrUpdate(
        episodeId: Int,
        positionMillis: Long,
        subjectId: Int? = null,
        episodeSort: Float? = null,
        subjectName: String? = null,
        subjectImageUrl: String? = null,
        episodeName: String? = null,
        durationMillis: Long? = null,
    )

    suspend fun applySyncResult(
        sentPendingOpIds: Collection<Long>,
        records: List<EpisodeHistory>,
        nextSyncAtMillis: Long,
    )

    suspend fun deletePendingOps(ids: Collection<Long>)

    suspend fun getPositionMillisByEpisodeId(episodeId: Int): Long?

    /** 目前帳號的同步 cursor；未登入/舊資料回傳共用值。 */
    suspend fun cursorForAccount(accountKey: String?): Long = lastSyncAtMillisFlow.first()

    /** 首次以某帳號同步時，把未標帳號的舊 record/pending 收養到該帳號。 */
    suspend fun adoptUnscopedRows(accountKey: String) {}

    /** 登出時清除該帳號的本機播放 record/pending/cursor。 */
    suspend fun clearAccountData(accountKey: String) {}
}

/** syncIdentity（account:<id>:<linked> 或 legacy token）轉播放歷史 accountKey，不存 token 本身。 */
internal fun playbackAccountKey(syncIdentity: String?): String? = when {
    syncIdentity.isNullOrBlank() -> null
    syncIdentity.startsWith("account:") -> syncIdentity.substringBeforeLast(':')
    else -> "legacy:" + syncIdentity.hashCode().toUInt().toString(16)
}

/** record/pending 是否屬於目前帳號（未標記者視為待收養，僅在無其他帳號標記時顯示）。 */
internal fun isVisibleForAccount(rowAccountKey: String?, currentAccountKey: String?): Boolean =
    rowAccountKey == null || rowAccountKey == currentAccountKey


class EpisodePlayHistoryRepositoryImpl(
    private val dataStore: DataStore<EpisodeHistories>,
    private val playbackHistoryDao: PlaybackHistoryDao,
    private val nowMillis: () -> Long = { currentTimeMillis() },
    private val onDirtyChanged: () -> Unit = {},
    private val accountKeyFlow: Flow<String?> = flowOf(null),
    private val accountKeyProvider: suspend () -> String? = { accountKeyFlow.first() },
) : Repository(), EpisodePlayHistoryRepository {
    private val legacyMigrationMutex = Mutex()
    private var legacyMigrationChecked = false

    override val allHistoriesFlow: Flow<List<EpisodeHistory>> =
        combine(playbackHistoryDao.allRecordsFlow(), accountKeyFlow.distinctUntilChanged()) { records, key ->
            records.filter { isVisibleForAccount(it.accountKey, key) }.map { it.toEpisodeHistory() }
        }
    override val flow: Flow<List<EpisodeHistory>> =
        combine(playbackHistoryDao.activeRecordsFlow(), accountKeyFlow.distinctUntilChanged()) { records, key ->
            records.filter { isVisibleForAccount(it.accountKey, key) }.map { it.toEpisodeHistory() }
        }
    override fun flowByEpisodeIds(episodeIds: Collection<Int>): Flow<List<EpisodeHistory>> {
        if (episodeIds.isEmpty()) return flowOf(emptyList())
        return combine(
            playbackHistoryDao.activeRecordsFlowByEpisodeIds(episodeIds),
            accountKeyFlow.distinctUntilChanged(),
        ) { records, key ->
            records.filter { isVisibleForAccount(it.accountKey, key) }.map { it.toEpisodeHistory() }
        }
    }
    override val pendingOpsFlow: Flow<List<PlaybackHistoryPendingOp>> =
        combine(playbackHistoryDao.pendingOpsFlow(), accountKeyFlow.distinctUntilChanged()) { ops, key ->
            ops.filter { isVisibleForAccount(it.accountKey, key) }.map { it.toPendingOp() }
        }
    override val lastSyncAtMillisFlow: Flow<Long> =
        combine(dataStore.data, accountKeyFlow.distinctUntilChanged()) { store, key ->
            if (key == null) store.lastSyncAtMillis else store.cursorByAccountKey[key] ?: 0L
        }

    override suspend fun cursorForAccount(accountKey: String?): Long {
        val store = dataStore.data.first()
        return if (accountKey == null) store.lastSyncAtMillis
        else store.cursorByAccountKey[accountKey] ?: 0L
    }

    override suspend fun adoptUnscopedRows(accountKey: String) {
        ensureLegacyDataStoreMigrated()
        playbackHistoryDao.adoptUnscopedRecords(accountKey)
        playbackHistoryDao.adoptUnscopedPendingOps(accountKey)
        dataStore.updateData { store ->
            // 舊共用 cursor 收養到首個帳號；之後各帳號 cursor 獨立。
            if (accountKey in store.cursorByAccountKey) {
                store.copy(activeAccountKey = accountKey)
            } else {
                store.copy(
                    activeAccountKey = accountKey,
                    cursorByAccountKey = store.cursorByAccountKey +
                        (accountKey to store.lastSyncAtMillis),
                )
            }
        }
    }

    override suspend fun clearAccountData(accountKey: String) {
        ensureLegacyDataStoreMigrated()
        playbackHistoryDao.deleteRecordsByAccountKey(accountKey)
        playbackHistoryDao.deletePendingOpsByAccountKey(accountKey)
        dataStore.updateData { store ->
            store.copy(
                cursorByAccountKey = store.cursorByAccountKey - accountKey,
                activeAccountKey = store.activeAccountKey?.takeUnless { it == accountKey },
                lastSyncAtMillis = if (store.activeAccountKey == accountKey) 0L else store.lastSyncAtMillis,
            )
        }
    }

    override suspend fun clear() {
        ensureLegacyDataStoreMigrated()
        val currentKey = accountKeyProvider()
        val activeHistories = playbackHistoryDao.getActiveRecords()
            .filter { isVisibleForAccount(it.accountKey, currentKey) }
            .map { it.toEpisodeHistory() }
        if (activeHistories.isEmpty()) return

        val now = nowMillis()
        playbackHistoryDao.upsertRecordsAndReplacePendingOps(
            activeHistories.map { history ->
                history.copy(deletedAtMillis = now, isDirty = false).toEntity()
            },
            activeHistories.filter { it.subjectId != null }.map { history ->
                PlaybackHistoryPendingOp.Delete(
                    id = 0,
                    episodeId = history.episodeId,
                    subjectId = history.subjectId,
                    baseRevision = history.serverRevision,
                    deletedAtMillis = now,
                    accountKey = history.accountKey ?: currentKey,
                ).toEntity()
            },
        )
        onDirtyChanged()
    }

    override suspend fun remove(episodeId: Int) {
        removeAll(listOf(episodeId))
    }

    override suspend fun removeAll(episodeIds: Collection<Int>) {
        ensureLegacyDataStoreMigrated()
        if (episodeIds.isEmpty()) return

        val now = nowMillis()
        val idSet = episodeIds.toSet()
        val currentKey = accountKeyProvider()
        val histories = idSet.mapNotNull { playbackHistoryDao.getRecordByEpisodeId(it) }
            .filter { isVisibleForAccount(it.accountKey, currentKey) }
            .map { it.toEpisodeHistory() }
            .filterNot(EpisodeHistory::isDeleted)
        if (histories.isEmpty()) return

        logger.info { "remove play progress for episodes $idSet" }
        playbackHistoryDao.upsertRecordsAndReplacePendingOps(
            histories.map { history ->
                history.copy(deletedAtMillis = now, isDirty = false).toEntity()
            },
            histories.filter { it.subjectId != null }.map { history ->
                PlaybackHistoryPendingOp.Delete(
                    id = 0,
                    episodeId = history.episodeId,
                    subjectId = history.subjectId,
                    baseRevision = history.serverRevision,
                    deletedAtMillis = now,
                    accountKey = history.accountKey ?: currentKey,
                ).toEntity()
            },
        )
        onDirtyChanged()
    }

    override suspend fun saveOrUpdate(
        episodeId: Int,
        positionMillis: Long,
        subjectId: Int?,
        episodeSort: Float?,
        subjectName: String?,
        subjectImageUrl: String?,
        episodeName: String?,
        durationMillis: Long?,
    ) {
        ensureLegacyDataStoreMigrated()
        val now = nowMillis()
        val currentKey = accountKeyProvider()
        // 他帳號的同集 record 不繼承 metadata/revision，避免串帳號。
        val existing = playbackHistoryDao.getRecordByEpisodeId(episodeId)?.toEpisodeHistory()
            ?.takeIf { isVisibleForAccount(it.accountKey, currentKey) }
        val episodeHistory = EpisodeHistory(
            episodeId = episodeId,
            positionMillis = positionMillis,
            subjectId = subjectId ?: existing?.subjectId,
            episodeSort = episodeSort ?: existing?.episodeSort,
            subjectName = subjectName ?: existing?.subjectName,
            subjectImageUrl = subjectImageUrl ?: existing?.subjectImageUrl,
            episodeName = episodeName ?: existing?.episodeName,
            durationMillis = durationMillis ?: existing?.durationMillis,
            updatedAtMillis = now,
            deletedAtMillis = null,
            serverRevision = existing?.serverRevision ?: 0,
            isDirty = false,
            accountKey = currentKey ?: existing?.accountKey,
        )
        if (existing != null && episodeHistory.copy(updatedAtMillis = existing.updatedAtMillis) == existing) return
        logger.info { "save or update play progress $episodeHistory" }
        val pendingOp = episodeHistory.toPendingUpsertOrNull()
        if (pendingOp == null) {
            playbackHistoryDao.upsertRecord(episodeHistory.toEntity())
        } else {
            playbackHistoryDao.upsertRecordsAndReplacePendingOps(
                listOf(episodeHistory.toEntity()),
                listOf(pendingOp.toEntity()),
            )
            onDirtyChanged()
        }
    }

    override suspend fun applySyncResult(
        sentPendingOpIds: Collection<Long>,
        records: List<EpisodeHistory>,
        nextSyncAtMillis: Long,
    ) {
        ensureLegacyDataStoreMigrated()
        if (sentPendingOpIds.isNotEmpty()) {
            playbackHistoryDao.deletePendingOpsByIds(sentPendingOpIds)
        }

        val currentKey = accountKeyProvider()
        val pendingEpisodeIds = playbackHistoryDao.getPendingOps()
            .filter { isVisibleForAccount(it.accountKey, currentKey) }
            .mapTo(mutableSetOf()) { it.episodeId }
        playbackHistoryDao.upsertRecords(
            records
                .filter { it.episodeId !in pendingEpisodeIds }
                .map { remote ->
                    val local = playbackHistoryDao.getRecordByEpisodeId(remote.episodeId)?.toEpisodeHistory()
                        ?.takeIf { isVisibleForAccount(it.accountKey, currentKey) }
                    remote.copy(
                        subjectId = remote.subjectId ?: local?.subjectId,
                        episodeSort = remote.episodeSort ?: local?.episodeSort,
                        subjectName = remote.subjectName ?: local?.subjectName,
                        subjectImageUrl = remote.subjectImageUrl ?: local?.subjectImageUrl,
                        episodeName = remote.episodeName ?: local?.episodeName,
                        durationMillis = remote.durationMillis ?: local?.durationMillis,
                        isDirty = false,
                        accountKey = currentKey ?: local?.accountKey,
                    ).toEntity()
                },
        )
        dataStore.updateData { current ->
            current.copy(
                lastSyncAtMillis = nextSyncAtMillis,
                activeAccountKey = currentKey ?: current.activeAccountKey,
                cursorByAccountKey = if (currentKey == null) {
                    current.cursorByAccountKey
                } else {
                    current.cursorByAccountKey + (currentKey to nextSyncAtMillis)
                },
            )
        }
    }

    override suspend fun deletePendingOps(ids: Collection<Long>) {
        ensureLegacyDataStoreMigrated()
        if (ids.isEmpty()) return
        playbackHistoryDao.deletePendingOpsByIds(ids)
    }

    override suspend fun getPositionMillisByEpisodeId(episodeId: Int): Long? {
        ensureLegacyDataStoreMigrated()
        val currentKey = accountKeyProvider()
        return playbackHistoryDao.getRecordByEpisodeId(episodeId)
            ?.takeIf { isVisibleForAccount(it.accountKey, currentKey) }
            ?.toEpisodeHistory()
            ?.takeUnless(EpisodeHistory::isDeleted)
            ?.positionMillis
            ?.also {
                logger.info { "load play progress for episode $episodeId: positionMillis=$it" }
            }
    }

    private fun EpisodeHistory.toPendingUpsertOrNull(): PlaybackHistoryPendingOp.Upsert? {
        val subjectId = subjectId ?: return null
        val durationMillis = durationMillis ?: return null
        return PlaybackHistoryPendingOp.Upsert(
            id = 0,
            episodeId = episodeId,
            subjectId = subjectId,
            episodeSort = episodeSort,
            subjectName = subjectName,
            subjectImageUrl = subjectImageUrl,
            episodeName = episodeName,
            positionMillis = positionMillis,
            durationMillis = durationMillis,
            updatedAtMillis = updatedAtMillis,
            baseRevision = serverRevision,
            accountKey = accountKey,
        )
    }

    private suspend fun ensureLegacyDataStoreMigrated() {
        if (legacyMigrationChecked) return
        legacyMigrationMutex.withLock {
            if (legacyMigrationChecked) return@withLock

            val legacyHistories = dataStore.data.first().histories
            if (legacyHistories.isNotEmpty() && playbackHistoryDao.allRecordsFlow().first().isEmpty()) {
                val migratedHistories = legacyHistories.map { it.copy(isDirty = false) }
                playbackHistoryDao.upsertRecords(migratedHistories.map { it.toEntity() })

                val pendingOps = migratedHistories
                    .filterNot(EpisodeHistory::isDeleted)
                    .mapNotNull { it.toPendingUpsertOrNull() }
                if (pendingOps.isNotEmpty()) {
                    playbackHistoryDao.replacePendingOps(pendingOps.map { it.toEntity() })
                    onDirtyChanged()
                }
            }
            if (legacyHistories.isNotEmpty()) {
                dataStore.updateData { current -> current.copy(histories = emptyList()) }
            }
            legacyMigrationChecked = true
        }
    }
}
