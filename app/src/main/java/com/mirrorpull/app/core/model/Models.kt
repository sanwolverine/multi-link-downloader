package com.mirrorpull.app.core.model

import java.net.URI

enum class DownloadStatus {
    QUEUED,
    PROBING,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class MirrorStatus {
    ACTIVE,
    IDLE,
    PROBING,
    PAUSED,
    EXPIRED,       // 401 / 403 / 410 - refreshable in built-in browser
    NO_RANGE,      // Server ignored Range header (200 OK instead of 206)
    QUARANTINED,   // Mismatched bytes detected vs healthy mirrors
    FAILED
}

enum class ChunkStatus {
    PENDING,
    DOWNLOADING,
    COMPLETED,
    FAILED
}

enum class HashAlgorithm(val displayName: String, val jcaName: String?, val hexLength: Int) {
    SHA256("SHA-256", "SHA-256", 64),
    SHA1("SHA-1", "SHA-1", 40),
    MD5("MD5", "MD5", 32),
    CRC32("CRC32", null, 8)
}

enum class VerificationStatus {
    NONE,
    VERIFYING,
    VERIFIED,
    MISMATCH,
    ERROR
}

enum class AutoMatchMode(val label: String) {
    ASK("Ask to merge"),
    AUTO_MERGE_VERIFIED("Auto-merge if fingerprint matches"),
    ALWAYS_SEPARATE("Always download separately")
}

enum class DuplicatePolicy(val label: String) {
    MERGE_AS_MIRROR("Merge as mirror"),
    RENAME("Auto-rename"),
    OVERWRITE("Overwrite"),
    SKIP("Skip")
}

enum class ByteProbeMode(val label: String, val sampleBytes: Int) {
    SMALL("16 KB x 3 points", 16 * 1024),
    STANDARD("64 KB x 3 points", 64 * 1024),
    THOROUGH("256 KB x 3 points", 256 * 1024)
}

enum class AppThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
    AMOLED("AMOLED Black")
}

enum class FileCategory(val label: String, val folderName: String) {
    VIDEO("Video", "Video"),
    AUDIO("Audio", "Audio"),
    ARCHIVE("Archives", "Archives"),
    DOCUMENT("Documents", "Documents"),
    APP("APKs", "APKs"),
    IMAGE("Images", "Images"),
    OTHER("Other", "Other")
}

enum class MatchConfidence {
    EXACT_DIGEST,
    EXACT_FINGERPRINT,
    SIZE_AND_NAME,
    SIZE_ONLY,
    NO_MATCH
}

data class ProbeFingerprint(
    val sampleSize: Int,
    val startHash: String,
    val middleHash: String?,
    val endHash: String?
) {
    fun matches(other: ProbeFingerprint): Boolean {
        if (sampleSize != other.sampleSize) return false
        return startHash.equals(other.startHash, ignoreCase = true) &&
            (middleHash.equals(other.middleHash, ignoreCase = true)) &&
            (endHash.equals(other.endHash, ignoreCase = true))
    }

    fun serialize(): String = "$sampleSize|$startHash|${middleHash.orEmpty()}|${endHash.orEmpty()}"

    companion object {
        fun deserialize(raw: String?): ProbeFingerprint? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split("|")
            if (parts.size < 4) return null
            val size = parts[0].toIntOrNull() ?: return null
            if (parts[1].isBlank()) return null
            return ProbeFingerprint(
                sampleSize = size,
                startHash = parts[1],
                middleHash = parts[2].ifBlank { null },
                endHash = parts[3].ifBlank { null }
            )
        }
    }
}

data class UrlProbeResult(
    val originalUrl: String,
    val finalUrl: String,
    val fileName: String,
    val normalizedFileName: String,
    val totalBytes: Long,
    val acceptsRanges: Boolean,
    val mimeType: String?,
    val etag: String?,
    val serverDigestAlgorithm: HashAlgorithm?,
    val serverDigestHex: String?,
    val fingerprint: ProbeFingerprint?,
    val headers: Map<String, String> = emptyMap(),
    val httpStatus: Int = 200,
    val latencyMs: Long? = null
) {
    val host: String
        get() = runCatching { URI(finalUrl).host ?: finalUrl }.getOrDefault(finalUrl)
}

data class MirrorMatchResult(
    val targetTaskId: Long,
    val targetFileName: String,
    val confidence: MatchConfidence,
    val sizeMatches: Boolean,
    val nameMatches: Boolean,
    val mimeCompatible: Boolean,
    val digestMatches: Boolean?,
    val fingerprintMatches: Boolean?,
    val reasons: List<String>
) {
    val isSafeToAutoMerge: Boolean
        get() = confidence == MatchConfidence.EXACT_DIGEST ||
            confidence == MatchConfidence.EXACT_FINGERPRINT
}

