package com.wynime.app.ui.settings.account

import com.wynime.app.ui.lang.settings_account_tracking_sync_latest_wins_description
import com.wynime.app.ui.lang.settings_account_tracking_sync_latest_wins
import com.wynime.app.domain.session.GoogleAccountConfig
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import com.wynime.app.data.repository.subject.BangumiTrackingAccount
import com.wynime.app.data.repository.subject.BangumiTrackingAutoSyncEvent
import com.wynime.app.data.repository.subject.BangumiCollectionUpstreamStatus
import com.wynime.app.data.repository.subject.BangumiTrackingConnectionError
import com.wynime.app.data.repository.subject.BangumiTrackingConnectionResult
import com.wynime.app.data.repository.subject.BangumiTrackingSyncRepository
import com.wynime.app.data.repository.subject.BangumiTrackingSyncResult
import com.wynime.app.data.repository.subject.BangumiCollectionSyncCoordinator
import com.wynime.app.data.repository.sync.CloudSyncPhase
import com.wynime.app.data.repository.sync.CloudSyncStatus
import com.wynime.app.domain.session.WynimeCloudSyncLifecycle
import com.wynime.app.data.repository.subject.BangumiTrackingSyncSummary
import com.wynime.app.data.repository.subject.BangumiFullSyncSummary
import com.wynime.app.data.repository.subject.BangumiSyncCoordinator
import com.wynime.app.data.repository.subject.BangumiSyncOperation
import com.wynime.app.data.repository.subject.BangumiSyncPhase
import com.wynime.app.data.repository.subject.BangumiSyncProgress
import com.wynime.app.data.repository.subject.BangumiSyncUiState
import com.wynime.app.data.repository.subject.SubjectCollectionRepository
import com.wynime.app.data.repository.subject.classifyBangumiTrackingError
import com.wynime.app.domain.session.auth.OAuthPlatform
import com.wynime.app.ui.foundation.AbstractViewModel
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_account_tracking_sync_auto_success
import com.wynime.app.ui.lang.settings_account_tracking_sync_auto_failed
import com.wynime.app.ui.lang.settings_account_tracking_sync_bangumi_account
import com.wynime.app.ui.lang.settings_account_tracking_sync_complete
import com.wynime.app.ui.lang.settings_account_tracking_sync_cloud_pending
import com.wynime.app.ui.lang.settings_account_tracking_sync_cloud_unavailable
import com.wynime.app.ui.lang.settings_account_tracking_sync_connected
import com.wynime.app.ui.lang.settings_account_tracking_sync_connection_success
import com.wynime.app.ui.lang.settings_account_tracking_sync_description
import com.wynime.app.ui.lang.settings_account_tracking_sync_last_success
import com.wynime.app.ui.lang.settings_account_tracking_sync_local_count
import com.wynime.app.ui.lang.settings_account_tracking_sync_login
import com.wynime.app.ui.lang.settings_account_tracking_sync_login_expired
import com.wynime.app.ui.lang.settings_account_tracking_sync_never
import com.wynime.app.ui.lang.settings_account_tracking_sync_network_error
import com.wynime.app.ui.lang.settings_account_tracking_sync_not_connected
import com.wynime.app.ui.lang.settings_account_tracking_sync_now
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_applying
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_collections
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_connecting
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_episodes
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_failed
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_merging
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_partial
import com.wynime.app.ui.lang.settings_account_tracking_sync_progress_reloading
import com.wynime.app.ui.lang.settings_account_tracking_sync_running
import com.wynime.app.ui.lang.settings_account_tracking_sync_rate_limited
import com.wynime.app.ui.lang.settings_account_tracking_sync_test_connection
import com.wynime.app.ui.lang.settings_account_tracking_sync_title
import com.wynime.app.ui.lang.settings_account_tracking_sync_unknown_error
import com.wynime.app.ui.lang.settings_account_tracking_sync_remote_count
import com.wynime.app.ui.lang.settings_account_tracking_sync_failed
import com.wynime.app.ui.lang.settings_account_tracking_sync_full_summary
import com.wynime.app.ui.lang.settings_account_tracking_sync_full_summary_partial
import com.wynime.app.ui.lang.settings_cloud_sync_auto_description
import com.wynime.app.ui.lang.settings_cloud_sync_discard_quarantined
import com.wynime.app.ui.lang.settings_cloud_sync_discard_quarantined_description
import com.wynime.app.ui.lang.settings_cloud_sync_failed_tap_retry
import com.wynime.app.ui.lang.settings_cloud_sync_last_sync
import com.wynime.app.ui.lang.settings_cloud_sync_pending
import com.wynime.app.ui.lang.settings_cloud_sync_quarantined
import com.wynime.app.ui.lang.settings_cloud_sync_quarantined_description
import com.wynime.app.ui.lang.settings_cloud_sync_signed_out
import com.wynime.app.ui.lang.settings_cloud_sync_status_title
import com.wynime.app.ui.lang.settings_cloud_sync_synced
import com.wynime.app.ui.lang.settings_cloud_sync_syncing
import com.wynime.app.ui.lang.settings_wynime_account_manage
import com.wynime.app.ui.settings.SettingsTab
import com.wynime.app.ui.settings.framework.components.SettingsScope
import com.wynime.app.ui.settings.framework.components.TextButtonItem
import com.wynime.app.ui.settings.framework.components.TextItem
import org.jetbrains.compose.resources.stringResource
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.time.Instant

