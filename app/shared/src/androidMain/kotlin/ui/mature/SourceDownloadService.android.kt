package com.wynime.app.ui.mature

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.domain.media.cache.MediaCache
import com.wynime.app.domain.media.cache.MediaCacheState
import com.wynime.app.domain.media.download.MediaDownloadManager
import com.wynime.app.platform.Context
import com.wynime.utils.httpdownloader.DownloadStatus
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform

private val pending = AtomicInteger()
private const val CHANNEL = "background-transfers"

internal actual fun supportTransfer(context: Context, job: Job) {
    pending.incrementAndGet()
    job.invokeOnCompletion { pending.decrementAndGet() }
    startTransferService(context)
}

private fun startTransferService(context: Context) {
    val app = context.applicationContext
    try {
        app.startForegroundService(Intent(app, SourceDownloadService::class.java))
    } catch (_: IllegalStateException) {
        // Android 限制背景啟動服務時，工作仍由應用程式範圍執行。
    }
}

private fun activeDownloads() = KoinPlatform.getKoin().get<MediaDownloadManager>().downloads.activeTransfers {
    it.cache.state.map { state -> state == MediaCacheState.IN_PROGRESS }
}

suspend fun monitorMediaDownloads(context: Context) {
    activeDownloads().map { it.isNotEmpty() }.distinctUntilChanged().flowOn(Dispatchers.IO).collect { active ->
        if (active) startTransferService(context)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun transferSummary() = combine(
    activeDownloads().flatMapLatest { downloads ->
        if (downloads.isEmpty()) flowOf(emptyList<Float?>())
        else combine(downloads.map { download ->
            download.cache.fileStats.onStart { emit(MediaCache.FileStats.Unspecified) }
        }) { stats -> stats.map { it.downloadProgress.getOrNull() } }
    },
    KoinPlatform.getKoin().get<SourceDownloads>().transfers,
) { media, transfers ->
    val sources = transfers.mapNotNull { it.state }.filter {
        when (it.status) {
            DownloadStatus.INITIALIZING, DownloadStatus.DOWNLOADING, DownloadStatus.MERGING -> true
            else -> false
        }
    }.map { state ->
        if (state.totalSegments <= 0) null
        else state.segments.count { it.isDownloaded }.toFloat() / state.totalSegments
    }
    summarizeTransfers(media, sources)
}

class SourceDownloadService : Service() {
    private val scope = MainScope()
    private var monitor: Job? = null

    override fun onCreate() {
        super.onCreate()
        checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(CHANNEL, "背景下載", NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(27391, notification(TransferSummary(0, null)))
    }

    private fun notification(summary: TransferSummary): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (summary.count == 0) "下載中" else "下載中（${summary.count} 項）")
            .setContentText(summary.percent?.let { "平均進度 $it%" })
            .setProgress(100, summary.percent ?: 0, summary.percent == null)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOngoing(true)
            .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        monitor?.cancel()
        monitor = scope.launch {
            transferSummary().distinctUntilChanged().flowOn(Dispatchers.IO).conflate().collectLatest { summary ->
                if (summary.count == 0) {
                    // 等待新任務寫入下載清單，期間有新狀態時取消停止計時。
                    do {
                        delay(2000)
                    } while (pending.get() > 0)
                    stopSelf(startId)
                } else {
                    startForeground(27391, notification(summary))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null
}
