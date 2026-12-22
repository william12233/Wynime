package com.wynime.app.data.persistent.database.dao

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import com.wynime.app.data.models.player.EpisodeHistory
import com.wynime.app.data.repository.player.PlaybackHistoryPendingOp
import com.wynime.utils.platform.annotations.TestOnly

@Entity(
    tableName = "playback_history_record",
    indices = [
        Index(value = ["episodeId"], unique = true),
        Index(value = ["updatedAtMillis"]),
        Index(value = ["deletedAtMillis"]),
    ],
)
data class PlaybackHistoryRecordEntity(
    @PrimaryKey val episodeId: Int,
    val positionMillis: Long,
    val subjectId: Int? = null,
    val episodeSort: Float? = null,
    val subjectName: String? = null,
    val subjectImageUrl: String? = null,
    val episodeName: String? = null,
    val durationMillis: Long? = null,
    val updatedAtMillis: Long = 0,
    val deletedAtMillis: Long? = null,
    @ColumnInfo(defaultValue = "0") val serverRevision: Long = 0,
    val accountKey: String? = null,
)

@Entity(
    tableName = "playback_history_pending_op",
    indices = [
        Index(value = ["id"], unique = true),
        Index(value = ["episodeId"]),
    ],
)
data class PlaybackHistoryPendingOpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val opType: String,
    val episodeId: Int,
    val subjectId: Int? = null,
    val episodeSort: Float? = null,
    val subjectName: String? = null,
    val subjectImageUrl: String? = null,
    val episodeName: String? = null,
    val positionMillis: Long? = null,
    val durationMillis: Long? = null,
    val updatedAtMillis: Long? = null,
    val deletedAtMillis: Long? = null,
    @ColumnInfo(defaultValue = "0") val baseRevision: Long = 0,
    val accountKey: String? = null,
)

@Dao
interface PlaybackHistoryDao {
    @Query("SELECT * FROM playback_history_record WHERE deletedAtMillis IS NULL ORDER BY updatedAtMillis DESC LIMIT :limit")
    fun activeRecordsFlow(limit: Int = Int.MAX_VALUE): Flow<List<PlaybackHistoryRecordEntity>>

    @Query("SELECT * FROM playback_history_record ORDER BY max(updatedAtMillis, coalesce(deletedAtMillis, 0)) DESC LIMIT :limit")
    fun allRecordsFlow(limit: Int = Int.MAX_VALUE): Flow<List<PlaybackHistoryRecordEntity>>

    @Query("SELECT * FROM playback_history_record WHERE episodeId = :episodeId LIMIT 1")
    suspend fun getRecordByEpisodeId(episodeId: Int): PlaybackHistoryRecordEntity?

    @Query("SELECT * FROM playback_history_record WHERE episodeId IN (:episodeIds) AND deletedAtMillis IS NULL")
    fun activeRecordsFlowByEpisodeIds(episodeIds: Collection<Int>): Flow<List<PlaybackHistoryRecordEntity>>

    @Query("SELECT * FROM playback_history_record WHERE deletedAtMillis IS NULL LIMIT :limit")
    suspend fun getActiveRecords(limit: Int = Int.MAX_VALUE): List<PlaybackHistoryRecordEntity>

    @Upsert
    suspend fun upsertRecord(record: PlaybackHistoryRecordEntity)

    @Upsert
    suspend fun upsertRecords(records: List<PlaybackHistoryRecordEntity>)

    @Query("SELECT * FROM playback_history_pending_op ORDER BY id ASC")
    fun pendingOpsFlow(): Flow<List<PlaybackHistoryPendingOpEntity>>

