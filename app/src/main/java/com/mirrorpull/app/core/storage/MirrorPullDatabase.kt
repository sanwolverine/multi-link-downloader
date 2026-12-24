package com.mirrorpull.app.core.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        DownloadEntity::class,
        MirrorEntity::class,
        ChunkEntity::class,
        BrowserBookmarkEntity::class,
        BrowserHistoryEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class MirrorPullDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun mirrorDao(): MirrorDao
    abstract fun chunkDao(): ChunkDao
    abstract fun browserDao(): BrowserDao

    companion object {
        @Volatile
        private var INSTANCE: MirrorPullDatabase? = null

        fun getInstance(context: Context): MirrorPullDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MirrorPullDatabase::class.java,
                    "mirrorpull.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
