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

    private var lastNotifyMs: Long = 0L
    private var lastNotifyCount: Int = -1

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

        val initialNotification = buildNotification(
            activeCount = 1,
            singleTitle = null,
            mirrorCount = 1,
            speedBps = 0L,
            etaSec = null,
            progress = -1
        )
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
                    val now = System.currentTimeMillis()
                    if (active.size == lastNotifyCount && now - lastNotifyMs < 900L) {
                        return@collect
                    }
                    lastNotifyMs = now
                    lastNotifyCount = active.size

                    val totalSpeed = active.sumOf { it.speedBytesPerSec }
                    val mirrorCount = active.sumOf { it.activeMirrorCount.coerceAtLeast(1) }
                    val totalBytes = active.sumOf { it.totalBytes.coerceAtLeast(0L) }
                    val doneBytes = active.sumOf { it.downloadedBytes }
                    val progress = if (totalBytes > 0L) ((doneBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
                    val single = active.singleOrNull()
                    nm.notify(
                        NOTIFICATION_ID,
                        buildNotification(
                            activeCount = active.size,
                            singleTitle = single?.fileName,
                            mirrorCount = mirrorCount,
                            speedBps = totalSpeed,
                            etaSec = single?.etaSeconds,
                            progress = progress
                        )
                    )
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ enforces a 6-hour rolling timeout on dataSync foreground services.
        // Pause gracefully and stop immediately so the system does not kill the process.
        val coordinator = (application as MirrorPullApp).coordinator
        coordinator.pauseAll()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notice = NotificationCompat.Builder(this, MirrorPullApp.CHANNEL_COMPLETED)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Downloads paused (Android 6h background limit)")
            .setContentText("Tap to open MirrorPull and resume.")
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    2,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        nm.notify(NOTIFICATION_TIMEOUT_ID, notice)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(
        activeCount: Int,
        singleTitle: String?,
        mirrorCount: Int,
        speedBps: Long,
        etaSec: Long?,
        progress: Int
    ) = NotificationCompat.Builder(this, MirrorPullApp.CHANNEL_ACTIVE)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(
            when {
                activeCount == 1 && !singleTitle.isNullOrBlank() -> singleTitle
                activeCount == 1 -> "Downloading 1 file ($mirrorCount mirrors)"
                else -> "Downloading $activeCount files ($mirrorCount mirrors)"
            }
        )
        .setContentText(
            buildString {
                if (speedBps > 0L) append(Formatters.speed(speedBps)) else append("Connecting to mirrors…")
                if (progress in 0..100) append(" • $progress%")
                if (etaSec != null && etaSec >= 0L) append(" • ETA ${Formatters.eta(etaSec)}")
                if (mirrorCount > 1) append(" • $mirrorCount mirrors")
            }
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
        const val NOTIFICATION_TIMEOUT_ID = 4102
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
