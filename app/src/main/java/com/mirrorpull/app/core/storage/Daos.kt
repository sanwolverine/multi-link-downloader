package com.mirrorpull.app.core.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAllDownloads(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    suspend fun getAllDownloads(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getDownloadById(id: Long): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: DownloadEntity): Long

    @Update
    suspend fun update(entity: DownloadEntity)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE downloads SET status = :status, downloadedBytes = :downloadedBytes, errorMessage = :error WHERE id = :id")
    suspend fun updateProgress(id: Long, status: String, downloadedBytes: Long, error: String?)

    @Query("UPDATE downloads SET verificationStatus = :status, computedChecksumHex = :computedHex WHERE id = :id")
    suspend fun updateVerification(id: Long, status: String, computedHex: String?)

    @Query("UPDATE downloads SET expectedChecksumAlgo = :algo, expectedChecksumHex = :hex WHERE id = :id")
    suspend fun updateExpectedChecksum(id: Long, algo: String?, hex: String?)

    @Query("UPDATE downloads SET status = :status, downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, completedAt = :completedAt, errorMessage = NULL WHERE id = :id")
    suspend fun markCompleted(id: Long, status: String, downloadedBytes: Long, totalBytes: Long, completedAt: Long)

    @Query("UPDATE downloads SET publicUri = :publicUri WHERE id = :id")
    suspend fun updatePublicUri(id: Long, publicUri: String?)
}

@Dao
interface MirrorDao {
    @Query("SELECT * FROM mirrors WHERE taskId = :taskId ORDER BY id ASC")
    suspend fun getMirrorsForTask(taskId: Long): List<MirrorEntity>

    @Query("SELECT * FROM mirrors")
    suspend fun getAllMirrors(): List<MirrorEntity>

    @Query("SELECT * FROM mirrors WHERE id = :id")
    suspend fun getMirrorById(id: Long): MirrorEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(mirror: MirrorEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(mirrors: List<MirrorEntity>)

    @Update
    suspend fun update(mirror: MirrorEntity)

    @Query("UPDATE mirrors SET status = :status, bytesDownloaded = :bytes, errorCount = :errors, lastError = :lastError, latencyMs = :latencyMs WHERE id = :id")
    suspend fun updateState(id: Long, status: String, bytes: Long, errors: Int, lastError: String?, latencyMs: Long?)

    @Query("UPDATE mirrors SET url = :newUrl, host = :newHost, headersSerialized = :headers, status = :status, errorCount = 0, lastError = NULL WHERE id = :id")
    suspend fun refreshMirror(id: Long, newUrl: String, newHost: String, headers: String, status: String)

    @Query("DELETE FROM mirrors WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface ChunkDao {
    @Query("SELECT * FROM chunks WHERE taskId = :taskId ORDER BY chunkIndex ASC")
    suspend fun getChunksForTask(taskId: Long): List<ChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(chunks: List<ChunkEntity>): List<Long>

    @Query("DELETE FROM chunks WHERE taskId = :taskId")
    suspend fun deleteForTask(taskId: Long)

    @Query("UPDATE chunks SET downloadedBytes = :downloaded, mirrorId = :mirrorId, status = :status WHERE taskId = :taskId AND chunkIndex = :chunkIndex")
    suspend fun updateChunk(taskId: Long, chunkIndex: Int, downloaded: Long, mirrorId: Long?, status: String)
}

@Dao
interface BrowserDao {
    @Query("SELECT * FROM browser_bookmarks ORDER BY createdAt DESC")
    fun observeBookmarks(): Flow<List<BrowserBookmarkEntity>>

    @Insert
    suspend fun insertBookmark(bookmark: BrowserBookmarkEntity): Long

    @Query("DELETE FROM browser_bookmarks WHERE id = :id")
    suspend fun deleteBookmark(id: Long)

    @Query("SELECT * FROM browser_history ORDER BY visitedAt DESC LIMIT 100")
    fun observeHistory(): Flow<List<BrowserHistoryEntity>>

    @Insert
    suspend fun insertHistory(entry: BrowserHistoryEntity)

    @Query("DELETE FROM browser_history")
    suspend fun clearHistory()
}