@Stable
sealed interface BangumiTrackingConnectionUiState {
    data object Checking : BangumiTrackingConnectionUiState
    data object NotConnected : BangumiTrackingConnectionUiState
    data class Connected(val account: BangumiTrackingAccount) : BangumiTrackingConnectionUiState
    data class Failed(val error: BangumiTrackingConnectionError) : BangumiTrackingConnectionUiState
}

@Stable
class BangumiTrackingSyncViewModel : AbstractViewModel(), KoinComponent {
    private val repository: BangumiTrackingSyncRepository by inject()
    private val subjectCollectionRepository: SubjectCollectionRepository by inject()
    private val syncCoordinator: BangumiSyncCoordinator by inject()
    private val cloudSyncLifecycle: WynimeCloudSyncLifecycle by inject()
    private val collectionSync: BangumiCollectionSyncCoordinator by inject()
    val cloudStatus: StateFlow<CloudSyncStatus> = cloudSyncLifecycle.status
    val quarantinedCount: StateFlow<Int> = collectionSync.quarantinedCount

    fun retryCloudSync() = cloudSyncLifecycle.requestAllSync()

    fun resendQuarantined() = backgroundScope.launch { collectionSync.resendQuarantined() }

    fun discardQuarantined() = backgroundScope.launch { collectionSync.discardQuarantined() }

    private val _connection = MutableStateFlow<BangumiTrackingConnectionUiState>(
        BangumiTrackingConnectionUiState.Checking,
    )
    val connection: StateFlow<BangumiTrackingConnectionUiState> = _connection.asStateFlow()
    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    val syncState: StateFlow<BangumiSyncUiState> = syncCoordinator.state
    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()
    private val _lastResult = MutableStateFlow<BangumiTrackingSyncResult?>(null)
    val lastResult: StateFlow<BangumiTrackingSyncResult?> = _lastResult.asStateFlow()
    private val _lastError = MutableStateFlow<BangumiTrackingConnectionError?>(null)
    val lastError: StateFlow<BangumiTrackingConnectionError?> = _lastError.asStateFlow()
    private val _summary = MutableStateFlow<BangumiTrackingSyncSummary?>(null)
    val summary: StateFlow<BangumiTrackingSyncSummary?> = _summary.asStateFlow()
    private val _fullSyncSummary = MutableStateFlow<BangumiFullSyncSummary?>(null)
    val fullSyncSummary: StateFlow<BangumiFullSyncSummary?> = _fullSyncSummary.asStateFlow()
    private val _autoResult = MutableStateFlow<BangumiTrackingAutoSyncEvent?>(null)
    val autoResult: StateFlow<BangumiTrackingAutoSyncEvent?> = _autoResult.asStateFlow()

