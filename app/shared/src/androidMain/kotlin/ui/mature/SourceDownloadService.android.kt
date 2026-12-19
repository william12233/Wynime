package com.wynime.app.ui.mature

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import com.wynime.app.domain.mature.SourceDownloads
import com.wynime.app.platform.Context
import com.wynime.utils.httpdownloader.DownloadStatus
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatform

private val pending = AtomicInteger()
private const val CHANNEL = "background-transfers"

internal actual fun supportTransfer(context: Context, job: Job) {
    val app = context.applicationContext
    pending.incrementAndGet()
    job.invokeOnCompletion { pending.decrementAndGet() }
    try {
        app.startForegroundService(Intent(app, SourceDownloadService::class.java))
    } catch (_: IllegalStateException) {
        // Android 限制背景啟動服務時，工作仍由應用程式範圍執行。
    }
}

class SourceDownloadService : Service() {
    private val scope = MainScope()
    private var monitor: Job? = null

    override fun onCreate() {
        super.onCreate()
        checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(CHANNEL, "背景下載", NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(
            27391,
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("下載中")
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setOngoing(true)
                .build(),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        monitor?.cancel()
        monitor = scope.launch(Dispatchers.IO) {
            val manager = KoinPlatform.getKoin().get<SourceDownloads>()
            do {
                delay(2000)
                val active = manager.transfers.first().any {
                    it.state?.status in setOf(DownloadStatus.INITIALIZING, DownloadStatus.DOWNLOADING, DownloadStatus.MERGING)
                }
            } while (pending.get() > 0 || active)
            stopSelf(startId)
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
