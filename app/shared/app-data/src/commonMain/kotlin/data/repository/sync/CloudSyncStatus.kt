package com.wynime.app.data.repository.sync

import kotlinx.coroutines.flow.StateFlow
import kotlin.math.min
import kotlin.random.Random

/** 四態同步指示的共用模型：一般模式收藏/播放與成熟模式 syncer 共用同一套呈現。 */
enum class CloudSyncPhase {
    /** 已同步（含上次成功時間）。 */
    SYNCED,

    /** 同步中。 */
    SYNCING,

    /** 有待傳變更尚未送出。 */
    PENDING,

    /** 最近一次同步失敗，等待退避重試或手動重試。 */
    FAILED,
}

data class CloudSyncParticipantStatus(
    val phase: CloudSyncPhase = CloudSyncPhase.SYNCED,
    val pendingCount: Int = 0,
    val lastSuccessAtMillis: Long? = null,
    val lastError: String? = null,
    val nextRetryAtMillis: Long? = null,
)

/**
 * 可被 [com.wynime.app.domain.session.WynimeCloudSyncLifecycle] 定期觸發的同步參與者。
 * 成熟模式 syncer 以此介面接入共用前景排程/網路恢復觸發，不另建一套計時器。
 */
interface PeriodicSyncParticipant {
    val syncStatus: StateFlow<CloudSyncParticipantStatus>

    /**
     * 是否計入一般模式的聚合同步狀態。成熟模式參與者回傳 false：
     * 共用前景排程與網路恢復觸發，但待傳筆數與失敗不進一般模式 UI。
     */
    val includeInAggregateStatus: Boolean get() = true

    /** 請求一次輕量 cursor pull/push；實作自行做冷卻合併與登入檢查。 */
    fun requestSync()

    /** 離開 app 時推送待傳變更；預設不做事（一般模式 syncer 由 lifecycle 直接呼叫）。 */
    suspend fun flushPending() {}

    /** app 前景狀態變化通知；回前景時可觸發 pull。 */
    fun onForegroundChanged(active: Boolean) {}
}

data class CloudSyncStatus(
    val phase: CloudSyncPhase = CloudSyncPhase.SYNCED,
    val pendingCount: Int = 0,
    val lastSuccessAtMillis: Long? = null,
    val lastError: String? = null,
    val signedIn: Boolean = false,
) {
    companion object {
        fun aggregate(
            participants: List<CloudSyncParticipantStatus>,
            signedIn: Boolean,
        ): CloudSyncStatus {
            val pending = participants.sumOf { it.pendingCount }
            val phase = when {
                participants.any { it.phase == CloudSyncPhase.SYNCING } -> CloudSyncPhase.SYNCING
                participants.any { it.phase == CloudSyncPhase.FAILED } -> CloudSyncPhase.FAILED
                pending > 0 -> CloudSyncPhase.PENDING
                else -> CloudSyncPhase.SYNCED
            }
            return CloudSyncStatus(
                phase = phase,
                pendingCount = pending,
                // 全體「上次同步」取各參與者中較舊者，避免某一管線剛成功掩蓋另一管線的舊資料。
                lastSuccessAtMillis = participants.mapNotNull { it.lastSuccessAtMillis }.minOrNull(),
                lastError = participants.firstNotNullOfOrNull { it.lastError },
                signedIn = signedIn,
            )
        }
    }
}

/** 失敗退避：指數成長 + jitter，上限封頂。純函數供單元測試。 */
object SyncBackoff {
    const val BASE_DELAY_MILLIS: Long = 5_000L
    const val MAX_DELAY_MILLIS: Long = 5 * 60_000L

    /**
     * @param consecutiveFailures 從 1 起算的連續失敗次數。
     * @param jitterFraction 0.0..1.0，實際延遲在 [base/2, base] 區間取樣，避免多裝置同秒重試。
     */
    fun delayMillis(consecutiveFailures: Int, jitterFraction: Double = Random.nextDouble()): Long {
        val attempt = consecutiveFailures.coerceAtLeast(1)
        var exponential = BASE_DELAY_MILLIS
        repeat(attempt - 1) {
            exponential = min(MAX_DELAY_MILLIS, exponential * 2)
        }
        val capped = min(MAX_DELAY_MILLIS, exponential)
        val fraction = jitterFraction.coerceIn(0.0, 1.0)
        return (capped / 2 + (capped / 2 * fraction)).toLong().coerceAtLeast(1_000L)
    }
}
