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
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.min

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
 * - Dynamic chunk work-stealing across any number of mirrors
 * - Live mirror addition & expired-link refresh mid-download
 * - Per-mirror & total connection limits
 * - Positional thread-safe FileChannel writes
 * - Optional boundary spot-checking & bad-mirror quarantine
 * - Single-stream (200 OK) fallback for non-range hosts
 * - Global speed limiter & exponential backoff retries
 */
class MultiMirrorDownloadEngine(
    private val client: OkHttpClient,
    private val settingsProvider: () -> AppSettings
) {

    class RunningTask internal constructor(
        val taskId: Long,
        private val scope: CoroutineScope,
        private val mutex: Mutex,
        private val mirrorsMap: ConcurrentHashMap<Long, MutableMirror>,
        private val chunksList: MutableList<MutableChunk>,
        private val spawnMirrorWorkers: (MutableMirror) -> Unit,
        private val cancelAction: () -> Unit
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
    }

    internal class MutableMirror(initial: MirrorSource) {
        @Volatile var source: MirrorSource = initial
        val bytesDownloaded = AtomicLong(initial.bytesDownloaded)
        val windowBytes = AtomicLong(0L)
        @Volatile var speedBps: Long = 0L
        val activeWorkers = AtomicInteger(0)
        val errorCount = AtomicInteger(initial.errorCount)
        @Volatile var lastSampleHashChecked: Boolean = false
        val workerJobs: MutableList<Job> = mutableListOf()

        fun snapshot(): MirrorSource = source.copy(
            bytesDownloaded = bytesDownloaded.get(),
            speedBytesPerSec = speedBps,
            activeConnections = activeWorkers.get(),
            errorCount = errorCount.get()
        )
    }

    internal class MutableChunk(initial: ChunkState) {
        val index = initial.index
        val startByte = initial.startByte
        val endByte = initial.endByte
        val length = (endByte - startByte) + 1L
        @Volatile var downloadedBytes: Long = initial.downloadedBytes
        @Volatile var mirrorId: Long? = initial.mirrorId
        @Volatile var status: ChunkStatus = initial.status
        @Volatile var sampleByteOffset: Long = startByte
        @Volatile var sampleBytes: ByteArray? = null

        fun snapshot(taskId: Long): ChunkState = ChunkState(
            taskId = taskId,
            index = index,
            startByte = startByte,
            endByte = endByte,
            downloadedBytes = downloadedBytes,
            mirrorId = mirrorId,
            status = status
        )
    }

    companion object {
        private const val READ_BUFFER_SIZE = 64 * 1024
        private const val SAMPLE_CHECK_BYTES = 4096

        fun createInitialChunks(taskId: Long, totalBytes: Long, preferredChunkBytes: Long): List<ChunkState> {
            if (totalBytes <= 0L) return emptyList()
            // For small files (< preferredChunkBytes * 2), pick finer chunks so multi-mirror parallelism shines.
            val dynamicBase = when {
                totalBytes <= 256 * 1024L -> 64 * 1024L
                totalBytes <= 4 * 1024 * 1024L -> min(preferredChunkBytes, 256 * 1024L)
                totalBytes <= 64 * 1024 * 1024L -> min(preferredChunkBytes, 2 * 1024 * 1024L)
                else -> preferredChunkBytes.coerceAtLeast(1024 * 1024L)
            }
            // Cap total chunk rows to 1024 so DB persistence stays instant even on 50 GB ISOs
            val minChunkForCap = ceil(totalBytes.toDouble() / 1024.0).toLong()
            val chunkSize = maxOf(dynamicBase, minChunkForCap)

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
    }

    suspend fun runDownload(
        taskId: Long,
        outputFile: File,
        totalBytes: Long,
        initialMirrors: List<MirrorSource>,
        initialChunks: List<ChunkState>,
        expectedChecksumAlgo: HashAlgorithm? = null,
        expectedChecksumHex: String? = null,
        onRunningHandleReady: ((RunningTask) -> Unit)? = null,
        onEvent: suspend (EngineProgressEvent) -> Unit
    ): EngineProgressEvent {
        val settings = settingsProvider()
        val mutex = Mutex()
        val mirrorsMap = ConcurrentHashMap<Long, MutableMirror>()
        initialMirrors.forEach { mirrorsMap[it.id] = MutableMirror(it) }

        val effectiveChunks = if (totalBytes > 0L && initialChunks.isEmpty()) {
            createInitialChunks(taskId, totalBytes, settings.chunkSizeBytes)
        } else {
            initialChunks
        }
        val chunksList = effectiveChunks.map { chunk ->
            // Reset any previously in-flight chunks back to PENDING for clean resume
            val resetStatus = if (chunk.status == ChunkStatus.DOWNLOADING) ChunkStatus.PENDING else chunk.status
            MutableChunk(chunk.copy(status = resetStatus))
        }.toMutableList()

        val parentDir = outputFile.parentFile
        if (parentDir != null && !parentDir.exists()) parentDir.mkdirs()

        val supportsRangePool = totalBytes > 0L && chunksList.isNotEmpty() &&
            initialMirrors.any { it.acceptsRanges }

        val taskScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pausedOrCancelled = AtomicBoolean(false)
        val totalWindowBytes = AtomicLong(0L)
        var lastEmaSpeed = 0L
        val lastLimiterTime = AtomicLong(System.nanoTime())
        val limiterBytes = AtomicLong(0L)

        fun computeDownloadedTotal(): Long = chunksList.sumOf { it.downloadedBytes }

        suspend fun emitProgress(
            status: DownloadStatus,
            verification: VerificationResult? = null,
            errorMessage: String? = null
        ): EngineProgressEvent {
            val dl = if (supportsRangePool) computeDownloadedTotal() else mirrorsMap.values.maxOfOrNull { it.bytesDownloaded.get() } ?: 0L
            val speed = lastEmaSpeed
            val eta = if (totalBytes > 0L && speed > 0L && dl < totalBytes) {
                (totalBytes - dl) / speed
            } else null
            val event = EngineProgressEvent(
                status = status,
                downloadedBytes = dl.coerceAtMost(if (totalBytes > 0) totalBytes else Long.MAX_VALUE),
                totalBytes = totalBytes,
                speedBytesPerSec = speed,
                etaSeconds = eta,
                mirrors = mirrorsMap.values.map { it.snapshot() }.sortedBy { it.id },
                chunks = chunksList.map { it.snapshot(taskId) },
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
                mirrors = mirrorsMap.values.map { it },
                totalBytes = totalBytes,
                expectedChecksumAlgo = expectedChecksumAlgo,
                expectedChecksumHex = expectedChecksumHex,
                settings = settings,
                onEvent = onEvent
            )
        }

        val raf = RandomAccessFile(outputFile, "rw")
        if (settings.preallocateSpace || raf.length() < totalBytes) {
            runCatching { raf.setLength(totalBytes) }
        }
        val channel: FileChannel = raf.channel
        val totalSemaphore = Semaphore(settings.maxTotalConnectionsPerFile.coerceAtLeast(1))
        val activeJobs = ConcurrentHashMap<Long, Job>()
        val jobIdCounter = AtomicLong(0L)
        val allFinished = AtomicBoolean(false)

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
            val peer = mirrorsMap.values.firstOrNull {
                it.source.id != suspect.source.id &&
                    it.source.status != MirrorStatus.QUARANTINED &&
                    it.source.status != MirrorStatus.EXPIRED &&
                    it.source.status != MirrorStatus.FAILED &&
                    it.source.status != MirrorStatus.NO_RANGE &&
                    it.source.acceptsRanges
            } ?: return true

            return try {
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
                true // Network blip on peer shouldn't wrongly quarantine suspect
            }
        }

        suspend fun quarantineMirror(bad: MutableMirror, reason: String) {
            mutex.withLock {
                bad.source = bad.source.copy(status = MirrorStatus.QUARANTINED, lastError = reason)
                bad.bytesDownloaded.set(0L)
                chunksList.forEach { chunk ->
                    if (chunk.mirrorId == bad.source.id) {
                        chunk.downloadedBytes = 0L
                        chunk.mirrorId = null
                        chunk.status = ChunkStatus.PENDING
                        chunk.sampleBytes = null
                    }
                }
            }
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

                        val chunk = mutex.withLock {
                            chunksList.firstOrNull {
                                it.status == ChunkStatus.PENDING || it.status == ChunkStatus.FAILED
                            }?.also {
                                it.status = ChunkStatus.DOWNLOADING
                                it.mirrorId = mirror.source.id
                            }
                        } ?: break

                        mirror.source = mirror.source.copy(status = MirrorStatus.ACTIVE)

                        var acquired = false
                        try {
                            totalSemaphore.acquire()
                            acquired = true
                            val startReq = chunk.startByte + chunk.downloadedBytes
                            if (startReq > chunk.endByte) {
                                mutex.withLock { chunk.status = ChunkStatus.COMPLETED }
                                continue
                            }

                            val req = buildRequest(
                                url = mirror.source.url,
                                headers = mirror.source.headers,
                                enforceIdentityEncoding = settingsProvider().enforceIdentityEncoding
                            )
                                .header("Range", "bytes=$startReq-${chunk.endByte}")
                                .get()
                                .build()

                            client.newCall(req).execute().use { resp ->
                                when {
                                    resp.code == 401 || resp.code == 403 || resp.code == 410 -> {
                                        mutex.withLock {
                                            chunk.status = ChunkStatus.PENDING
                                            chunk.mirrorId = null
                                            mirror.source = mirror.source.copy(
                                                status = MirrorStatus.EXPIRED,
                                                lastError = "HTTP ${resp.code} (link expired or forbidden)"
                                            )
                                        }
                                        return@launch
                                    }
                                    resp.code == 200 -> {
                                        mutex.withLock {
                                            chunk.status = ChunkStatus.PENDING
                                            chunk.mirrorId = null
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
                                var pos = startReq
                                val captureSample = !mirror.lastSampleHashChecked &&
                                    settingsProvider().autoQuarantineBadMirror &&
                                    chunk.downloadedBytes == 0L
                                val sampleBuf = if (captureSample) {
                                    ByteArray(min(SAMPLE_CHECK_BYTES.toLong(), chunk.length).toInt())
                                } else null
                                var sampleFilled = 0

                                while (pos <= chunk.endByte) {
                                    ensureActive()
                                    if (pausedOrCancelled.get() || mirror.source.status == MirrorStatus.PAUSED ||
                                        mirror.source.status == MirrorStatus.QUARANTINED
                                    ) {
                                        break
                                    }
                                    val maxToRead = min(buffer.size.toLong(), chunk.endByte - pos + 1L).toInt()
                                    val read = stream.read(buffer, 0, maxToRead)
                                    if (read == -1) break
                                    if (read == 0) continue

                                    if (sampleBuf != null && sampleFilled < sampleBuf.size) {
                                        val copyLen = min(read, sampleBuf.size - sampleFilled)
                                        System.arraycopy(buffer, 0, sampleBuf, sampleFilled, copyLen)
                                        sampleFilled += copyLen
                                    }

                                    // Thread-safe positional write directly to disjoint byte offset
                                    val bb = ByteBuffer.wrap(buffer, 0, read)
                                    var written = 0
                                    while (bb.hasRemaining()) {
                                        written += channel.write(bb, pos + written)
                                    }

                                    pos += read
                                    chunk.downloadedBytes = (pos - chunk.startByte).coerceAtMost(chunk.length)
                                    mirror.bytesDownloaded.addAndGet(read.toLong())
                                    mirror.windowBytes.addAndGet(read.toLong())
                                    totalWindowBytes.addAndGet(read.toLong())

                                    applyRateLimit(read)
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
                                if (chunk.status == ChunkStatus.DOWNLOADING && chunk.downloadedBytes < chunk.length) {
                                    chunk.status = ChunkStatus.PENDING
                                    chunk.mirrorId = null
                                }
                            }
                            throw ce
                        } catch (e: Exception) {
                            val errors = mirror.errorCount.incrementAndGet()
                            val maxRetries = settingsProvider().retryCount
                            mutex.withLock {
                                if (chunk.status == ChunkStatus.DOWNLOADING && chunk.downloadedBytes < chunk.length) {
                                    chunk.status = ChunkStatus.PENDING
                                    chunk.mirrorId = null
                                }
                                mirror.source = mirror.source.copy(lastError = e.message ?: "Network error")
                                if (errors > maxRetries) {
                                    mirror.source = mirror.source.copy(status = MirrorStatus.FAILED)
                                }
                            }
                            if (errors > maxRetries) break
                            delay((300L * errors).coerceAtMost(5000L))
                        } finally {
                            if (acquired) totalSemaphore.release()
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
            val perMirror = min(
                mirror.source.maxConnections.coerceAtLeast(1),
                settingsProvider().maxConnectionsPerMirror.coerceAtLeast(1)
            )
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
            }
        )
        onRunningHandleReady?.invoke(handle)

        // Periodic speed & progress reporter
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

            // Supervisor loop: wait until all chunks complete, user pauses, or no viable workers remain
            while (true) {
                if (pausedOrCancelled.get()) {
                    allFinished.set(true)
                    activeJobs.values.forEach { it.cancel() }
                    return emitProgress(DownloadStatus.PAUSED)
                }
                val doneAll = mutex.withLock { chunksList.all { it.status == ChunkStatus.COMPLETED } }
                if (doneAll) {
                    break
                }
                // Check if workers stopped while chunks remain (e.g., all mirrors expired/failed)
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
                        return emitProgress(DownloadStatus.FAILED, errorMessage = reason)
                    } else {
                        // Respawn idle viable mirrors for remaining pending chunks
                        mirrorsMap.values.forEach { m ->
                            if (m.source.status == MirrorStatus.IDLE && m.source.acceptsRanges) {
                                spawnMirrorWorkers(m)
                            }
                        }
                    }
                }
                delay(150L)
            }

            allFinished.set(true)
            channel.force(true)

            // Final verification pass
            var verification: VerificationResult? = null
            if (settingsProvider().autoVerifyChecksum || !expectedChecksumHex.isNullOrBlank()) {
                val algo = expectedChecksumAlgo ?: settingsProvider().defaultHashAlgorithm
                emitProgress(DownloadStatus.VERIFYING)
                verification = ChecksumVerifier.verifyFile(outputFile, algo, expectedChecksumHex)
            }

            val finalStatus = if (verification?.status == VerificationStatus.MISMATCH) {
                DownloadStatus.FAILED
            } else {
                DownloadStatus.COMPLETED
            }
            val errMsg = if (finalStatus == DownloadStatus.FAILED) verification?.message else null
            emitProgress(finalStatus, verification = verification, errorMessage = errMsg)
        } catch (_: CancellationException) {
            pausedOrCancelled.set(true)
            emitProgress(DownloadStatus.PAUSED)
        } catch (e: Exception) {
            emitProgress(DownloadStatus.FAILED, errorMessage = e.message ?: "Download failed")
        } finally {
            allFinished.set(true)
            reporterJob.cancel()
            activeJobs.values.forEach { it.cancel() }
            runCatching { channel.close() }
            runCatching { raf.close() }
            taskScope.cancel()
        }
    }

    private suspend fun runSingleStreamFallback(
        taskId: Long,
        outputFile: File,
        mirrors: List<MutableMirror>,
        totalBytes: Long,
        expectedChecksumAlgo: HashAlgorithm?,
        expectedChecksumHex: String?,
        settings: AppSettings,
        onEvent: suspend (EngineProgressEvent) -> Unit
    ): EngineProgressEvent {
        var lastError: String? = null
        for (mirror in mirrors) {
            try {
                mirror.source = mirror.source.copy(status = MirrorStatus.ACTIVE)
                val req = buildRequest(mirror.source.url, mirror.source.headers, settings.enforceIdentityEncoding)
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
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
                    outputFile.outputStream().use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buffer)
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
                    val verification = if (settings.autoVerifyChecksum || !expectedChecksumHex.isNullOrBlank()) {
                        ChecksumVerifier.verifyFile(outputFile, expectedChecksumAlgo ?: settings.defaultHashAlgorithm, expectedChecksumHex)
                    } else null
                    val finalStatus = if (verification?.status == VerificationStatus.MISMATCH) DownloadStatus.FAILED else DownloadStatus.COMPLETED
                    val event = EngineProgressEvent(
                        status = finalStatus,
                        downloadedBytes = downloaded,
                        totalBytes = if (knownTotal > 0) knownTotal else downloaded,
                        speedBytesPerSec = 0L,
                        etaSeconds = 0L,
                        mirrors = mirrors.map { it.snapshot() },
                        chunks = emptyList(),
                        verification = verification,
                        errorMessage = if (finalStatus == DownloadStatus.FAILED) verification?.message else null
                    )
                    onEvent(event)
                    return event
                }
            } catch (e: Exception) {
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
