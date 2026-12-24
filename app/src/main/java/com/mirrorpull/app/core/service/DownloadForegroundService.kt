package com.mirrorpull.app.core.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.mirrorpull.app.MainActivity
import com.mirrorpull.app.MirrorPullApp
import com.mirrorpull.app.R
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.ui.components.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val coordinator = (application as MirrorPullApp).coordinator
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                coordinator.pauseAll()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESUME_ALL -> {
                coordinator.resumeAll()
            }
        }

        val initialNotification = buildNotification(activeCount = 1, mirrorCount = 1, speedBps = 0L, progress = -1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        if (observerJob == null) {
            observerJob = scope.launch {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                coordinator.tasks.collect { list ->
                    val active = list.filter {
                        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.VERIFYING
                    }
                    if (active.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@collect
                    }
                    val totalSpeed = active.sumOf { it.speedBytesPerSec }
                    val mirrorCount = active.sumOf { it.activeMirrorCount.coerceAtLeast(1) }
                    val totalBytes = active.sumOf { it.totalBytes.coerceAtLeast(0L) }
                    val doneBytes = active.sumOf { it.downloadedBytes }
                    val progress = if (totalBytes > 0L) ((doneBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
                    nm.notify(
                        NOTIFICATION_ID,
                        buildNotification(active.size, mirrorCount, totalSpeed, progress)
                    )
                }
            }
        }

        return START_NOT_STICKY
    }

    private fun buildNotification(activeCount: Int, mirrorCount: Int, speedBps: Long, progress: Int) =
        NotificationCompat.Builder(this, MirrorPullApp.CHANNEL_ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(
                if (activeCount == 1) "Downloading 1 file ($mirrorCount mirrors)"
                else "Downloading $activeCount files ($mirrorCount mirrors)"
            )
            .setContentText(
                if (speedBps > 0L) "${Formatters.speed(speedBps)}" else "Connecting to mirrors..."
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.coerceAtLeast(0), progress < 0)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .addAction(
                android.R.drawable.ic_media_pause,
                "Pause All",
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, DownloadForegroundService::class.java).setAction(ACTION_PAUSE_ALL),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    override fun onDestroy() {
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val NOTIFICATION_ID = 4101
        const val ACTION_START = "com.mirrorpull.app.action.START"
        const val ACTION_PAUSE_ALL = "com.mirrorpull.app.action.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.mirrorpull.app.action.RESUME_ALL"

        fun ensureStarted(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { context.startForegroundService(intent) }
            } else {
                runCatching { context.startService(intent) }
            }
        }
    }
}
