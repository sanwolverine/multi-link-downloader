package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.ChunkState
import com.mirrorpull.app.core.model.ChunkStatus
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MirrorSource
import com.mirrorpull.app.core.model.MirrorStatus
import com.mirrorpull.app.core.model.VerificationResult
import com.mirrorpull.app.core.model.VerificationStatus
import com.mirrorpull.app.core.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.min

/**
 * Pure-JVM storage target abstraction so downloads can write directly into
 * a regular File (legacy / JVM tests) or a MediaStore ParcelFileDescriptor
 * FileChannel (Android 10+ zero-copy direct Downloads/MirrorPull writes).
 */
interface EngineStorage : Closeable {
    val channel: FileChannel
    fun currentLength(): Long
    fun setLength(bytes: Long)
    fun openReadStream(): InputStream
    fun openWriteStream(): OutputStream
    fun description(): String
}

class FileEngineStorage(private val file: File) : EngineStorage {
    private val raf: RandomAccessFile by lazy {
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw")
    }
    override val channel: FileChannel get() = raf.channel
    override fun currentLength(): Long = runCatching { if (file.exists()) file.length() else 0L }.getOrDefault(0L)
    override fun setLength(bytes: Long) { raf.setLength(bytes) }
    override fun openReadStream(): InputStream = file.inputStream()
    override fun openWriteStream(): OutputStream {
        file.parentFile?.mkdirs()
        return file.outputStream()
    }
    override fun description(): String = file.absolutePath
    override fun close() {
        runCatching { raf.channel.close() }
        runCatching { raf.close() }
    }
}

data class EngineProgressEvent(
    val status: DownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val mirrors: List<MirrorSource>,
    val chunks: List<ChunkState>,
    val verification: VerificationResult? = null,
    val errorMessage: String? = null
)

/**
 * Pure-JVM multi-mirror segmented download engine with:
 * - Dynamic chunk work-stealing & tail-end splitting across any number of mirrors
 * - Stalled-connection detection & automatic reassignment
 * - Per-host auto-learned & manual connection limits (HTTP 429/503 backoff)
 * - Live mirror addition & expired-link refresh mid-download
 * - Stop-and-keep support for unknown-length / non-resumable streams
 * - Positional thread-safe FileChannel writes & RTT measurement
 * - Optional boundary spot-checking & bad-mirror quarantine
 * - Global speed limiter & exponential backoff retries
 */
