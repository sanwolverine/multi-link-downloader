package com.mirrorpull.app.core.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DownloadEntity::class,
        MirrorEntity::class,
        ChunkEntity::class,
        BrowserBookmarkEntity::class,
        BrowserHistoryEntity::class
    ],
    version = 3,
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

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN publicUri TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mirrors ADD COLUMN latencyMs INTEGER DEFAULT NULL")
            }
        }

        fun getInstance(context: Context): MirrorPullDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MirrorPullDatabase::class.java,
                    "mirrorpull.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