    init {
        backgroundScope.launch {
            repository.autoSyncEvents.collect { event ->
                _autoResult.value = event
                _summary.value = repository.summary()
            }
        }
        backgroundScope.launch {
            loadStoredSyncResult()
        }
        backgroundScope.launch {
            syncCoordinator.state.collect { state ->
                if (state is BangumiSyncUiState.Completed ||
                    state is BangumiSyncUiState.PartialFailure ||
                    state is BangumiSyncUiState.Failed
                ) {

                    loadStoredSyncResult()
                }
            }
        }
        testConnection()
    }

    private suspend fun loadStoredSyncResult() {
        _summary.value = repository.summary()
        _fullSyncSummary.value = subjectCollectionRepository.getBangumiFullSyncSummary()
    }

    fun testConnection() {
        if (_isTestingConnection.value) return
        backgroundScope.launch {
            _isTestingConnection.value = true
            _connection.value = BangumiTrackingConnectionUiState.Checking
            _lastError.value = null
            try {
                when (val result = repository.testConnection()) {
                    is BangumiTrackingConnectionResult.Connected -> {
                        _connection.value = BangumiTrackingConnectionUiState.Connected(result.account)
                        _summary.value = repository.summary()
                        repository.retryPendingChanges(result.account)
                    }

                    BangumiTrackingConnectionResult.NotConnected -> {
                        _connection.value = BangumiTrackingConnectionUiState.NotConnected
                        _summary.value = null
                    }

                    is BangumiTrackingConnectionResult.Failed -> {
                        _connection.value = BangumiTrackingConnectionUiState.Failed(result.error)
                        _lastError.value = result.error
                    }
                }
            } finally {
                _isTestingConnection.value = false
            }
        }
    }

    fun syncNow() {
        if (_connection.value !is BangumiTrackingConnectionUiState.Connected) return
        backgroundScope.launch {
            _isSyncing.value = true
            _lastError.value = null
            _fullSyncSummary.value = null
            try {
                val trackingResult = repository.syncNow()
                _lastResult.value = trackingResult

                subjectCollectionRepository.invalidateAllCaches()
                _summary.value = repository.summary()
            } catch (e: Throwable) {
                _lastError.value = classifyBangumiTrackingError(e)
                if (_lastError.value == BangumiTrackingConnectionError.AUTHORIZATION) {
                    _connection.value = BangumiTrackingConnectionUiState.Failed(BangumiTrackingConnectionError.AUTHORIZATION)
                }
            } finally {
                _isSyncing.value = false
            }
        }
    }

}

@Composable
fun BangumiTrackingSyncScreen(
    onNavigateToLogin: () -> Unit,
    vm: BangumiTrackingSyncViewModel = viewModel { BangumiTrackingSyncViewModel() },
    modifier: Modifier = Modifier,
) {
    val connection by vm.connection.collectAsStateWithLifecycle()
    val cloudStatus by vm.cloudStatus.collectAsStateWithLifecycle()
    val quarantinedCount by vm.quarantinedCount.collectAsStateWithLifecycle()
    val isSyncing by vm.isSyncing.collectAsStateWithLifecycle()
    val syncState by vm.syncState.collectAsStateWithLifecycle()
    val fullSyncSummary by vm.fullSyncSummary.collectAsStateWithLifecycle()
    val isTesting by vm.isTestingConnection.collectAsStateWithLifecycle()
    val result by vm.lastResult.collectAsStateWithLifecycle()
    val error by vm.lastError.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val autoResult by vm.autoResult.collectAsStateWithLifecycle()

    BangumiTrackingSyncContent(
        connection = connection,
        cloudStatus = cloudStatus,
        quarantinedCount = quarantinedCount,
        isSyncing = isSyncing,
        syncState = syncState,
        fullSyncSummary = fullSyncSummary,
        isTesting = isTesting,
        result = result,
        autoResult = autoResult,
        error = error,
        summary = summary,
        onNavigateToLogin = onNavigateToLogin,
        onTestConnection = vm::testConnection,
        onSyncNow = vm::syncNow,
        onRetryCloudSync = vm::retryCloudSync,
        onResendQuarantined = vm::resendQuarantined,
        onDiscardQuarantined = vm::discardQuarantined,
        modifier = modifier,
    )
}