    @Query("SELECT * FROM playback_history_pending_op ORDER BY id ASC")
    suspend fun getPendingOps(): List<PlaybackHistoryPendingOpEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPendingOp(op: PlaybackHistoryPendingOpEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPendingOps(ops: List<PlaybackHistoryPendingOpEntity>): List<Long>

    @Query("DELETE FROM playback_history_pending_op WHERE episodeId = :episodeId")
    suspend fun deletePendingOpsByEpisodeId(episodeId: Int)

    @Query("DELETE FROM playback_history_pending_op WHERE id IN (:ids)")
    suspend fun deletePendingOpsByIds(ids: Collection<Long>)

    @Query("DELETE FROM playback_history_record WHERE accountKey = :accountKey")
    suspend fun deleteRecordsByAccountKey(accountKey: String)

    @Query("DELETE FROM playback_history_pending_op WHERE accountKey = :accountKey")
    suspend fun deletePendingOpsByAccountKey(accountKey: String)

    @Query("UPDATE playback_history_record SET accountKey = :accountKey WHERE accountKey IS NULL")
    suspend fun adoptUnscopedRecords(accountKey: String)

    @Query("UPDATE playback_history_pending_op SET accountKey = :accountKey WHERE accountKey IS NULL")
    suspend fun adoptUnscopedPendingOps(accountKey: String)

    @Transaction
    suspend fun upsertRecordsAndReplacePendingOps(
        records: List<PlaybackHistoryRecordEntity>,
        operations: List<PlaybackHistoryPendingOpEntity>,
    ) {
        upsertRecords(records)
        replacePendingOps(operations)
    }

    @Transaction
    suspend fun replacePendingOp(op: PlaybackHistoryPendingOpEntity): Long {
        deletePendingOpsByEpisodeId(op.episodeId)
        return insertPendingOp(op)
    }

    @Transaction
    suspend fun replacePendingOps(ops: List<PlaybackHistoryPendingOpEntity>): List<Long> {
        return ops.map { op ->
            deletePendingOpsByEpisodeId(op.episodeId)
            insertPendingOp(op)
        }
    }
}

fun PlaybackHistoryRecordEntity.toEpisodeHistory(): EpisodeHistory {
    return EpisodeHistory(
        episodeId = episodeId,
        positionMillis = positionMillis,
        subjectId = subjectId,
        episodeSort = episodeSort,
        subjectName = subjectName,
        subjectImageUrl = subjectImageUrl,
        episodeName = episodeName,
        durationMillis = durationMillis,
        updatedAtMillis = updatedAtMillis,
        deletedAtMillis = deletedAtMillis,
        serverRevision = serverRevision,
        isDirty = false,
        accountKey = accountKey,
    )
}

fun EpisodeHistory.toEntity(): PlaybackHistoryRecordEntity {
    return PlaybackHistoryRecordEntity(
        episodeId = episodeId,
        positionMillis = positionMillis,
        subjectId = subjectId,
        episodeSort = episodeSort,
        subjectName = subjectName,
        subjectImageUrl = subjectImageUrl,
        episodeName = episodeName,
        durationMillis = durationMillis,
        updatedAtMillis = updatedAtMillis,
        deletedAtMillis = deletedAtMillis,
        serverRevision = serverRevision,
        accountKey = accountKey,
    )
}

fun PlaybackHistoryPendingOpEntity.toPendingOp(): PlaybackHistoryPendingOp {
    return when (opType) {
        PlaybackHistoryPendingOpEntityType.Upsert -> PlaybackHistoryPendingOp.Upsert(
            id = id,
            episodeId = episodeId,
            subjectId = requireNotNull(subjectId) { "subjectId is required for upsert playback history op" },
            baseRevision = baseRevision,
            episodeSort = episodeSort,
            subjectName = subjectName,
            subjectImageUrl = subjectImageUrl,
            episodeName = episodeName,
            positionMillis = requireNotNull(positionMillis) { "positionMillis is required for upsert playback history op" },
            durationMillis = requireNotNull(durationMillis) { "durationMillis is required for upsert playback history op" },
            updatedAtMillis = requireNotNull(updatedAtMillis) { "updatedAtMillis is required for upsert playback history op" },
            accountKey = accountKey,
        )

        PlaybackHistoryPendingOpEntityType.Delete -> PlaybackHistoryPendingOp.Delete(
            id = id,
            episodeId = episodeId,
            subjectId = subjectId,
            baseRevision = baseRevision,
            deletedAtMillis = requireNotNull(deletedAtMillis) {
                "deletedAtMillis is required for delete playback history op"
            },
            accountKey = accountKey,
        )

        else -> error("Unknown playback history pending op type: $opType")
    }
}

fun PlaybackHistoryPendingOp.Upsert.toEntity(): PlaybackHistoryPendingOpEntity {
    return PlaybackHistoryPendingOpEntity(
        opType = PlaybackHistoryPendingOpEntityType.Upsert,
        episodeId = episodeId,
        subjectId = subjectId,
        episodeSort = episodeSort,
        subjectName = subjectName,
        subjectImageUrl = subjectImageUrl,
        episodeName = episodeName,
        positionMillis = positionMillis,
        durationMillis = durationMillis,
        updatedAtMillis = updatedAtMillis,
        baseRevision = baseRevision,
        accountKey = accountKey,
    )
}

fun PlaybackHistoryPendingOp.Delete.toEntity(): PlaybackHistoryPendingOpEntity {
    return PlaybackHistoryPendingOpEntity(
        opType = PlaybackHistoryPendingOpEntityType.Delete,
        episodeId = episodeId,
        subjectId = subjectId,
        deletedAtMillis = deletedAtMillis,
        baseRevision = baseRevision,
        accountKey = accountKey,
    )
}

private object PlaybackHistoryPendingOpEntityType {
    const val Upsert = "UPSERT"
    const val Delete = "DELETE"
}

@TestOnly
fun createMemoryPlaybackHistoryDao(): PlaybackHistoryDao {
    return object : PlaybackHistoryDao {
        private val recordsStore = MutableStateFlow(emptyList<PlaybackHistoryRecordEntity>())
        private val pendingOpsStore = MutableStateFlow(emptyList<PlaybackHistoryPendingOpEntity>())
        private var nextPendingOpId = 1L

        override fun activeRecordsFlow(limit: Int): Flow<List<PlaybackHistoryRecordEntity>> {
            return recordsStore.map { records ->
                records.filter { it.deletedAtMillis == null }.sortedByDescending { it.updatedAtMillis }.take(limit)
            }
        }

        override fun allRecordsFlow(limit: Int): Flow<List<PlaybackHistoryRecordEntity>> {
            return recordsStore.map { records ->
                records.sortedByDescending { maxOf(it.updatedAtMillis, it.deletedAtMillis ?: 0) }.take(limit)
            }
        }

        override suspend fun getRecordByEpisodeId(episodeId: Int): PlaybackHistoryRecordEntity? {
            return recordsStore.value.find { it.episodeId == episodeId }
        }

        override fun activeRecordsFlowByEpisodeIds(episodeIds: Collection<Int>): Flow<List<PlaybackHistoryRecordEntity>> {
            val ids = episodeIds.toSet()
            return recordsStore.map { records ->
                records.filter { it.deletedAtMillis == null && it.episodeId in ids }
            }
        }

        override suspend fun getActiveRecords(limit: Int): List<PlaybackHistoryRecordEntity> {
            return recordsStore.value.filter { it.deletedAtMillis == null }.take(limit)
        }

        override suspend fun upsertRecord(record: PlaybackHistoryRecordEntity) {
            recordsStore.value = recordsStore.value.upsertByEpisodeId(record)
        }

        override suspend fun upsertRecords(records: List<PlaybackHistoryRecordEntity>) {
            recordsStore.value = records.fold(recordsStore.value) { current, record ->
                current.upsertByEpisodeId(record)
            }
        }

        override fun pendingOpsFlow(): Flow<List<PlaybackHistoryPendingOpEntity>> {
            return pendingOpsStore
        }

        override suspend fun getPendingOps(): List<PlaybackHistoryPendingOpEntity> {
            return pendingOpsStore.value
        }

        override suspend fun insertPendingOp(op: PlaybackHistoryPendingOpEntity): Long {
            val id = nextPendingOpId++
            pendingOpsStore.value += op.copy(id = id)
            return id
        }

        override suspend fun insertPendingOps(ops: List<PlaybackHistoryPendingOpEntity>): List<Long> {
            return ops.map { insertPendingOp(it) }
        }

        override suspend fun deletePendingOpsByEpisodeId(episodeId: Int) {
            pendingOpsStore.value = pendingOpsStore.value.filterNot { it.episodeId == episodeId }
        }

        override suspend fun deletePendingOpsByIds(ids: Collection<Long>) {
            val idSet = ids.toSet()
            pendingOpsStore.value = pendingOpsStore.value.filterNot { it.id in idSet }
        }

        override suspend fun deleteRecordsByAccountKey(accountKey: String) {
            recordsStore.value = recordsStore.value.filterNot { it.accountKey == accountKey }
        }

        override suspend fun deletePendingOpsByAccountKey(accountKey: String) {
            pendingOpsStore.value = pendingOpsStore.value.filterNot { it.accountKey == accountKey }
        }

        override suspend fun adoptUnscopedRecords(accountKey: String) {
            recordsStore.value = recordsStore.value.map {
                if (it.accountKey == null) it.copy(accountKey = accountKey) else it
            }
        }

        override suspend fun adoptUnscopedPendingOps(accountKey: String) {
            pendingOpsStore.value = pendingOpsStore.value.map {
                if (it.accountKey == null) it.copy(accountKey = accountKey) else it
            }
        }

        private fun List<PlaybackHistoryRecordEntity>.upsertByEpisodeId(
            record: PlaybackHistoryRecordEntity,
        ): List<PlaybackHistoryRecordEntity> {
            val index = indexOfFirst { it.episodeId == record.episodeId }
            return if (index == -1) {
                this + record
            } else {
                toMutableList().apply { this[index] = record }
            }
        }
    }
}