data class MirrorSource(
    val id: Long = 0,
    val taskId: Long = 0,
    val url: String,
    val host: String,
    val headers: Map<String, String> = emptyMap(),
    val acceptsRanges: Boolean = true,
    val status: MirrorStatus = MirrorStatus.IDLE,
    val bytesDownloaded: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val activeConnections: Int = 0,
    val maxConnections: Int = 2,
    val errorCount: Int = 0,
    val lastError: String? = null,
    val colorIndex: Int = 0,
    val fingerprint: ProbeFingerprint? = null,
    val etag: String? = null,
    val latencyMs: Long? = null
)

data class ChunkState(
    val id: Long = 0,
    val taskId: Long = 0,
    val index: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long = 0L,
    val mirrorId: Long? = null,
    val status: ChunkStatus = ChunkStatus.PENDING
) {
    val length: Long get() = (endByte - startByte) + 1L
    val currentOffset: Long get() = startByte + downloadedBytes
    val isComplete: Boolean get() = status == ChunkStatus.COMPLETED || downloadedBytes >= length
}

data class VerificationResult(
    val status: VerificationStatus,
    val algorithm: HashAlgorithm,
    val computedHex: String? = null,
    val expectedHex: String? = null,
    val message: String? = null
)

data class DownloadTaskSnapshot(
    val id: Long,
    val fileName: String,
    val normalizedFileName: String,
    val savePath: String,
    val publicUri: String? = null,
    val category: FileCategory,
    val mimeType: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val status: DownloadStatus,
    val mirrors: List<MirrorSource>,
    val chunks: List<ChunkState>,
    val expectedChecksumAlgo: HashAlgorithm?,
    val expectedChecksumHex: String?,
    val computedChecksumHex: String?,
    val verificationStatus: VerificationStatus,
    val fingerprint: ProbeFingerprint?,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val activeMirrorCount: Int
        get() = mirrors.count { it.status == MirrorStatus.ACTIVE }

    val canStopAndKeep: Boolean
        get() = status == DownloadStatus.DOWNLOADING &&
            (totalBytes <= 0L || mirrors.none { it.acceptsRanges })
}

data class SniffedLink(
    val url: String,
    val fileName: String,
    val mimeType: String?,
    val contentLength: Long,
    val headers: Map<String, String>,
    val pageUrl: String,
    val detectedAt: Long = System.currentTimeMillis(),
    val isPrivate: Boolean = false
)

data class AppSettings(
    // Mirror & Matching
    val autoMatchMode: AutoMatchMode = AutoMatchMode.ASK,
    val byteProbeMode: ByteProbeMode = ByteProbeMode.STANDARD,
    val ignoreNameDiffOnFingerprint: Boolean = true,
    val autoQuarantineBadMirror: Boolean = true,
    val boundaryOverlapCheckEnabled: Boolean = true,

    // Engine & Performance
    val maxConcurrentDownloads: Int = 3,
    val maxTotalConnectionsPerFile: Int = 16,
    val maxConnectionsPerMirror: Int = 8,
    val chunkSizeMb: Int = 0, // 0 = Auto (equal initial segments + tail splitting)
    val dynamicWorkStealing: Boolean = true,
    val stallTimeoutSec: Int = 4, // Drop & reassign quiet connections when peers are flowing
    val globalSpeedLimitKbps: Int = 0, // 0 = Unlimited
    val retryCount: Int = 5,
    val connectTimeoutSec: Int = 20,
    val readTimeoutSec: Int = 30,

    // Network & Sessions
    val wifiOnly: Boolean = false,
    val enforceIdentityEncoding: Boolean = true,
    val userAgentPreset: String = "MOBILE", // MOBILE, DESKTOP, CUSTOM
    val customUserAgent: String = "",
    val proxyHost: String = "",
    val proxyPort: Int = 0,

    // Storage & Files
    val autoCategorize: Boolean = true,
    val preallocateSpace: Boolean = false,
    val duplicatePolicy: DuplicatePolicy = DuplicatePolicy.MERGE_AS_MIRROR,
    val deleteTempOnRemove: Boolean = true,
    val minFreeSpaceMb: Int = 200,
    val customDownloadTreeUri: String = "",

    // Integrity & Verification
    val autoVerifyChecksum: Boolean = true,
    val defaultHashAlgorithm: HashAlgorithm = HashAlgorithm.SHA256,
    val saveChecksumReceipt: Boolean = false,

    // Built-in Browser & Grabber
    val browserAdBlockEnabled: Boolean = true,
    val browserBlockPopups: Boolean = true,
    val browserBlockRedirects: Boolean = true,
    val browserCustomBlockedDomains: String = "",
    val browserDesktopMode: Boolean = false,
    val browserSearchEngine: String = "https://duckduckgo.com/?q=",
    val browserClearOnExit: Boolean = false,
    val browserSniffMedia: Boolean = true,

    // Queue, Battery & Alerts
    val chargingOnly: Boolean = false,
    val pauseOnLowBattery: Boolean = true,
    val notifyOnComplete: Boolean = true,
    val vibrateOnComplete: Boolean = true,

    // Appearance & Updates
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val autoCheckUpdates: Boolean = true
) {
    val chunkSizeBytes: Long
        get() = if (chunkSizeMb <= 0) 0L else chunkSizeMb.toLong() * 1024 * 1024
}