@Composable
internal fun BangumiTrackingSyncContent(
    connection: BangumiTrackingConnectionUiState,
    cloudStatus: CloudSyncStatus = CloudSyncStatus(),
    quarantinedCount: Int = 0,
    isSyncing: Boolean,
    syncState: BangumiSyncUiState = BangumiSyncUiState.Idle,
    fullSyncSummary: BangumiFullSyncSummary? = null,
    isTesting: Boolean,
    result: BangumiTrackingSyncResult?,
    error: BangumiTrackingConnectionError?,
    summary: BangumiTrackingSyncSummary?,
    onNavigateToLogin: () -> Unit,
    onTestConnection: () -> Unit,
    onSyncNow: () -> Unit,
    onRetryCloudSync: () -> Unit = {},
    onResendQuarantined: () -> Unit = {},
    onDiscardQuarantined: () -> Unit = {},
    autoResult: BangumiTrackingAutoSyncEvent? = null,
    modifier: Modifier = Modifier,
) = SettingsTab(modifier) {
    val connected = connection as? BangumiTrackingConnectionUiState.Connected
    val syncRunning = isSyncing || syncState is BangumiSyncUiState.Running
    Group(
        title = { Text(stringResource(Lang.settings_account_tracking_sync_bangumi_account)) },
        description = { Text(stringResource(Lang.settings_account_tracking_sync_description)) },
    ) {
        TextItem(
            title = { Text(stringResource(Lang.settings_account_tracking_sync_bangumi_account)) },
            description = {
                Text(
                    connected?.let { "${it.account.username} · ${it.account.id}" }
                        ?: stringResource(Lang.settings_account_tracking_sync_not_connected),
                )
            },
            onClick = if (connected == null) onNavigateToLogin else null,
            modifier = Modifier.testTag("bangumi-tracking-account"),
        )
        TextButtonItem(
            onClick = if (connected == null) onNavigateToLogin else onTestConnection,
            enabled = !isTesting,
            title = {
                if (isTesting) CircularProgressIndicator()
                else if (connected == null && GoogleAccountConfig.isConfigured) Text(stringResource(Lang.settings_wynime_account_manage))
                else Text(
                    stringResource(
                        if (connected == null) Lang.settings_account_tracking_sync_login
                        else Lang.settings_account_tracking_sync_test_connection,
                    ),
                )
            },
            modifier = Modifier.testTag("bangumi-tracking-test-connection"),
        )
        connected?.let {
            TextItem(
                title = { Text(stringResource(Lang.settings_account_tracking_sync_latest_wins)) },
                description = { Text(stringResource(Lang.settings_account_tracking_sync_latest_wins_description)) },
                modifier = Modifier.testTag("bangumi-tracking-conflict-policy"),
            )
            TextItem(
                title = { Text(stringResource(Lang.settings_account_tracking_sync_connected, it.account.username)) },
                description = {
                    Text(
                        when (error) {
                            null -> stringResource(Lang.settings_account_tracking_sync_connection_success)
                            BangumiTrackingConnectionError.AUTHORIZATION -> stringResource(Lang.settings_account_tracking_sync_login_expired)
                            BangumiTrackingConnectionError.NETWORK -> stringResource(Lang.settings_account_tracking_sync_network_error)
                            else -> stringResource(Lang.settings_account_tracking_sync_unknown_error)
                        },
                    )
                },
            )
        }
        if (connection is BangumiTrackingConnectionUiState.Failed) {
            TextItem(
                title = { Text(connectionErrorText(connection.error)) },
                modifier = Modifier.testTag("bangumi-tracking-connection-error"),
            )
        }
    }

    Group({ Text(stringResource(Lang.settings_account_tracking_sync_title)) }) {
        TextButtonItem(
            onClick = onSyncNow,
            enabled = connected != null && !syncRunning,
            title = {
                if (syncRunning) {
                    CircularProgressIndicator()
                } else {
                    Text(stringResource(Lang.settings_account_tracking_sync_now))
                }
            },
            modifier = Modifier.testTag("bangumi-tracking-sync-now"),
        )
        if (syncRunning) {
            BangumiTrackingSyncProgressPanel(syncState)
        }
        when (val terminalState = syncState) {
            is BangumiSyncUiState.PartialFailure -> {
                TextItem(
                    title = {
                        Text(
                            stringResource(
                                Lang.settings_account_tracking_sync_progress_partial,
                                terminalState.progress.current,
                                terminalState.progress.total ?: terminalState.progress.current,
                                terminalState.progress.failedCount,
                            ),
                        )
                    },
                    onClick = onSyncNow,
                    onClickEnabled = !syncRunning,
                    modifier = Modifier.testTag("bangumi-tracking-sync-partial-failure"),
                )
            }

            is BangumiSyncUiState.Failed -> {
                TextItem(
                    title = {
                        Text(
                            stringResource(
                                Lang.settings_account_tracking_sync_progress_failed,
                                terminalState.error,
                            ),
                        )
                    },
                    onClick = onSyncNow,
                    onClickEnabled = !syncRunning,
                    modifier = Modifier.testTag("bangumi-tracking-sync-failure"),
                )
            }

            else -> Unit
        }
    }

    Group({ Text(stringResource(Lang.settings_cloud_sync_status_title)) }) {
        TextItem(
            title = {
                Text(
                    when {
                        !cloudStatus.signedIn -> stringResource(Lang.settings_cloud_sync_signed_out)
                        cloudStatus.phase == CloudSyncPhase.SYNCING -> stringResource(Lang.settings_cloud_sync_syncing)
                        cloudStatus.phase == CloudSyncPhase.FAILED -> stringResource(Lang.settings_cloud_sync_failed_tap_retry)
                        cloudStatus.phase == CloudSyncPhase.PENDING ->
                            stringResource(Lang.settings_cloud_sync_pending, cloudStatus.pendingCount)
                        else -> stringResource(Lang.settings_cloud_sync_synced)
                    },
                )
            },
            description = {
                Text(
                    listOfNotNull(
                        cloudStatus.lastSuccessAtMillis?.let { stringResource(Lang.settings_cloud_sync_last_sync, formatTrackingSyncTime(it)) },
                        cloudStatus.lastError,
                    ).joinToString(" · ").ifEmpty { stringResource(Lang.settings_cloud_sync_auto_description) },
                )
            },
            onClick = if (cloudStatus.phase == CloudSyncPhase.FAILED ||
                cloudStatus.phase == CloudSyncPhase.PENDING
            ) onRetryCloudSync else null,
            modifier = Modifier.testTag("wynime-cloud-sync-status"),
        )
        if (quarantinedCount > 0) {
            TextItem(
                title = { Text(stringResource(Lang.settings_cloud_sync_quarantined, quarantinedCount)) },
                description = {
                    Text(stringResource(Lang.settings_cloud_sync_quarantined_description))
                },
                onClick = onResendQuarantined,
                modifier = Modifier.testTag("wynime-quarantine-resend"),
            )
            TextItem(
                title = { Text(stringResource(Lang.settings_cloud_sync_discard_quarantined)) },
                description = { Text(stringResource(Lang.settings_cloud_sync_discard_quarantined_description, quarantinedCount)) },
                onClick = onDiscardQuarantined,
                modifier = Modifier.testTag("wynime-quarantine-discard"),
            )
        }
    }

    Group({ Text(stringResource(Lang.settings_account_tracking_sync_last_success)) }) {
        TextItem(
            title = {
                Text(summary?.lastSuccessfulSyncAt?.let(::formatTrackingSyncTime)
                    ?: stringResource(Lang.settings_account_tracking_sync_never))
            },
            description = {
                Text(
                    "${stringResource(Lang.settings_account_tracking_sync_local_count, summary?.localCount ?: 0)} · " +
                        stringResource(Lang.settings_account_tracking_sync_remote_count, summary?.remoteCount ?: 0),
                )
            },
        )
        result?.let {
            TextItem(
                title = {
                    Text(
                        if (it.failedSubjectIds.isEmpty()) {
                            stringResource(
                                Lang.settings_account_tracking_sync_complete,
                                it.localUpdated,
                                it.bangumiUpdated,
                                it.deletedRemote,
                                it.unchanged,
                                it.conflictsResolved,
                                it.failedSubjectIds.size,
                            )
                        } else {
                            stringResource(
                                Lang.settings_account_tracking_sync_progress_partial,
                                it.fetchedCollectionCount,
                                it.expectedCollectionCount ?: it.fetchedCollectionCount,
                                it.failedSubjectIds.size,
                            )
                        },
                    )
                },
                modifier = Modifier.testTag("bangumi-tracking-sync-result"),
            )
            when (it.cloudSyncStatus) {
                BangumiCollectionUpstreamStatus.PENDING -> if (it.cloudSyncPendingCount > 0) {
                    TextItem(
                        title = {
                            Text(
                                stringResource(
                                    Lang.settings_account_tracking_sync_cloud_pending,
                                    it.cloudSyncPendingCount,
                                ),
                            )
                        },
                        modifier = Modifier.testTag("bangumi-tracking-cloud-sync-pending"),
                    )
                }

                BangumiCollectionUpstreamStatus.UNAVAILABLE -> {
                    TextItem(
                        title = {
                            Text(
                                stringResource(
                                    Lang.settings_account_tracking_sync_cloud_unavailable,
                                    it.cloudSyncError
                                        ?: stringResource(Lang.settings_account_tracking_sync_unknown_error),
                                ),
                            )
                        },
                        modifier = Modifier.testTag("bangumi-tracking-cloud-sync-unavailable"),
                    )
                }

                else -> Unit
            }
        }
        fullSyncSummary?.let { summary ->
            val expected = summary.expectedSubjectCount ?: summary.savedSubjectCount
            TextItem(
                title = {
                    Text(
                        if (summary.failedSubjectIds.isEmpty()) {
                            stringResource(
                                Lang.settings_account_tracking_sync_full_summary,
                                summary.savedSubjectCount,
                                expected,
                                summary.episodeCount,
                                summary.watchedEpisodeCount,
                                summary.elapsedMillis,
                            )
                        } else {
                            stringResource(
                                Lang.settings_account_tracking_sync_full_summary_partial,
                                summary.savedSubjectCount,
                                expected,
                                summary.episodeCount,
                                summary.watchedEpisodeCount,
                                summary.failedSubjectIds.size,
                                summary.elapsedMillis,
                            )
                        },
                    )
                },
                modifier = Modifier.testTag("bangumi-tracking-sync-full-summary"),
            )
        }
        autoResult?.let { event ->
            TextItem(
                title = {
                    Text(
                        when (event) {
                            is BangumiTrackingAutoSyncEvent.Succeeded ->
                                stringResource(Lang.settings_account_tracking_sync_auto_success)

                            is BangumiTrackingAutoSyncEvent.Failed ->
                                stringResource(
                                    Lang.settings_account_tracking_sync_auto_failed,
                                    connectionErrorText(event.error),
                                )

                            is BangumiTrackingAutoSyncEvent.Deleted ->
                                stringResource(Lang.settings_account_tracking_sync_auto_success)
                        },
                    )
                },
                modifier = Modifier.testTag("bangumi-tracking-auto-result"),
            )
        }
        error?.let {
            TextItem(
                title = { Text(stringResource(Lang.settings_account_tracking_sync_failed, connectionErrorText(it))) },
                modifier = Modifier.testTag("bangumi-tracking-sync-error"),
            )
        }
    }
}

