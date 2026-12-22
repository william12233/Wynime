package com.wynime.app.data.repository.subject

import com.wynime.datasources.api.topic.UnifiedCollectionType

enum class BangumiTrackingConflictPolicy {
    LOCAL_FIRST,
    BANGUMI_FIRST,
    LATEST_WINS,
}

data class BangumiTrackingLocalSnapshot(
    val subjectId: Int,
    val type: UnifiedCollectionType,
    val lastUpdated: Long,
)

data class BangumiTrackingRemoteSnapshot(
    val subjectId: Int,
    val type: UnifiedCollectionType,
    val updatedAt: Long,
    val rate: Int = 0,
    val comment: String? = null,
    val tags: List<String> = emptyList(),
    val isPrivate: Boolean = false,
)

data class BangumiTrackingTombstoneSnapshot(
    val deletedAt: Long,
)

data class BangumiTrackingBaselineSnapshot(
    val type: UnifiedCollectionType?,
    val syncedAt: Long,
    val remoteUpdatedAt: Long?,
)

sealed interface BangumiTrackingSyncAction {
    data object NoOp : BangumiTrackingSyncAction
    data class UpsertRemote(val type: UnifiedCollectionType) : BangumiTrackingSyncAction
    data class ApplyRemote(val type: UnifiedCollectionType) : BangumiTrackingSyncAction
    data object DeleteRemote : BangumiTrackingSyncAction
    data object MarkLocalUntracked : BangumiTrackingSyncAction
    data object Conflict : BangumiTrackingSyncAction
}

data class BangumiTrackingSyncPlan(
    val subjectId: Int,
    val action: BangumiTrackingSyncAction,
    val conflict: Boolean,
)

object BangumiTrackingSyncEngine {
    fun plan(
        policy: BangumiTrackingConflictPolicy,
        local: BangumiTrackingLocalSnapshot?,
        remote: BangumiTrackingRemoteSnapshot?,
        tombstone: BangumiTrackingTombstoneSnapshot?,
        baseline: BangumiTrackingBaselineSnapshot? = null,
    ): BangumiTrackingSyncPlan {
        val subjectId = local?.subjectId ?: remote?.subjectId ?: error("A sync plan needs a subject id")
        val localTracked = local?.takeUnless { it.type == UnifiedCollectionType.NOT_COLLECTED }

        val action = when (policy) {
            BangumiTrackingConflictPolicy.LOCAL_FIRST -> when {
                tombstone != null -> BangumiTrackingSyncAction.DeleteRemote

                localTracked != null && localTracked.type != remote?.type ->
                    BangumiTrackingSyncAction.UpsertRemote(localTracked.type)

                localTracked != null && remote == null ->
                    BangumiTrackingSyncAction.UpsertRemote(localTracked.type)

                localTracked == null && remote != null ->
                    BangumiTrackingSyncAction.ApplyRemote(remote.type)

                else -> BangumiTrackingSyncAction.NoOp
            }

            BangumiTrackingConflictPolicy.BANGUMI_FIRST -> when {
                remote != null && remote.type != localTracked?.type ->
                    BangumiTrackingSyncAction.ApplyRemote(remote.type)

                remote == null && localTracked != null ->
                    BangumiTrackingSyncAction.MarkLocalUntracked

                else -> BangumiTrackingSyncAction.NoOp
            }

            BangumiTrackingConflictPolicy.LATEST_WINS -> latestWins(
                local = localTracked,
                remote = remote,
                tombstone = tombstone,
                baseline = baseline,
            )
        }

        return BangumiTrackingSyncPlan(
            subjectId = subjectId,
            action = action,
            conflict = action is BangumiTrackingSyncAction.Conflict ||
                (localTracked != null && remote != null && localTracked.type != remote.type),
        )
    }

    private fun latestWins(
        local: BangumiTrackingLocalSnapshot?,
        remote: BangumiTrackingRemoteSnapshot?,
        tombstone: BangumiTrackingTombstoneSnapshot?,
        baseline: BangumiTrackingBaselineSnapshot?,
    ): BangumiTrackingSyncAction {
        if (local == null && remote == null) return BangumiTrackingSyncAction.NoOp

        if (tombstone != null) {
            if (remote == null || tombstone.deletedAt > remote.updatedAt) {
                return BangumiTrackingSyncAction.DeleteRemote
            }
            if (tombstone.deletedAt < remote.updatedAt) {
                return BangumiTrackingSyncAction.ApplyRemote(remote.type)
            }
            return BangumiTrackingSyncAction.Conflict
        }

        if (local == null) return BangumiTrackingSyncAction.ApplyRemote(remote!!.type)
        if (remote == null) {
            val localChangedAfterBaseline = baseline == null ||
                baseline.type != local.type ||
                local.lastUpdated > baseline.syncedAt
            return if (localChangedAfterBaseline) {
                BangumiTrackingSyncAction.UpsertRemote(local.type)
            } else {

                BangumiTrackingSyncAction.MarkLocalUntracked
            }
        }

        if (local.type == remote.type) return BangumiTrackingSyncAction.NoOp

        return when {
            local.lastUpdated > remote.updatedAt -> BangumiTrackingSyncAction.UpsertRemote(local.type)
            local.lastUpdated < remote.updatedAt -> BangumiTrackingSyncAction.ApplyRemote(remote.type)

            else -> BangumiTrackingSyncAction.Conflict
        }
    }
}