class MultiMirrorDownloadEngine(
    private val client: OkHttpClient,
    private val settingsProvider: () -> AppSettings,
    private val hostLimiter: HostConnectionLimiter = HostConnectionLimiter(),
    private val laneProvider: NetworkLaneProvider = DefaultLaneProvider
) {

    class RunningTask internal constructor(
        val taskId: Long,
        private val scope: CoroutineScope,
        private val mutex: Mutex,
        private val mirrorsMap: ConcurrentHashMap<Long, MutableMirror>,
        private val chunksList: MutableList<MutableChunk>,
        private val spawnMirrorWorkers: (MutableMirror) -> Unit,
        private val cancelAction: () -> Unit,
        private val stopAndKeepAction: () -> Unit
    ) {
        suspend fun addMirrorLive(mirror: MirrorSource) {
            val mutable = mutex.withLock {
                if (mirrorsMap.containsKey(mirror.id)) return
                MutableMirror(mirror).also { mirrorsMap[mirror.id] = it }
            }
            spawnMirrorWorkers(mutable)
        }

        suspend fun refreshMirrorLive(mirrorId: Long, newUrl: String, newHost: String, newHeaders: Map<String, String>) {
            val mutable = mutex.withLock {
                val existing = mirrorsMap[mirrorId] ?: return
                existing.source = existing.source.copy(
                    url = newUrl,
                    host = newHost,
                    headers = newHeaders,
                    status = MirrorStatus.ACTIVE,
                    errorCount = 0,
                    lastError = null
                )
                existing.errorCount.set(0)
                existing.activeWorkers.set(0)
                existing
            }
            spawnMirrorWorkers(mutable)
        }

        suspend fun pauseMirror(mirrorId: Long) {
            mutex.withLock {
                val existing = mirrorsMap[mirrorId] ?: return
                existing.source = existing.source.copy(status = MirrorStatus.PAUSED)
            }
        }

        suspend fun resumeMirror(mirrorId: Long) {
            val mutable = mutex.withLock {
                val existing = mirrorsMap[mirrorId] ?: return
                existing.source = existing.source.copy(status = MirrorStatus.IDLE, errorCount = 0, lastError = null)
                existing.errorCount.set(0)
                existing
            }
            spawnMirrorWorkers(mutable)
        }

        fun pauseOrCancel() {
            cancelAction()
        }

        fun stopAndKeep() {
            stopAndKeepAction()
        }

        fun scaleWorkers() {
            mirrorsMap.values.forEach { m ->
                if (m.source.acceptsRanges &&
                    m.source.status != MirrorStatus.PAUSED &&
                    m.source.status != MirrorStatus.EXPIRED &&
                    m.source.status != MirrorStatus.QUARANTINED &&
                    m.source.status != MirrorStatus.FAILED &&
                    m.source.status != MirrorStatus.NO_RANGE
                ) {
                    spawnMirrorWorkers(m)
                }
            }
        }
    }

    internal class MutableMirror(initial: MirrorSource) {
        @Volatile var source: MirrorSource = initial
        val bytesDownloaded = AtomicLong(initial.bytesDownloaded)
        val windowBytes = AtomicLong(0L)
        @Volatile var speedBps: Long = 0L
        @Volatile var latencyMs: Long? = initial.latencyMs
        val activeWorkers = AtomicInteger(0)
        val errorCount = AtomicInteger(initial.errorCount)
        @Volatile var lastSampleHashChecked: Boolean = false
        val workerJobs: MutableList<Job> = mutableListOf()

        fun snapshot(): MirrorSource = source.copy(
            bytesDownloaded = bytesDownloaded.get(),
            speedBytesPerSec = speedBps,
            activeConnections = activeWorkers.get(),
            errorCount = errorCount.get(),
            latencyMs = latencyMs
        )
    }

    internal class MutableChunk(initial: ChunkState) {
        val index = initial.index
        val startByte = initial.startByte
        @Volatile var endByte = initial.endByte
        val length: Long get() = (endByte - startByte) + 1L
        @Volatile var downloadedBytes: Long = initial.downloadedBytes
        @Volatile var mirrorId: Long? = initial.mirrorId
        @Volatile var status: ChunkStatus = initial.status
        @Volatile var lastProgressMs: Long = System.currentTimeMillis()
        @Volatile var activeJob: Job? = null
        @Volatile var sampleBytes: ByteArray? = null

        fun snapshot(taskId: Long): ChunkState = ChunkState(
            taskId = taskId,
            index = index,
            startByte = startByte,
            endByte = endByte,
            downloadedBytes = downloadedBytes.coerceAtMost(length),
            mirrorId = mirrorId,
            status = status
        )
    }

    companion object {
        private const val READ_BUFFER_SIZE = 128 * 1024
        private const val WRITE_BATCH_SIZE = 256 * 1024
        private const val SAMPLE_CHECK_BYTES = 4096
        private const val MIN_SPLIT_REMAINING_BYTES = 128 * 1024L
        private const val MIN_SPLIT_HALF_BYTES = 64 * 1024L

        fun createInitialChunks(
            taskId: Long,
            totalBytes: Long,
            preferredChunkBytes: Long,
            targetParts: Int = 8
        ): List<ChunkState> {
            if (totalBytes <= 0L) return emptyList()
            val minChunkForCap = ceil(totalBytes.toDouble() / 1024.0).toLong()
            val chunkSize = if (preferredChunkBytes <= 0L) {
                // Auto / Equal Partition (IDM & MDM style): split file into large contiguous segments
                // so TCP congestion windows saturate without hundreds of small HTTP Range round-trips.
                val parts = targetParts.coerceIn(1, 32)
                val minPartBytes = if (totalBytes <= 512 * 1024L) 64 * 1024L else 256 * 1024L
                val equalPart = ceil(totalBytes.toDouble() / parts.toDouble()).toLong()
                maxOf(equalPart, minPartBytes, minChunkForCap)
            } else {
                val dynamicBase = when {
                    totalBytes <= 256 * 1024L -> 64 * 1024L
                    totalBytes <= 4 * 1024 * 1024L -> min(preferredChunkBytes, 256 * 1024L)
                    totalBytes <= 64 * 1024 * 1024L -> min(preferredChunkBytes, 2 * 1024 * 1024L)
                    else -> preferredChunkBytes.coerceAtLeast(1024 * 1024L)
                }
                maxOf(dynamicBase, minChunkForCap)
            }

            val chunks = mutableListOf<ChunkState>()
            var offset = 0L
            var index = 0
            while (offset < totalBytes) {
                val end = min(offset + chunkSize - 1L, totalBytes - 1L)
                chunks += ChunkState(
                    taskId = taskId,
                    index = index++,
                    startByte = offset,
                    endByte = end,
                    downloadedBytes = 0L,
                    mirrorId = null,
                    status = ChunkStatus.PENDING
                )
                offset = end + 1L
            }
            return chunks
        }

        /**
         * Verifies that [chunks] contiguously cover `[0, totalBytes - 1]` with no holes.
         * Returns any uncovered inclusive byte ranges so the engine can repair them instead of
         * falsely marking an incomplete file as COMPLETED.
         */
        fun findMissingByteRanges(chunks: List<ChunkState>, totalBytes: Long): List<LongRange> {
            if (totalBytes <= 0L) return emptyList()
            if (chunks.isEmpty()) return listOf(0L until totalBytes)
            val sorted = chunks.sortedBy { it.startByte }
            val gaps = mutableListOf<LongRange>()
            var cursor = 0L
            for (c in sorted) {
                val start = c.startByte.coerceAtLeast(0L)
                val end = c.endByte.coerceAtMost(totalBytes - 1L)
                if (start > cursor) {
                    gaps += cursor..(start - 1L)
                }
                if (c.downloadedBytes < c.length) {
                    val haveUntil = (start + c.downloadedBytes).coerceAtLeast(cursor)
                    if (haveUntil <= end) {
                        gaps += haveUntil..end
                    }
                }
                if (end + 1L > cursor) {
                    cursor = end + 1L
                }
            }
            if (cursor < totalBytes) {
                gaps += cursor..(totalBytes - 1L)
            }
            return gaps
        }
    }

    suspend fun runDownload(
        taskId: Long,
        outputFile: File,
        totalBytes: Long,
        initialMirrors: List<MirrorSource>,
        initialChunks: List<ChunkState>,
        expectedChecksumAlgo: HashAlgorithm? = null,
        expectedChecksumHex: String? = null,
        storageFactory: (() -> EngineStorage)? = null,
        onRunningHandleReady: ((RunningTask) -> Unit)? = null,
        onEvent: suspend (EngineProgressEvent) -> Unit
    ): EngineProgressEvent {
        val settings = settingsProvider()
        val mutex = Mutex()
        val mirrorsMap = ConcurrentHashMap<Long, MutableMirror>()
        initialMirrors.forEach { mirrorsMap[it.id] = MutableMirror(it) }

        val effectiveChunks = if (totalBytes > 0L && initialChunks.isEmpty()) {
            val rangeMirrors = initialMirrors.count { it.acceptsRanges }.coerceAtLeast(1)
            val plannedParts = min(
                settings.maxTotalConnectionsPerFile.coerceAtLeast(1),
                rangeMirrors * settings.maxConnectionsPerMirror.coerceAtLeast(1)
            )
            createInitialChunks(taskId, totalBytes, settings.chunkSizeBytes, targetParts = plannedParts)
        } else {
            initialChunks
        }
        val chunksList = effectiveChunks.map { chunk ->
            val resetStatus = if (chunk.status == ChunkStatus.DOWNLOADING) ChunkStatus.PENDING else chunk.status
            MutableChunk(chunk.copy(status = resetStatus))
        }.toMutableList()
        val nextChunkIndex = AtomicInteger((chunksList.maxOfOrNull { it.index } ?: -1) + 1)

        if (storageFactory == null) {
            val parentDir = outputFile.parentFile
            if (parentDir != null && !parentDir.exists()) parentDir.mkdirs()
        }

        val supportsRangePool = totalBytes > 0L && chunksList.isNotEmpty() &&
            initialMirrors.any { it.acceptsRanges }

        val taskScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pausedOrCancelled = AtomicBoolean(false)
        val stopAndKeepFlag = AtomicBoolean(false)
        val totalWindowBytes = AtomicLong(0L)
        var lastEmaSpeed = 0L
        val lastLimiterTime = AtomicLong(System.nanoTime())
        val limiterBytes = AtomicLong(0L)
        val lastGlobalByteMs = AtomicLong(System.currentTimeMillis())

        suspend fun emitProgress(
            status: DownloadStatus,
            verification: VerificationResult? = null,
            errorMessage: String? = null
        ): EngineProgressEvent {
            val (dl, snapshotChunks) = if (supportsRangePool) {
                mutex.withLock {
                    val sum = chunksList.sumOf { it.downloadedBytes.coerceAtMost(it.length) }
                    val snap = chunksList.map { it.snapshot(taskId) }
                    sum to snap
                }
            } else {
                (mirrorsMap.values.maxOfOrNull { it.bytesDownloaded.get() } ?: 0L) to emptyList()
            }
            val isTerminal = status == DownloadStatus.COMPLETED ||
                status == DownloadStatus.PAUSED ||
                status == DownloadStatus.FAILED
            val speed = if (isTerminal) 0L else lastEmaSpeed
            val eta = if (!isTerminal && totalBytes > 0L && speed > 0L && dl < totalBytes) {
                (totalBytes - dl) / speed
            } else null
            val event = EngineProgressEvent(
                status = status,
                downloadedBytes = dl.coerceAtMost(if (totalBytes > 0) totalBytes else Long.MAX_VALUE),
                totalBytes = totalBytes,
                speedBytesPerSec = speed,
                etaSeconds = eta,
                mirrors = mirrorsMap.values.map { it.snapshot() }.sortedBy { it.id },
                chunks = snapshotChunks,
                verification = verification,
                errorMessage = errorMessage
            )
            onEvent(event)
            return event
        }

        // Single-stream fallback when size is unknown or no mirror supports byte ranges
        if (!supportsRangePool) {
            return runSingleStreamFallback(
                taskId = taskId,
                outputFile = outputFile,
                storageFactory = storageFactory,
                mirrors = mirrorsMap.values.map { it },
                totalBytes = totalBytes,
                expectedChecksumAlgo = expectedChecksumAlgo,
                expectedChecksumHex = expectedChecksumHex,
                settings = settings,
                pausedOrCancelled = pausedOrCancelled,
                stopAndKeepFlag = stopAndKeepFlag,
                onRunningHandleReady = { cancelFn, keepFn ->
                    onRunningHandleReady?.invoke(
                        RunningTask(
                            taskId = taskId,
                            scope = taskScope,
                            mutex = mutex,
                            mirrorsMap = mirrorsMap,
                            chunksList = chunksList,
                            spawnMirrorWorkers = {},
                            cancelAction = cancelFn,
                            stopAndKeepAction = keepFn
                        )
                    )
                },
                onEvent = onEvent
            )
        }

        val storage: EngineStorage = try {
            storageFactory?.invoke() ?: FileEngineStorage(outputFile)
        } catch (e: Exception) {
            AppLogger.e("Storage", "Task #$taskId failed to open storage target", e)
            taskScope.cancel()
            return emitProgress(DownloadStatus.FAILED, errorMessage = "Unable to open output file: ${e.message}")
        }
        AppLogger.i("Engine", "Task #$taskId opened storage: ${storage.description()} (total=$totalBytes bytes, chunks=${chunksList.size})")
        if (settings.preallocateSpace || storage.currentLength() < totalBytes) {
            runCatching { storage.setLength(totalBytes) }
                .onFailure { AppLogger.w("Storage", "Task #$taskId preallocate/ftruncate skipped: ${it.message}") }
        }
        val channel: FileChannel = storage.channel
        val activePermits = AtomicInteger(0)
        val activeJobs = ConcurrentHashMap<Long, Job>()
        val jobIdCounter = AtomicLong(0L)
        val allFinished = AtomicBoolean(false)

        suspend fun acquireDynamicPermit() {
            while (!pausedOrCancelled.get() && !allFinished.get()) {
                val limit = settingsProvider().maxTotalConnectionsPerFile.coerceAtLeast(1)
                val cur = activePermits.get()
                if (cur < limit) {
                    if (activePermits.compareAndSet(cur, cur + 1)) return
                } else {
                    delay(80L)
                }
            }
            throw CancellationException("Download stopped")
        }
        fun releaseDynamicPermit() {
            activePermits.updateAndGet { (it - 1).coerceAtLeast(0) }
        }

        suspend fun applyRateLimit(bytesJustRead: Int) {
            val limitKbps = settingsProvider().globalSpeedLimitKbps
            if (limitKbps <= 0) return
            val limitBps = limitKbps.toLong() * 1024L
            val accumulated = limiterBytes.addAndGet(bytesJustRead.toLong())
            val now = System.nanoTime()
            val elapsedNs = (now - lastLimiterTime.get()).coerceAtLeast(1L)
            val expectedNs = (accumulated * 1_000_000_000L) / limitBps
            if (expectedNs > elapsedNs) {
                val sleepMs = (expectedNs - elapsedNs) / 1_000_000L
                if (sleepMs > 0) delay(sleepMs)
            }
            if (elapsedNs > 1_000_000_000L) {
                lastLimiterTime.set(System.nanoTime())
                limiterBytes.set(0L)
            }
        }

        suspend fun verifySampleAgainstHealthyMirror(
            suspect: MutableMirror,
            offset: Long,
            sample: ByteArray
        ): Boolean {
            if (!settingsProvider().boundaryOverlapCheckEnabled) return true
            val peers = mirrorsMap.values.filter {
                it.source.id != suspect.source.id &&
                    it.source.status != MirrorStatus.QUARANTINED &&
                    it.source.status != MirrorStatus.EXPIRED &&
                    it.source.status != MirrorStatus.FAILED &&
                    it.source.status != MirrorStatus.NO_RANGE &&
                    it.source.acceptsRanges
            }.take(2)
            if (peers.isEmpty()) return true

            var mismatches = 0
            for (peer in peers) {
                val matches = try {
                    val peerReq = buildRequest(peer.source.url, peer.source.headers, settingsProvider().enforceIdentityEncoding)
                        .header("Range", "bytes=$offset-${offset + sample.size - 1}")
                        .get()
                        .build()
                    client.newCall(peerReq).execute().use { resp ->
                        if (resp.code != 206) return@use true
                        val peerBytes = resp.body?.bytes() ?: return@use true
                        if (peerBytes.size != sample.size) return@use true
                        peerBytes.contentEquals(sample)
                    }
                } catch (_: Exception) {
                    true
                }
                if (matches) return true
                mismatches++
            }
            return mismatches == 0
        }

        suspend fun quarantineMirror(bad: MutableMirror, reason: String) {
            AppLogger.w("Mirror", "Quarantined ${bad.source.host}: $reason")
            mutex.withLock {
                bad.source = bad.source.copy(status = MirrorStatus.QUARANTINED, lastError = reason)
                bad.bytesDownloaded.set(0L)
                chunksList.forEach { chunk ->
                    if (chunk.mirrorId == bad.source.id) {
                        chunk.activeJob?.cancel()
                        chunk.activeJob = null
                        chunk.downloadedBytes = 0L
                        chunk.mirrorId = null
                        chunk.status = ChunkStatus.PENDING
                        chunk.sampleBytes = null
                    }
                }
            }
        }

        /**
         * Claims the next pending chunk, or splits the remaining tail of the chunk with the
         * longest estimated completion time (remaining / mirror speed) so fast mirrors immediately
         * rescue slower mirrors instead of splitting another fast mirror.
         */
        suspend fun claimNextChunk(mirror: MutableMirror): MutableChunk? = mutex.withLock {
            chunksList.firstOrNull {
                it.status == ChunkStatus.PENDING || it.status == ChunkStatus.FAILED
            }?.also {
                it.status = ChunkStatus.DOWNLOADING
                it.mirrorId = mirror.source.id
                it.lastProgressMs = System.currentTimeMillis()
                return@withLock it
            }

            if (!settingsProvider().dynamicWorkStealing || chunksList.size >= 1024) {
                return@withLock null
            }

            val candidate = chunksList
                .filter { it.status == ChunkStatus.DOWNLOADING }
                .maxByOrNull { c ->
                    val rem = ((c.endByte - (c.startByte + c.downloadedBytes)) + 1L).coerceAtLeast(0L)
                    if (rem < MIN_SPLIT_REMAINING_BYTES) return@maxByOrNull -1.0
                    val ownerSpeed = c.mirrorId?.let { mirrorsMap[it]?.speedBps } ?: 0L
                    val effectiveSpeed = ownerSpeed.coerceAtLeast(32L * 1024L).toDouble()
                    rem.toDouble() / effectiveSpeed
                } ?: return@withLock null

            val curPos = candidate.startByte + candidate.downloadedBytes
            val remaining = (candidate.endByte - curPos) + 1L
            if (remaining < MIN_SPLIT_REMAINING_BYTES) return@withLock null

            val splitStart = curPos + (remaining / 2L)
            if (splitStart <= curPos + MIN_SPLIT_HALF_BYTES || splitStart > candidate.endByte) {
                return@withLock null
            }

            val oldEnd = candidate.endByte
            candidate.endByte = splitStart - 1L
            val newChunk = MutableChunk(
                ChunkState(
                    taskId = taskId,
                    index = nextChunkIndex.getAndIncrement(),
                    startByte = splitStart,
                    endByte = oldEnd,
                    downloadedBytes = 0L,
                    mirrorId = mirror.source.id,
                    status = ChunkStatus.DOWNLOADING
                )
            ).apply {
                lastProgressMs = System.currentTimeMillis()
            }
            chunksList.add(newChunk)
            newChunk
        }

        fun launchWorker(mirror: MutableMirror) {
            val workerId = jobIdCounter.incrementAndGet()
            val job = taskScope.launch {
                mirror.activeWorkers.incrementAndGet()
                try {
                    while (isActive && !pausedOrCancelled.get() && !allFinished.get()) {
                        val st = mirror.source.status
                        if (st == MirrorStatus.PAUSED || st == MirrorStatus.EXPIRED ||
                            st == MirrorStatus.QUARANTINED || st == MirrorStatus.FAILED ||
                            st == MirrorStatus.NO_RANGE
                        ) {
                            break
                        }

                        val chunk = claimNextChunk(mirror) ?: break
                        chunk.activeJob = coroutineContext[Job]
                        mirror.source = mirror.source.copy(status = MirrorStatus.ACTIVE)

                        var acquired = false
                        try {
                            acquireDynamicPermit()
                            acquired = true
                            val startReq = chunk.startByte + chunk.downloadedBytes
                            if (startReq > chunk.endByte) {
                                mutex.withLock { chunk.status = ChunkStatus.COMPLETED }
                                continue
                            }

                            val lanes = laneProvider.availableLanes()
                            val activeLane = LaneScheduler.assignLane(
                                workerIndex = (workerId - 1L).toInt(),
                                availableLanes = lanes,
                                hostPinnedToDefault = laneProvider.isHostPinnedToDefault(mirror.source.host)
                            )
                            val laneClient = laneProvider.clientForLane(activeLane, client)

                            val req = buildRequest(
                                url = mirror.source.url,
                                headers = mirror.source.headers,
                                enforceIdentityEncoding = settingsProvider().enforceIdentityEncoding
                            )
                                .header("Range", "bytes=$startReq-${chunk.endByte}")
                                .get()
                                .build()

                            val reqStartNs = System.nanoTime()
                            laneClient.newCall(req).execute().use { resp ->
                                val elapsedMs = (System.nanoTime() - reqStartNs) / 1_000_000L
                                if (mirror.latencyMs == null || elapsedMs in 1..15_000) {
                                    val rtt = LatencyUtils.estimateRttMs(elapsedMs, mirror.source.url)
                                    mirror.latencyMs = mirror.latencyMs?.let { ((it * 0.6) + (rtt * 0.4)).toLong() } ?: rtt
                                }

                                when {
                                    resp.code == 401 || resp.code == 403 || resp.code == 410 -> {
                                        // If secondary cellular lane hits 401/403 on an IP-locked signed URL while Wi-Fi is up,
                                        // pin this host to default network and re-queue the chunk instead of expiring the mirror!
                                        if (activeLane == NetworkLane.CELLULAR && lanes.contains(NetworkLane.WIFI) &&
                                            (resp.code == 401 || resp.code == 403)
                                        ) {
                                            laneProvider.recordLaneAuthRejection(activeLane, mirror.source.host)
                                            mutex.withLock {
                                                chunk.status = ChunkStatus.PENDING
                                                chunk.mirrorId = null
                                                chunk.activeJob = null
                                            }
                                            return@use
                                        }
                                        mutex.withLock {
                                            chunk.status = ChunkStatus.PENDING
                                            chunk.mirrorId = null
                                            chunk.activeJob = null
                                            mirror.source = mirror.source.copy(
                                                status = MirrorStatus.EXPIRED,
                                                lastError = "HTTP ${resp.code} (link expired or forbidden)"
                                            )
                                        }
                                        return@launch
                                    }
                                    resp.code == 429 || resp.code == 503 -> {
                                        // Auto-learn tighter per-host connection limit!
                                        hostLimiter.recordThrottle(mirror.source.host, mirror.activeWorkers.get())
                                        throw IOException("HTTP ${resp.code} rate limit from ${mirror.source.host}")
                                    }
                                    resp.code == 200 -> {
                                        mutex.withLock {
                                            chunk.status = ChunkStatus.PENDING
                                            chunk.mirrorId = null
                                            chunk.activeJob = null
                                            mirror.source = mirror.source.copy(
                                                acceptsRanges = false,
                                                status = MirrorStatus.NO_RANGE,
                                                lastError = "Server ignored Range header (HTTP 200)"
                                            )
                                        }
                                        return@launch
                                    }
                                    resp.code != 206 -> {
                                        throw IOException("HTTP ${resp.code} from ${mirror.source.host}")
                                    }
                                }

                                val body = resp.body ?: throw IOException("Empty response body")
                                val stream = body.byteStream()
                                val buffer = ByteArray(READ_BUFFER_SIZE)
                                val writeBuf = ByteArray(WRITE_BATCH_SIZE)
                                var writeLen = 0
                                var batchStartPos = startReq
                                var pos = startReq
                                val captureSample = !mirror.lastSampleHashChecked &&
                                    settingsProvider().autoQuarantineBadMirror &&
                                    chunk.downloadedBytes == 0L
                                val sampleBuf = if (captureSample) {
                                    ByteArray(min(SAMPLE_CHECK_BYTES.toLong(), chunk.length).toInt())
                                } else null
                                var sampleFilled = 0

                                fun flushBatch() {
                                    if (writeLen <= 0) return
                                    val writeEnd = chunk.endByte
                                    val allowed = min(writeLen.toLong(), (writeEnd - batchStartPos) + 1L).toInt()
                                    if (allowed > 0) {
                                        val bb = ByteBuffer.wrap(writeBuf, 0, allowed)
                                        var written = 0
                                        while (bb.hasRemaining()) {
                                            written += channel.write(bb, batchStartPos + written)
                                        }
                                        chunk.downloadedBytes = ((batchStartPos + allowed) - chunk.startByte).coerceAtMost(chunk.length)
                                    }
                                    writeLen = 0
                                    batchStartPos = pos
                                }

                                try {
                                    while (pos <= chunk.endByte) {
                                        ensureActive()
                                        if (pausedOrCancelled.get() || mirror.source.status == MirrorStatus.PAUSED ||
                                            mirror.source.status == MirrorStatus.QUARANTINED
                                        ) {
                                            break
                                        }
                                        val targetEnd = chunk.endByte
                                        val maxToRead = min(buffer.size.toLong(), targetEnd - pos + 1L).toInt()
                                        if (maxToRead <= 0) break
                                        val read = stream.read(buffer, 0, maxToRead)
                                        if (read == -1) break
                                        if (read == 0) continue

                                        val nowMs = System.currentTimeMillis()
                                        chunk.lastProgressMs = nowMs
                                        lastGlobalByteMs.set(nowMs)

                                        val writeEnd = chunk.endByte
                                        val allowedWrite = min(read.toLong(), (writeEnd - pos) + 1L).toInt()
                                        if (allowedWrite <= 0) break

                                        if (sampleBuf != null && sampleFilled < sampleBuf.size) {
                                            val copyLen = min(allowedWrite, sampleBuf.size - sampleFilled)
                                            System.arraycopy(buffer, 0, sampleBuf, sampleFilled, copyLen)
                                            sampleFilled += copyLen
                                        }

                                        if (writeLen + allowedWrite > writeBuf.size) {
                                            flushBatch()
                                        }
                                        if (allowedWrite >= writeBuf.size) {
                                            val bb = ByteBuffer.wrap(buffer, 0, allowedWrite)
                                            var written = 0
                                            while (bb.hasRemaining()) {
                                                written += channel.write(bb, pos + written)
                                            }
                                            pos += allowedWrite
                                            batchStartPos = pos
                                            chunk.downloadedBytes = (pos - chunk.startByte).coerceAtMost(chunk.length)
                                        } else {
                                            if (writeLen == 0) batchStartPos = pos
                                            System.arraycopy(buffer, 0, writeBuf, writeLen, allowedWrite)
                                            writeLen += allowedWrite
                                            pos += allowedWrite
                                            if (writeLen >= writeBuf.size) {
                                                flushBatch()
                                            }
                                        }

                                        mirror.bytesDownloaded.addAndGet(allowedWrite.toLong())
                                        mirror.windowBytes.addAndGet(allowedWrite.toLong())
                                        totalWindowBytes.addAndGet(allowedWrite.toLong())
                                        laneProvider.recordLaneBytes(activeLane, allowedWrite.toLong())

                                        applyRateLimit(allowedWrite)
                                    }
                                } finally {
                                    flushBatch()
                                }

                                if (sampleBuf != null && sampleFilled == sampleBuf.size && mirrorsMap.size > 1) {
                                    val ok = verifySampleAgainstHealthyMirror(mirror, chunk.startByte, sampleBuf)
                                    mirror.lastSampleHashChecked = true
                                    if (!ok) {
                                        quarantineMirror(mirror, "Data mismatch detected against healthy mirror")
                                        return@launch
                                    }
                                }

                                mutex.withLock {
                                    chunk.activeJob = null
                                    if (chunk.downloadedBytes >= chunk.length) {
                                        chunk.status = ChunkStatus.COMPLETED
                                        mirror.errorCount.set(0)
                                    } else {
                                        chunk.status = ChunkStatus.PENDING
                                        chunk.mirrorId = null
                                    }
                                }
                            }
                        } catch (ce: CancellationException) {
                            mutex.withLock {
                                chunk.activeJob = null
                                if (chunk.status == ChunkStatus.DOWNLOADING && chunk.downloadedBytes < chunk.length) {
                                    chunk.status = ChunkStatus.PENDING
                                    chunk.mirrorId = null
                                }
                            }
                            throw ce
                        } catch (e: Exception) {
                            val msg = e.message ?: "Network error"
                            val isNoSpace = msg.contains("ENOSPC", ignoreCase = true) ||
                                msg.contains("No space left", ignoreCase = true)
                            if (isNoSpace) {
                                AppLogger.e("Storage", "Task #$taskId disk full on ${mirror.source.host}: $msg")
                                mutex.withLock {
                                    chunk.activeJob = null
                                    if (chunk.status == ChunkStatus.DOWNLOADING && chunk.downloadedBytes < chunk.length) {
                                        chunk.status = ChunkStatus.PENDING
                                        chunk.mirrorId = null
                                    }
                                    mirror.source = mirror.source.copy(status = MirrorStatus.FAILED, lastError = "Not enough storage space")
                                }
                                break
                            }
                            val errors = mirror.errorCount.incrementAndGet()
                            val maxRetries = settingsProvider().retryCount
                            AppLogger.w("Mirror", "Task #$taskId ${mirror.source.host} error #$errors/$maxRetries: $msg")
                            mutex.withLock {
                                chunk.activeJob = null
                                if (chunk.status == ChunkStatus.DOWNLOADING && chunk.downloadedBytes < chunk.length) {
                                    chunk.status = ChunkStatus.PENDING
                                    chunk.mirrorId = null
                                }
                                mirror.source = mirror.source.copy(lastError = msg)
                                if (errors > maxRetries) {
                                    mirror.source = mirror.source.copy(status = MirrorStatus.FAILED)
                                }
                            }
                            if (errors > maxRetries) break
                            delay((300L * errors).coerceAtMost(5000L))
                        } finally {
                            chunk.activeJob = null
                            if (acquired) releaseDynamicPermit()
                        }
                    }
                } finally {
                    val remaining = mirror.activeWorkers.decrementAndGet()
                    if (remaining == 0 && mirror.source.status == MirrorStatus.ACTIVE) {
                        mirror.source = mirror.source.copy(status = MirrorStatus.IDLE)
                    }
                    activeJobs.remove(workerId)
                }
            }
            activeJobs[workerId] = job
            synchronized(mirror.workerJobs) { mirror.workerJobs.add(job) }
        }

        fun spawnMirrorWorkers(mirror: MutableMirror) {
            if (!mirror.source.acceptsRanges) return
            // Always honor the live maxConnectionsPerMirror setting (not a stale DB snapshot from when the mirror was added)
            val settingMax = settingsProvider().maxConnectionsPerMirror.coerceAtLeast(1)
            val perMirror = hostLimiter.getMaxConnections(mirror.source.host, settingMax)
            val needed = (perMirror - mirror.activeWorkers.get()).coerceAtLeast(0)
            repeat(needed) {
                launchWorker(mirror)
            }
        }

        val handle = RunningTask(
            taskId = taskId,
            scope = taskScope,
            mutex = mutex,
            mirrorsMap = mirrorsMap,
            chunksList = chunksList,
            spawnMirrorWorkers = ::spawnMirrorWorkers,
            cancelAction = {
                pausedOrCancelled.set(true)
                activeJobs.values.forEach { it.cancel() }
            },
            stopAndKeepAction = {
                pausedOrCancelled.set(true)
                stopAndKeepFlag.set(true)
                activeJobs.values.forEach { it.cancel() }
            }
        )
        onRunningHandleReady?.invoke(handle)

        val reporterJob = taskScope.launch {
            var lastTick = System.currentTimeMillis()
            while (isActive && !allFinished.get()) {
                delay(400L)
                val now = System.currentTimeMillis()
                val dt = ((now - lastTick).coerceAtLeast(1L)) / 1000.0
                lastTick = now

                val instantTotal = (totalWindowBytes.getAndSet(0L) / dt).toLong()
                lastEmaSpeed = if (lastEmaSpeed == 0L) instantTotal else ((lastEmaSpeed * 0.6) + (instantTotal * 0.4)).toLong()
                mirrorsMap.values.forEach { m ->
                    val inst = (m.windowBytes.getAndSet(0L) / dt).toLong()
                    m.speedBps = if (m.speedBps == 0L) inst else ((m.speedBps * 0.5) + (inst * 0.5)).toLong()
                }
                emitProgress(DownloadStatus.DOWNLOADING)
            }
        }

        // Stalled-connection watchdog: drops quiet workers while other connections are flowing
        val watchdogJob = taskScope.launch {
            while (isActive && !allFinished.get() && !pausedOrCancelled.get()) {
                delay(1000L)
                val stallMs = settingsProvider().stallTimeoutSec.coerceAtLeast(2) * 1000L
                val now = System.currentTimeMillis()
                val peersFlowing = (now - lastGlobalByteMs.get()) < 1500L
                if (!peersFlowing) continue
                mutex.withLock {
                    chunksList.forEach { chunk ->
                        if (chunk.status == ChunkStatus.DOWNLOADING && (now - chunk.lastProgressMs) > stallMs) {
                            chunk.activeJob?.cancel()
                            chunk.activeJob = null
                            chunk.status = ChunkStatus.PENDING
                            chunk.mirrorId = null
                            chunk.lastProgressMs = now
                        }
                    }
                }
            }
        }

        return try {
            emitProgress(DownloadStatus.DOWNLOADING)
            mirrorsMap.values.forEach { mirror ->
                if (mirror.source.status != MirrorStatus.PAUSED &&
                    mirror.source.status != MirrorStatus.QUARANTINED &&
                    mirror.source.status != MirrorStatus.EXPIRED &&
                    mirror.source.acceptsRanges
                ) {
                    spawnMirrorWorkers(mirror)
                }
            }

            while (true) {
                if (pausedOrCancelled.get()) {
                    allFinished.set(true)
                    activeJobs.values.forEach { it.cancel() }
                    return emitProgress(DownloadStatus.PAUSED)
                }
                val (doneAll, hasPendingWork) = mutex.withLock {
                    chunksList.all { it.status == ChunkStatus.COMPLETED } to
                        chunksList.any { it.status == ChunkStatus.PENDING || it.status == ChunkStatus.FAILED }
                }
                if (doneAll) {
                    val repaired = mutex.withLock {
                        var fixed = 0
                        chunksList.forEach { c ->
                            if (c.downloadedBytes < c.length) {
                                c.status = ChunkStatus.PENDING
                                c.mirrorId = null
                                fixed++
                            }
                        }
                        if (fixed == 0 && totalBytes > 0L) {
                            val gaps = findMissingByteRanges(chunksList.map { it.snapshot(taskId) }, totalBytes)
                            gaps.forEach { gap ->
                                chunksList.add(
                                    MutableChunk(
                                        ChunkState(
                                            taskId = taskId,
                                            index = nextChunkIndex.getAndIncrement(),
                                            startByte = gap.first,
                                            endByte = gap.last,
                                            downloadedBytes = 0L,
                                            mirrorId = null,
                                            status = ChunkStatus.PENDING
                                        )
                                    )
                                )
                                fixed++
                            }
                            if (gaps.isNotEmpty()) {
                                AppLogger.e("Engine", "Task #$taskId detected ${gaps.size} missing byte range(s) before completion; repairing: $gaps")
                            }
                        }
                        fixed
                    }
                    if (repaired == 0) break
                    AppLogger.w("Engine", "Task #$taskId requeued $repaired incomplete/gap chunk(s) instead of completing early")
                    continue
                }

                if (hasPendingWork) {
                    // Keep every viable mirror saturated after stall rescues or retries
                    mirrorsMap.values.forEach { m ->
                        if (m.source.acceptsRanges &&
                            m.source.status != MirrorStatus.EXPIRED &&
                            m.source.status != MirrorStatus.FAILED &&
                            m.source.status != MirrorStatus.QUARANTINED &&
                            m.source.status != MirrorStatus.NO_RANGE &&
                            m.source.status != MirrorStatus.PAUSED
                        ) {
                            spawnMirrorWorkers(m)
                        }
                    }
                }

                if (activeJobs.isEmpty()) {
                    val hasViableMirror = mirrorsMap.values.any {
                        it.source.acceptsRanges &&
                            it.source.status != MirrorStatus.EXPIRED &&
                            it.source.status != MirrorStatus.FAILED &&
                            it.source.status != MirrorStatus.QUARANTINED &&
                            it.source.status != MirrorStatus.NO_RANGE &&
                            it.source.status != MirrorStatus.PAUSED
                    }
                    if (!hasViableMirror) {
                        val anyExpired = mirrorsMap.values.any { it.source.status == MirrorStatus.EXPIRED }
                        val reason = if (anyExpired) {
                            "All mirrors expired or require refresh in browser"
                        } else {
                            mirrorsMap.values.firstNotNullOfOrNull { it.source.lastError } ?: "All mirrors failed"
                        }
                        AppLogger.e("Engine", "Task #$taskId failed: $reason")
                        return emitProgress(DownloadStatus.FAILED, errorMessage = reason)
                    } else {
                        mirrorsMap.values.forEach { m ->
                            if (m.source.acceptsRanges &&
                                m.source.status != MirrorStatus.EXPIRED &&
                                m.source.status != MirrorStatus.FAILED &&
                                m.source.status != MirrorStatus.QUARANTINED &&
                                m.source.status != MirrorStatus.NO_RANGE &&
                                m.source.status != MirrorStatus.PAUSED
                            ) {
                                spawnMirrorWorkers(m)
                            }
                        }
                    }
                }
                delay(150L)
            }

            allFinished.set(true)
            channel.force(true)

            val actualLen = storage.currentLength()
            if (totalBytes > 0L && actualLen in 0 until totalBytes) {
                val msg = "File incomplete on disk ($actualLen / $totalBytes bytes)"
                AppLogger.e("Engine", "Task #$taskId $msg")
                return emitProgress(DownloadStatus.FAILED, errorMessage = msg)
            }

            var verification: VerificationResult? = null
            if (settingsProvider().autoVerifyChecksum || !expectedChecksumHex.isNullOrBlank()) {
                val algo = expectedChecksumAlgo ?: settingsProvider().defaultHashAlgorithm
                emitProgress(DownloadStatus.VERIFYING)
                AppLogger.i("Engine", "Task #$taskId verifying ${algo.displayName} (size=$actualLen bytes)")
                verification = ChecksumVerifier.verifyStream(storage.openReadStream(), totalBytes, algo, expectedChecksumHex)
                AppLogger.i("Engine", "Task #$taskId verification=${verification.status} ${verification.message.orEmpty()}")
            }

            val finalStatus = if (verification?.status == VerificationStatus.MISMATCH) {
                DownloadStatus.FAILED
            } else {
                DownloadStatus.COMPLETED
            }
            val errMsg = if (finalStatus == DownloadStatus.FAILED) verification?.message else null
            AppLogger.i("Engine", "Task #$taskId finished with status=$finalStatus size=$actualLen/$totalBytes")
            emitProgress(finalStatus, verification = verification, errorMessage = errMsg)
        } catch (_: CancellationException) {
            pausedOrCancelled.set(true)
            emitProgress(DownloadStatus.PAUSED)
        } catch (e: Exception) {
            AppLogger.e("Engine", "Task #$taskId crashed during download", e)
            emitProgress(DownloadStatus.FAILED, errorMessage = e.message ?: "Download failed")
        } finally {
            allFinished.set(true)
            reporterJob.cancel()
            watchdogJob.cancel()
            activeJobs.values.forEach { it.cancel() }
            runCatching { storage.close() }
            taskScope.cancel()
        }
    }

    private suspend fun runSingleStreamFallback(
        taskId: Long,
        outputFile: File,
        storageFactory: (() -> EngineStorage)?,
        mirrors: List<MutableMirror>,
        totalBytes: Long,
        expectedChecksumAlgo: HashAlgorithm?,
        expectedChecksumHex: String?,
        settings: AppSettings,
        pausedOrCancelled: AtomicBoolean,
        stopAndKeepFlag: AtomicBoolean,
        onRunningHandleReady: (cancelFn: () -> Unit, keepFn: () -> Unit) -> Unit,
        onEvent: suspend (EngineProgressEvent) -> Unit
    ): EngineProgressEvent {
        var activeCall: okhttp3.Call? = null
        onRunningHandleReady(
            {
                pausedOrCancelled.set(true)
                activeCall?.cancel()
            },
            {
                stopAndKeepFlag.set(true)
                activeCall?.cancel()
            }
        )

        var lastError: String? = null
        for (mirror in mirrors) {
            try {
                mirror.source = mirror.source.copy(status = MirrorStatus.ACTIVE)
                val req = buildRequest(mirror.source.url, mirror.source.headers, settings.enforceIdentityEncoding)
                    .get()
                    .build()
                val t0 = System.nanoTime()
                val call = client.newCall(req)
                activeCall = call
                call.execute().use { resp ->
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                    mirror.latencyMs = LatencyUtils.estimateRttMs(elapsedMs, mirror.source.url)
                    if (resp.code == 401 || resp.code == 403 || resp.code == 410) {
                        mirror.source = mirror.source.copy(status = MirrorStatus.EXPIRED, lastError = "HTTP ${resp.code}")
                        lastError = "HTTP ${resp.code}"
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IOException("Empty response body")
                    val knownTotal = if (totalBytes > 0) totalBytes else body.contentLength()
                    var downloaded = 0L
                    var lastEmit = 0L
                    var lastBytes = 0L
                    val buffer = ByteArray(READ_BUFFER_SIZE)
                    val storage = storageFactory?.invoke() ?: FileEngineStorage(outputFile)
                    try {
                        storage.openWriteStream().use { out ->
                            body.byteStream().use { input ->
                                while (!pausedOrCancelled.get() && !stopAndKeepFlag.get()) {
                                    val read = try {
                                        input.read(buffer)
                                    } catch (e: IOException) {
                                        if (pausedOrCancelled.get() || stopAndKeepFlag.get()) -1 else throw e
                                    }
                                    if (read == -1) break
                                    out.write(buffer, 0, read)
                                    downloaded += read
                                    mirror.bytesDownloaded.set(downloaded)
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmit >= 400L) {
                                        val dt = ((now - lastEmit).coerceAtLeast(1L)) / 1000.0
                                        val speed = if (lastEmit == 0L) 0L else ((downloaded - lastBytes) / dt).toLong()
                                        mirror.speedBps = speed
                                        lastEmit = now
                                        lastBytes = downloaded
                                        onEvent(
                                            EngineProgressEvent(
                                                status = DownloadStatus.DOWNLOADING,
                                                downloadedBytes = downloaded,
                                                totalBytes = knownTotal,
                                                speedBytesPerSec = speed,
                                                etaSeconds = if (knownTotal > 0 && speed > 0) (knownTotal - downloaded) / speed else null,
                                                mirrors = mirrors.map { it.snapshot() },
                                                chunks = emptyList()
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        mirror.source = mirror.source.copy(status = MirrorStatus.IDLE)
                        if (pausedOrCancelled.get() && !stopAndKeepFlag.get()) {
                            return EngineProgressEvent(
                                status = DownloadStatus.PAUSED,
                                downloadedBytes = downloaded,
                                totalBytes = knownTotal,
                                speedBytesPerSec = 0L,
                                etaSeconds = null,
                                mirrors = mirrors.map { it.snapshot() },
                                chunks = emptyList()
                            ).also { onEvent(it) }
                        }
                        val finalTotal = if (stopAndKeepFlag.get() || knownTotal <= 0L) downloaded else knownTotal
                        val verification = if (settings.autoVerifyChecksum || !expectedChecksumHex.isNullOrBlank()) {
                            ChecksumVerifier.verifyStream(
                                storage.openReadStream(),
                                finalTotal,
                                expectedChecksumAlgo ?: settings.defaultHashAlgorithm,
                                expectedChecksumHex
                            )
                        } else null
                        val finalStatus = if (verification?.status == VerificationStatus.MISMATCH) DownloadStatus.FAILED else DownloadStatus.COMPLETED
                        val event = EngineProgressEvent(
                            status = finalStatus,
                            downloadedBytes = downloaded,
                            totalBytes = finalTotal,
                            speedBytesPerSec = 0L,
                            etaSeconds = null,
                            mirrors = mirrors.map { it.snapshot() },
                            chunks = emptyList(),
                            verification = verification,
                            errorMessage = if (finalStatus == DownloadStatus.FAILED) verification?.message else null
                        )
                        AppLogger.i("Engine", "Task #$taskId single-stream finished status=$finalStatus size=$downloaded/$finalTotal")
                        onEvent(event)
                        return event
                    } finally {
                        runCatching { storage.close() }
                    }
                }
            } catch (e: Exception) {
                if (stopAndKeepFlag.get()) {
                    val keptBytes = if (outputFile.exists()) outputFile.length() else 0L
                    return EngineProgressEvent(
                        status = DownloadStatus.COMPLETED,
                        downloadedBytes = keptBytes,
                        totalBytes = keptBytes,
                        speedBytesPerSec = 0L,
                        etaSeconds = 0L,
                        mirrors = mirrors.map { it.snapshot() },
                        chunks = emptyList()
                    ).also { onEvent(it) }
                }
                if (pausedOrCancelled.get()) {
                    return EngineProgressEvent(
                        status = DownloadStatus.PAUSED,
                        downloadedBytes = if (outputFile.exists()) outputFile.length() else 0L,
                        totalBytes = totalBytes,
                        speedBytesPerSec = 0L,
                        etaSeconds = null,
                        mirrors = mirrors.map { it.snapshot() },
                        chunks = emptyList()
                    ).also { onEvent(it) }
                }
                mirror.source = mirror.source.copy(status = MirrorStatus.FAILED, lastError = e.message)
                lastError = e.message
            }
        }
        return EngineProgressEvent(
            status = DownloadStatus.FAILED,
            downloadedBytes = 0L,
            totalBytes = totalBytes,
            speedBytesPerSec = 0L,
            etaSeconds = null,
            mirrors = mirrors.map { it.snapshot() },
            chunks = emptyList(),
            errorMessage = lastError ?: "Failed to download from all mirrors"
        ).also { onEvent(it) }
    }

    private fun buildRequest(
        url: String,
        headers: Map<String, String>,
        enforceIdentityEncoding: Boolean
    ): Request.Builder {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v)
        }
        if (enforceIdentityEncoding) {
            builder.header("Accept-Encoding", "identity")
        }
        return builder
    }
}