@Composable
private fun BangumiTrackingSyncProgressPanel(state: BangumiSyncUiState) {
    val progress = when (state) {
        is BangumiSyncUiState.Running -> state.progress

        else -> BangumiSyncProgress(
            operation = BangumiSyncOperation.TRACKING,
            phase = BangumiSyncPhase.CONNECTING,
            current = 0,
            total = null,
        )
    }
    val total = progress.total
    val phaseText = when (progress.phase) {
        BangumiSyncPhase.CONNECTING -> stringResource(Lang.settings_account_tracking_sync_progress_connecting)
        BangumiSyncPhase.FETCHING_COLLECTIONS -> if (total == null) {
            stringResource(Lang.settings_account_tracking_sync_running)
        } else {
            stringResource(
                Lang.settings_account_tracking_sync_progress_collections,
                progress.current,
                total,
            )
        }

        BangumiSyncPhase.FETCHING_EPISODES -> if (total == null) {
            stringResource(Lang.settings_account_tracking_sync_running)
        } else {
            stringResource(
                Lang.settings_account_tracking_sync_progress_episodes,
                progress.current,
                total,
            )
        }

        BangumiSyncPhase.MERGING -> stringResource(
            Lang.settings_account_tracking_sync_progress_merging,
            progress.current,
            total ?: progress.current,
        )

        BangumiSyncPhase.APPLYING_REMOTE,
        BangumiSyncPhase.APPLYING_LOCAL,
        -> stringResource(
            Lang.settings_account_tracking_sync_progress_applying,
            progress.current,
            total ?: progress.current,
        )

        BangumiSyncPhase.RELOADING -> stringResource(Lang.settings_account_tracking_sync_progress_reloading)
        BangumiSyncPhase.COMPLETED,
        BangumiSyncPhase.PARTIAL_FAILURE,
        BangumiSyncPhase.FAILED,
        -> stringResource(Lang.settings_account_tracking_sync_running)
    }
    Column(Modifier.fillMaxWidth().testTag("bangumi-tracking-sync-progress")) {
        Text(phaseText)
        if (total == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("bangumi-tracking-sync-progress-bar"))
        } else {
            val fraction = if (total == 0) 0f else (progress.current.toFloat() / total).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().testTag("bangumi-tracking-sync-progress-bar"),
            )
        }
        Text(
            text = "${progress.current} / ${total ?: "…"}",
            modifier = Modifier.testTag("bangumi-tracking-sync-progress-count"),
        )
    }
}

@Composable
private fun connectionErrorText(error: BangumiTrackingConnectionError): String = when (error) {
    BangumiTrackingConnectionError.AUTHORIZATION -> stringResource(Lang.settings_account_tracking_sync_login_expired)
    BangumiTrackingConnectionError.NETWORK -> stringResource(Lang.settings_account_tracking_sync_network_error)
    BangumiTrackingConnectionError.RATE_LIMITED -> stringResource(Lang.settings_account_tracking_sync_rate_limited)
    BangumiTrackingConnectionError.UNKNOWN -> stringResource(Lang.settings_account_tracking_sync_unknown_error)
}

private fun formatTrackingSyncTime(epochMillis: Long): String {
    val value = Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(TimeZone.currentSystemDefault())
        .toString()
        .replace('T', ' ')
    return value.take(16)
}
