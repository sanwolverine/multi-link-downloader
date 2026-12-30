package com.mirrorpull.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.mirrorpull.app.core.service.DownloadCoordinator
import com.mirrorpull.app.core.storage.MirrorPullDatabase
import com.mirrorpull.app.core.storage.SettingsRepository
import com.mirrorpull.app.core.util.AppLogger
import java.io.File

class MirrorPullApp : Application() {

    lateinit var database: MirrorPullDatabase
        private set

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var coordinator: DownloadCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        AppLogger.attachFile(File(filesDir, "logs/mirrorpull.log"))
        createNotificationChannels()
        database = MirrorPullDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        coordinator = DownloadCoordinator(this, database, settingsRepository)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val active = NotificationChannel(
                CHANNEL_ACTIVE,
                getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_downloads_desc)
            }
            val completed = NotificationChannel(
                CHANNEL_COMPLETED,
                getString(R.string.notification_channel_completed),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notification_channel_completed_desc)
            }
            nm.createNotificationChannels(listOf(active, completed))
        }
    }

    companion object {
        const val CHANNEL_ACTIVE = "mirrorpull_active"
        const val CHANNEL_COMPLETED = "mirrorpull_completed"
    }
}
