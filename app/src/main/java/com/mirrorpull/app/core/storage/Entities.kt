package com.mirrorpull.app.core.storage

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mirrorpull.app.core.model.ChunkStatus
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MirrorStatus
import com.mirrorpull.app.core.model.VerificationStatus

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fileName: String,
    val normalizedFileName: String,
    val savePath: String,
    val publicUri: String? = null,
    val category: String = FileCategory.OTHER.name,
    val mimeType: String? = null,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val status: String = DownloadStatus.QUEUED.name,
    val expectedChecksumAlgo: String? = null,
    val expectedChecksumHex: String? = null,
    val computedChecksumHex: String? = null,
    val verificationStatus: String = VerificationStatus.NONE.name,
    val fingerprintSerialized: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

@Entity(
    tableName = "mirrors",
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("taskId")]
)
data class MirrorEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val url: String,
    val host: String,
    val headersSerialized: String = "",
    val acceptsRanges: Boolean = true,
    val status: String = MirrorStatus.IDLE.name,
    val bytesDownloaded: Long = 0L,
    val maxConnections: Int = 2,
    val errorCount: Int = 0,
    val lastError: String? = null,
    val colorIndex: Int = 0,
    val fingerprintSerialized: String? = null,
    val etag: String? = null,
    val latencyMs: Long? = null
)

@Entity(
    tableName = "chunks",
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("taskId"), Index(value = ["taskId", "chunkIndex"], unique = true)]
)
data class ChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val chunkIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long = 0L,
    val mirrorId: Long? = null,
    val status: String = ChunkStatus.PENDING.name
)

@Entity(tableName = "browser_bookmarks")
data class BrowserBookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "browser_history")
data class BrowserHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val url: String,
    val visitedAt: Long = System.currentTimeMillis()
)

object HeaderCodec {
    private const val ENTRY_SEP = "\n--MP_HDR--\n"
    private const val KV_SEP = "::=::"

    fun encode(headers: Map<String, String>): String {
        if (headers.isEmpty()) return ""
        return headers.entries.joinToString(ENTRY_SEP) { (k, v) -> "$k$KV_SEP$v" }
    }

    fun decode(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return buildMap {
            raw.split(ENTRY_SEP).forEach { entry ->
                val idx = entry.indexOf(KV_SEP)
                if (idx > 0) {
                    put(entry.substring(0, idx), entry.substring(idx + KV_SEP.length))
                }
            }
        }
    }
}

fun safeDownloadStatus(name: String): DownloadStatus =
    runCatching { DownloadStatus.valueOf(name) }.getOrDefault(DownloadStatus.PAUSED)

fun safeMirrorStatus(name: String): MirrorStatus =
    runCatching { MirrorStatus.valueOf(name) }.getOrDefault(MirrorStatus.IDLE)

fun safeChunkStatus(name: String): ChunkStatus =
    runCatching { ChunkStatus.valueOf(name) }.getOrDefault(ChunkStatus.PENDING)

fun safeCategory(name: String): FileCategory =
    runCatching { FileCategory.valueOf(name) }.getOrDefault(FileCategory.OTHER)

fun safeHashAlgo(name: String?): HashAlgorithm? =
    if (name.isNullOrBlank()) null else runCatching { HashAlgorithm.valueOf(name) }.getOrNull()

fun safeVerificationStatus(name: String): VerificationStatus =
    runCatching { VerificationStatus.valueOf(name) }.getOrDefault(VerificationStatus.NONE)
