package com.wynime.app.domain.session

import com.wynime.app.data.repository.player.PlaybackHistorySyncer
import com.wynime.app.data.repository.subject.BangumiCollectionSyncer
import com.wynime.app.data.repository.sync.CloudSyncStatus
import com.wynime.app.data.repository.sync.PeriodicSyncParticipant
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.coroutineScope

/**
 * 一般模式（收藏+播放）與成熟模式共用的同步排程：
 * 前景定期輕量 cursor pull、網路恢復補傳、離開 app flush。
 * 成熟模式 syncer 以 [PeriodicSyncParticipant] 註冊接入，不另建計時器。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WynimeCloudSyncLifecycle(
    private val playback: PlaybackHistorySyncer,
    private val collections: BangumiCollectionSyncer,
    private val scope: CoroutineScope? = null,
    private val signedInFlow: Flow<Boolean> = flowOf(true),
    private val networkAvailableFlow: Flow<Boolean> = flowOf(true),
    initialParticipants: List<PeriodicSyncParticipant> = emptyList(),
    private val periodicPullIntervalMillis: Long = PERIODIC_PULL_INTERVAL_MILLIS,
) {
    private val flushMutex = Mutex()
    private val foreground = MutableStateFlow(false)
    private val signedIn = MutableStateFlow(false)
    private val participants = MutableStateFlow<List<PeriodicSyncParticipant>>(
        listOf<PeriodicSyncParticipant>(collections, playback) + initialParticipants,
    )
    /** 額外註冊的參與者（成熟模式等）；flush 與前景通知只送給這批。 */
    private val extraParticipants = MutableStateFlow(initialParticipants)
    private val _status = MutableStateFlow(CloudSyncStatus())
    val status: StateFlow<CloudSyncStatus> = _status.asStateFlow()

    init {
        scope?.launch(CoroutineName("WynimeCloudSyncLifecycle.signedIn")) {
            signedInFlow.distinctUntilChanged().collect { signedIn.value = it }
        }
        scope?.launch(CoroutineName("WynimeCloudSyncLifecycle.status")) {
            combine(participants, signedIn) { list, isSignedIn -> list to isSignedIn }
                .flatMapLatest { (list, isSignedIn) ->
                    // 不計入聚合的參與者（成熟模式）不影響一般模式同步指示。
                    val aggregated = list.filter { it.includeInAggregateStatus }
                    if (aggregated.isEmpty()) {
                        flowOf(CloudSyncStatus(signedIn = isSignedIn))
                    } else {
                        combine(aggregated.map { it.syncStatus }) { statuses ->
                            CloudSyncStatus.aggregate(statuses.toList(), isSignedIn)
                        }
                    }
                }
                .collect { _status.value = it }
        }
        scope?.launch(CoroutineName("WynimeCloudSyncLifecycle.periodicPull")) {
            while (true) {
                delay(periodicPullIntervalMillis)
                // 僅前景 + 已登入時定期 pull；各 syncer 內部再做 token/冷卻檢查。
                if (foreground.value && signedIn.value) requestAllSync()
            }
        }
        scope?.launch(CoroutineName("WynimeCloudSyncLifecycle.networkRecovery")) {
            var wasAvailable: Boolean? = null
            networkAvailableFlow.distinctUntilChanged().collect { available ->
                if (wasAvailable == false && available && signedIn.value) {
                    // 離線佇列持久化在 DataStore/Room，網路恢復即補傳，不等下一個觸發點。
                    requestAllSync()
                }
                wasAvailable = available
            }
        }
    }

    /** 成熟模式等額外 syncer 的接入點；回傳取消註冊函數。 */
    fun registerParticipant(participant: PeriodicSyncParticipant): () -> Unit {
        participants.value = participants.value + participant
        extraParticipants.value = extraParticipants.value + participant
        return {
            participants.value = participants.value - participant
            extraParticipants.value = extraParticipants.value - participant
        }
    }

    fun setForeground(active: Boolean) {
        foreground.value = active
        playback.setForeground(active)
        collections.setForeground(active)
        extraParticipants.value.forEach { it.onForegroundChanged(active) }
    }

    fun requestCollectionPull() {
        collections.requestSync()
    }

    /** 手動重試入口：觸發全部參與者（含已註冊的成熟 syncer）。 */
    fun requestAllSync() {
        participants.value.forEach { it.requestSync() }
    }

    suspend fun flushPending() {
        flushMutex.withLock {
            try {
                playback.saveCurrentProgress()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(e) { "Failed to save playback progress before leaving the app" }
            }
            coroutineScope {
                launch { playback.flushPending() }
                launch { collections.flushPending() }
                extraParticipants.value.forEach { participant ->
                    launch { participant.flushPending() }
                }
            }
        }
    }

    private companion object {
        val logger = logger<WynimeCloudSyncLifecycle>()

        /** 前景定期 pull 間隔：輕量 cursor 增量，30 秒。 */
        const val PERIODIC_PULL_INTERVAL_MILLIS: Long = 30_000L
    }
}
