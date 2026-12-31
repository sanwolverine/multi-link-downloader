package com.mirrorpull.app.core.service

import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.system.Os
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.mirrorpull.app.MirrorPullApp
import com.mirrorpull.app.core.engine.ChecksumVerifier
import com.mirrorpull.app.core.engine.EngineProgressEvent
import com.mirrorpull.app.core.engine.EngineStorage
import com.mirrorpull.app.core.engine.HostConnectionLimiter
import com.mirrorpull.app.core.engine.HostConnectionRule
import com.mirrorpull.app.core.engine.HttpHeaderUtils
import com.mirrorpull.app.core.engine.MirrorMatcher
import com.mirrorpull.app.core.engine.MultiMirrorDownloadEngine
import com.mirrorpull.app.core.util.AppLogger
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.AutoMatchMode
import com.mirrorpull.app.core.model.ChunkState
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.DownloadTaskSnapshot
import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MirrorMatchResult
import com.mirrorpull.app.core.model.MirrorSource
import com.mirrorpull.app.core.model.MirrorStatus
import com.mirrorpull.app.core.model.ProbeFingerprint
import com.mirrorpull.app.core.model.UrlProbeResult
import com.mirrorpull.app.core.model.VerificationResult
import com.mirrorpull.app.core.model.VerificationStatus
import com.mirrorpull.app.core.storage.BrowserBookmarkEntity
import com.mirrorpull.app.core.storage.BrowserHistoryEntity
import com.mirrorpull.app.core.storage.ChunkEntity
import com.mirrorpull.app.core.storage.DownloadEntity
import com.mirrorpull.app.core.storage.HeaderCodec
import com.mirrorpull.app.core.storage.MetalinkCodec
import com.mirrorpull.app.core.storage.MirrorEntity
import com.mirrorpull.app.core.storage.MirrorPullDatabase
import com.mirrorpull.app.core.storage.SettingsRepository
import com.mirrorpull.app.core.storage.safeCategory
import com.mirrorpull.app.core.storage.safeChunkStatus
import com.mirrorpull.app.core.storage.safeDownloadStatus
import com.mirrorpull.app.core.storage.safeHashAlgo
import com.mirrorpull.app.core.storage.safeMirrorStatus
import com.mirrorpull.app.core.storage.safeVerificationStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

sealed class PendingMirrorPrompt {
    data class MatchFound(
        val probe: UrlProbeResult,
        val matches: List<MirrorMatchResult>,
        val expectedAlgo: HashAlgorithm? = null,
        val expectedHex: String? = null
    ) : PendingMirrorPrompt()
}

data class RefreshMirrorRequest(
    val taskId: Long,
    val mirrorId: Long,
    val host: String,
    val oldUrl: String
)

data class ExportProgress(
    val taskId: Long,
    val fileName: String,
    val copiedBytes: Long,
    val totalBytes: Long,
    val speedBps: Long,
    val destinationLabel: String
) {
    val progress: Float
        get() = if (totalBytes > 0L) (copiedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

class DownloadCoordinator(
    private val context: Context,
    private val database: MirrorPullDatabase,
    val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadDao = database.downloadDao()
    private val mirrorDao = database.mirrorDao()
    private val chunkDao = database.chunkDao()
    val browserDao = database.browserDao()

    private val _tasks = MutableStateFlow<List<DownloadTaskSnapshot>>(emptyList())
    val tasks: StateFlow<List<DownloadTaskSnapshot>> = _tasks.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _mirrorPrompt = MutableStateFlow<PendingMirrorPrompt?>(null)
    val mirrorPrompt: StateFlow<PendingMirrorPrompt?> = _mirrorPrompt.asStateFlow()

    private val _refreshRequest = MutableStateFlow<RefreshMirrorRequest?>(null)
    val refreshRequest: StateFlow<RefreshMirrorRequest?> = _refreshRequest.asStateFlow()

    private val _exportProgress = MutableStateFlow<ExportProgress?>(null)
    val exportProgress: StateFlow<ExportProgress?> = _exportProgress.asStateFlow()
    private var exportJob: kotlinx.coroutines.Job? = null

    private val prefs = context.getSharedPreferences("mirrorpull_prefs", Context.MODE_PRIVATE)
    private val _hostRules = MutableStateFlow<List<HostConnectionRule>>(emptyList())
    val hostRules: StateFlow<List<HostConnectionRule>> = _hostRules.asStateFlow()

    val hostLimiter = HostConnectionLimiter(
        initialRules = loadHostRules(),
        onChanged = { map ->
            saveHostRules(map)
            _hostRules.value = map.values.sortedBy { it.host }
        }
    ).also {
        _hostRules.value = it.snapshot().values.sortedBy { r -> r.host }
    }

    data class PendingUndoDelete(
        val snapshot: DownloadTaskSnapshot,
        val deleteFile: Boolean
    )

    private val _pendingUndoDelete = MutableStateFlow<PendingUndoDelete?>(null)
    val pendingUndoDelete: StateFlow<PendingUndoDelete?> = _pendingUndoDelete.asStateFlow()

    data class LinkGrabberState(
        val isOpen: Boolean = false,
        val isScanning: Boolean = false,
        val results: List<com.mirrorpull.app.core.engine.LinkGrabResult> = emptyList(),
        val selectedUrls: Set<String> = emptySet(),
        val statusText: String? = null
    ) {
        val allFiles: List<com.mirrorpull.app.core.engine.GrabbedFile>
            get() = results.flatMap { it.files }.distinctBy { it.url }
    }

    private val _linkGrabberState = MutableStateFlow(LinkGrabberState())
    val linkGrabberState: StateFlow<LinkGrabberState> = _linkGrabberState.asStateFlow()

    val dualNetworkManager = DualNetworkBondManager(
        context = context,
        connectTimeoutSec = { settingsRepository.settings.value.connectTimeoutSec },
        readTimeoutSec = { settingsRepository.settings.value.readTimeoutSec },
        proxyConfig = {
            val s = settingsRepository.settings.value
            s.proxyHost.trim() to s.proxyPort
        }
    )
    val dualNetworkStatus: StateFlow<com.mirrorpull.app.core.engine.DualNetworkStatus> =
        dualNetworkManager.status

    fun syncDualNetworkBondingState() {
        val s = settingsRepository.settings.value
        val shouldBond = s.dualNetworkEnabled && !s.wifiOnly && runningHandles.isNotEmpty()
        if (shouldBond) {
            dualNetworkManager.startBonding()
        } else {
            dualNetworkManager.stopBonding()
        }
    }

    fun runLinkGrabber(rawInput: String, headers: Map<String, String> = emptyMap()) {
        if (rawInput.isBlank()) return
        _linkGrabberState.value = LinkGrabberState(
            isOpen = true,
            isScanning = true,
            statusText = "Analyzing link(s) and resolving direct downloads…"
        )
        scope.launch {
            val s = settingsRepository.settings.value
            val effectiveHeaders = applyDefaultUserAgent(headers, s)
            val grabber = com.mirrorpull.app.core.engine.LinkGrabber(buildHttpClient())
            val results = grabber.grabLinks(rawInput, effectiveHeaders, probeSizes = true)
            val allFiles = results.flatMap { it.files }.distinctBy { it.url }
            _linkGrabberState.value = LinkGrabberState(
                isOpen = true,
                isScanning = false,
                results = results,
                selectedUrls = allFiles.map { it.url }.toSet(),
                statusText = when {
                    allFiles.isNotEmpty() -> "Found ${allFiles.size} downloadable link(s)"
                    else -> results.firstNotNullOfOrNull { it.note } ?: "No downloadable links found"
                }
            )
        }
    }

    fun toggleGrabbedSelection(url: String) {
        val cur = _linkGrabberState.value
        val next = if (url in cur.selectedUrls) cur.selectedUrls - url else cur.selectedUrls + url
        _linkGrabberState.value = cur.copy(selectedUrls = next)
    }

    fun setAllGrabbedSelected(selectAll: Boolean) {
        val cur = _linkGrabberState.value
        val next = if (selectAll) cur.allFiles.map { it.url }.toSet() else emptySet()
        _linkGrabberState.value = cur.copy(selectedUrls = next)
    }

    fun closeLinkGrabber() {
        _linkGrabberState.value = _linkGrabberState.value.copy(isOpen = false)
    }

    fun downloadSelectedGrabbed(mergeAsMirrors: Boolean = false) {
        val cur = _linkGrabberState.value
        val picked = cur.allFiles.filter { it.url in cur.selectedUrls }
        if (picked.isEmpty()) return
        _linkGrabberState.value = LinkGrabberState()
        scope.launch {
            if (mergeAsMirrors && picked.size >= 2) {
                createTaskFromMultipleUrls(
                    urls = picked.map { it.url },
                    customFileName = picked.first().fileName,
                    expectedAlgo = picked.firstNotNullOfOrNull { it.expectedAlgo },
                    expectedHex = picked.firstNotNullOfOrNull { it.expectedHex }
                )
            } else {
                picked.forEach { file ->
                    submitUrlWithMirrorCheck(
                        url = file.url,
                        headers = file.headers,
                        preferredFileName = file.fileName,
                        expectedAlgo = file.expectedAlgo,
                        expectedHex = file.expectedHex,
                        skipAutoCrawl = true
                    )
                }
            }
        }
    }

    private val runningHandles = ConcurrentHashMap<Long, MultiMirrorDownloadEngine.RunningTask>()
    private val lastPersistMs = ConcurrentHashMap<Long, Long>()
    private val lastPersistedChunkCount = ConcurrentHashMap<Long, Int>()

    private val totalSpeedRing = ArrayDeque<Long>(40)
    private val _totalSpeedHistory = MutableStateFlow<List<Long>>(emptyList())
    val totalSpeedHistory: StateFlow<List<Long>> = _totalSpeedHistory.asStateFlow()

    private val taskSpeedRings = ConcurrentHashMap<Long, ArrayDeque<Long>>()
    private val _taskSpeedHistories = MutableStateFlow<Map<Long, List<Long>>>(emptyMap())
    val taskSpeedHistories: StateFlow<Map<Long, List<Long>>> = _taskSpeedHistories.asStateFlow()

    private fun recordSpeedSample(taskId: Long, taskSpeed: Long) {
        val ring = taskSpeedRings.getOrPut(taskId) { ArrayDeque(40) }
        synchronized(ring) {
            if (ring.size >= 40) ring.removeFirst()
            ring.addLast(taskSpeed.coerceAtLeast(0L))
            val copy = ring.toList()
            _taskSpeedHistories.value = _taskSpeedHistories.value + (taskId to copy)
        }
        val combined = _tasks.value
            .filter { it.status == DownloadStatus.DOWNLOADING }
            .sumOf { it.speedBytesPerSec }
        synchronized(totalSpeedRing) {
            if (totalSpeedRing.size >= 40) totalSpeedRing.removeFirst()
            totalSpeedRing.addLast(combined.coerceAtLeast(0L))
            _totalSpeedHistory.value = totalSpeedRing.toList()
        }
    }

    @Volatile private var cachedHttpClient: OkHttpClient? = null
    @Volatile private var cachedClientKey: String = ""

    private fun buildHttpClient(): OkHttpClient {
        val s = settingsRepository.settings.value
        val key = "${s.connectTimeoutSec}|${s.readTimeoutSec}|${s.proxyHost.trim()}|${s.proxyPort}"
        cachedHttpClient?.let { existing ->
            if (cachedClientKey == key) return existing
        }
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 32
        }
        val pool = okhttp3.ConnectionPool(32, 5, TimeUnit.MINUTES)
        val builder = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(pool)
            .connectTimeout(s.connectTimeoutSec.toLong(), TimeUnit.SECONDS)
            .readTimeout(s.readTimeoutSec.toLong(), TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
        if (s.proxyHost.isNotBlank() && s.proxyPort in 1..65535) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(s.proxyHost.trim(), s.proxyPort)))
        }
        return builder.build().also {
            cachedHttpClient = it
            cachedClientKey = key
        }
    }

    fun liveScaleActiveTasks() {
        runningHandles.values.forEach { it.scaleWorkers() }
    }

    init {
        scope.launch { reloadFromDatabase() }
    }

    suspend fun reloadFromDatabase() {
        val entities = downloadDao.getAllDownloads()
        val snapshots = entities.map { entity ->
            val mirrors = mirrorDao.getMirrorsForTask(entity.id).map { it.toModel() }
            val chunks = chunkDao.getChunksForTask(entity.id).map { it.toModel() }
            val restoredStatus = when (val st = safeDownloadStatus(entity.status)) {
                DownloadStatus.DOWNLOADING, DownloadStatus.PROBING, DownloadStatus.VERIFYING -> DownloadStatus.PAUSED
                else -> st
            }
            DownloadTaskSnapshot(
                id = entity.id,
                fileName = entity.fileName,
                normalizedFileName = entity.normalizedFileName,
                savePath = entity.savePath,
                publicUri = entity.publicUri,
                category = safeCategory(entity.category),
                mimeType = entity.mimeType,
                totalBytes = entity.totalBytes,
                downloadedBytes = entity.downloadedBytes,
                speedBytesPerSec = 0L,
                etaSeconds = null,
                status = restoredStatus,
                mirrors = mirrors,
                chunks = chunks,
                expectedChecksumAlgo = safeHashAlgo(entity.expectedChecksumAlgo),
                expectedChecksumHex = entity.expectedChecksumHex,
                computedChecksumHex = entity.computedChecksumHex,
                verificationStatus = safeVerificationStatus(entity.verificationStatus),
                fingerprint = ProbeFingerprint.deserialize(entity.fingerprintSerialized),
                errorMessage = entity.errorMessage,
                createdAt = entity.createdAt,
                completedAt = entity.completedAt
            )
        }
        _tasks.value = snapshots
    }

    suspend fun probeUrl(url: String, headers: Map<String, String> = emptyMap()): Result<UrlProbeResult> =
        runCatching {
            val s = settingsRepository.settings.value
            val effectiveHeaders = applyDefaultUserAgent(headers, s)
            MirrorMatcher(buildHttpClient()).probeUrl(
                url = url.trim(),
                headers = effectiveHeaders,
                sampleBytes = s.byteProbeMode.sampleBytes,
                enforceIdentityEncoding = s.enforceIdentityEncoding,
                computeFingerprint = true
            )
        }

    /**
     * Probes a newly submitted URL (e.g., from Browser or Share sheet), automatically checks
     * existing downloads for matching mirrors, and either merges, asks user, or creates a new task.
     */
    suspend fun submitUrlWithMirrorCheck(
        url: String,
        headers: Map<String, String> = emptyMap(),
        preferredFileName: String? = null,
        expectedAlgo: HashAlgorithm? = null,
        expectedHex: String? = null,
        skipAutoCrawl: Boolean = false
    ) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return
        val s = settingsRepository.settings.value
        val effectiveHeaders = applyDefaultUserAgent(headers, s)

        // JDownloader 2-style auto-resolution: if a known hoster/release page URL is shared,
        // resolve real direct download links right away instead of saving an HTML page.
        if (!skipAutoCrawl && looksLikePageOrHosterUrl(trimmed)) {
            val grabber = com.mirrorpull.app.core.engine.LinkGrabber(buildHttpClient())
            val res = grabber.grabSingleUrl(trimmed, effectiveHeaders, probeSizes = true)
            if (res.files.size == 1) {
                val f = res.files.first()
                submitUrlWithMirrorCheck(
                    url = f.url,
                    headers = f.headers,
                    preferredFileName = preferredFileName ?: f.fileName,
                    expectedAlgo = expectedAlgo ?: f.expectedAlgo,
                    expectedHex = expectedHex ?: f.expectedHex,
                    skipAutoCrawl = true
                )
                return
            } else if (res.files.size > 1 || res.requiresBrowser) {
                _linkGrabberState.value = LinkGrabberState(
                    isOpen = true,
                    isScanning = false,
                    results = listOf(res),
                    selectedUrls = res.files.map { it.url }.toSet(),
                    statusText = res.note ?: "Found ${res.files.size} downloadable link(s)"
                )
                return
            }
        }

        val matcher = MirrorMatcher(buildHttpClient())
        val probeResult = runCatching {
            matcher.probeUrl(
                url = trimmed,
                headers = effectiveHeaders,
                sampleBytes = s.byteProbeMode.sampleBytes,
                enforceIdentityEncoding = s.enforceIdentityEncoding,
                computeFingerprint = true
            )
        }.getOrElse { err ->
            if (!skipAutoCrawl) {
                runLinkGrabber(trimmed, effectiveHeaders)
                return
            }
            _messages.tryEmit("Failed to probe URL: ${err.message}")
            return
        }

        // If probing returned an HTML webpage instead of a file, automatically crawl it for download links!
        val isHtml = probeResult.mimeType?.lowercase()?.contains("text/html") == true ||
            probeResult.mimeType?.lowercase()?.contains("application/xhtml") == true
        if (!skipAutoCrawl && isHtml) {
            runLinkGrabber(probeResult.finalUrl, effectiveHeaders)
            return
        }

        val finalProbe = if (!preferredFileName.isNullOrBlank()) {
            val clean = HttpHeaderUtils.sanitizeFileName(preferredFileName)
            probeResult.copy(fileName = clean, normalizedFileName = HttpHeaderUtils.normalizeFileName(clean))
        } else probeResult

        // Check existing downloads for mirror matches
        if (s.autoMatchMode != AutoMatchMode.ALWAYS_SEPARATE) {
            val matches = matcher.findMatches(
                candidate = finalProbe,
                existingTasks = _tasks.value,
                ignoreNameDiffOnFingerprint = s.ignoreNameDiffOnFingerprint
            )
            if (matches.isNotEmpty()) {
                val top = matches.first()
                if (s.autoMatchMode == AutoMatchMode.AUTO_MERGE_VERIFIED && top.isSafeToAutoMerge) {
                    mergeProbeAsMirror(top.targetTaskId, finalProbe)
                    _messages.tryEmit("Auto-merged mirror (${finalProbe.host}) into ${top.targetFileName}")
                    return
                }
                _mirrorPrompt.value = PendingMirrorPrompt.MatchFound(
                    probe = finalProbe,
                    matches = matches,
                    expectedAlgo = expectedAlgo,
                    expectedHex = expectedHex
                )
                return
            }
        }

        createNewTaskFromProbe(finalProbe, expectedAlgo, expectedHex)
    }

    private fun looksLikePageOrHosterUrl(url: String): Boolean {
        val lower = url.lowercase()
        return (lower.contains("github.com/") && (lower.contains("/releases") || lower.contains("/blob/"))) ||
            (lower.contains("huggingface.co/") && lower.contains("/blob/")) ||
            lower.contains("dropbox.com/") ||
            lower.contains("drive.google.com/") ||
            lower.contains("pixeldrain.com/u/") ||
            lower.contains("archive.org/details/") ||
            lower.contains("mediafire.com/file/") ||
            (lower.contains("sourceforge.net/projects/") && lower.contains("/files/"))
    }

    fun dismissMirrorPrompt() {
        _mirrorPrompt.value = null
    }

    fun confirmMergePrompt(targetTaskId: Long) {
        val prompt = _mirrorPrompt.value as? PendingMirrorPrompt.MatchFound ?: return
        _mirrorPrompt.value = null
        scope.launch {
            mergeProbeAsMirror(targetTaskId, prompt.probe)
            _messages.tryEmit("Added mirror ${prompt.probe.host} to download pool")
        }
    }

    fun confirmCreateSeparateFromPrompt() {
        val prompt = _mirrorPrompt.value as? PendingMirrorPrompt.MatchFound ?: return
        _mirrorPrompt.value = null
        scope.launch {
            createNewTaskFromProbe(prompt.probe, prompt.expectedAlgo, prompt.expectedHex)
        }
    }

    /**
     * Creates a download task immediately from 1 or more manually pasted URLs.
     * Multiple URLs are probed and added as mirrors into the same download task!
     */
    suspend fun createTaskFromMultipleUrls(
        urls: List<String>,
        customFileName: String? = null,
        expectedAlgo: HashAlgorithm? = null,
        expectedHex: String? = null
    ) {
        val cleanUrls = urls.map { it.trim() }.filter { it.startsWith("http://") || it.startsWith("https://") }.distinct()
        if (cleanUrls.isEmpty()) {
            _messages.tryEmit("Please enter at least one valid HTTP/HTTPS URL")
            return
        }
        val s = settingsRepository.settings.value
        val matcher = MirrorMatcher(buildHttpClient())
        val firstProbe = runCatching {
            matcher.probeUrl(
                url = cleanUrls.first(),
                headers = applyDefaultUserAgent(emptyMap(), s),
                sampleBytes = s.byteProbeMode.sampleBytes,
                enforceIdentityEncoding = s.enforceIdentityEncoding,
                computeFingerprint = true
            )
        }.getOrElse { err ->
            _messages.tryEmit("Failed to probe primary URL: ${err.message}")
            return
        }

        val namedProbe = if (!customFileName.isNullOrBlank()) {
            val clean = HttpHeaderUtils.sanitizeFileName(customFileName)
            firstProbe.copy(fileName = clean, normalizedFileName = HttpHeaderUtils.normalizeFileName(clean))
        } else firstProbe

        val taskId = createNewTaskFromProbe(namedProbe, expectedAlgo, expectedHex, autoStart = false)
        var mergedCount = 1
        var rejectedCount = 0

        for (extraUrl in cleanUrls.drop(1)) {
            val extraProbe = runCatching {
                matcher.probeUrl(
                    url = extraUrl,
                    headers = applyDefaultUserAgent(emptyMap(), s),
                    sampleBytes = s.byteProbeMode.sampleBytes,
                    enforceIdentityEncoding = s.enforceIdentityEncoding,
                    computeFingerprint = true
                )
            }.getOrNull()
            if (extraProbe == null) {
                rejectedCount++
                continue
            }
            val snapshot = _tasks.value.firstOrNull { it.id == taskId } ?: break
            val comparison = matcher.compare(extraProbe, snapshot, s.ignoreNameDiffOnFingerprint)
            if (comparison.sizeMatches && comparison.mimeCompatible && comparison.fingerprintMatches != false && comparison.digestMatches != false) {
                mergeProbeAsMirror(taskId, extraProbe)
                mergedCount++
            } else {
                rejectedCount++
            }
        }

        _messages.tryEmit(
            if (rejectedCount > 0) "Added task with $mergedCount mirrors ($rejectedCount mismatched URL(s) skipped)"
            else "Added ${namedProbe.fileName} with $mergedCount mirror(s)"
        )
        startOrResumeTask(taskId)
    }

    suspend fun addMirrorToTaskByUrl(
        taskId: Long,
        url: String,
        headers: Map<String, String> = emptyMap()
    ): String {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return "Task not found"
        val s = settingsRepository.settings.value
        val matcher = MirrorMatcher(buildHttpClient())
        val probe = runCatching {
            matcher.probeUrl(
                url = url.trim(),
                headers = applyDefaultUserAgent(headers, s),
                sampleBytes = s.byteProbeMode.sampleBytes,
                enforceIdentityEncoding = s.enforceIdentityEncoding,
                computeFingerprint = true
            )
        }.getOrElse { return "Probe failed: ${it.message}" }

        if (task.mirrors.any { it.url == probe.finalUrl || it.url == probe.originalUrl }) {
            return "Mirror already in pool"
        }

        val check = matcher.compare(probe, task, s.ignoreNameDiffOnFingerprint)
        if (!check.sizeMatches || !check.mimeCompatible || check.fingerprintMatches == false || check.digestMatches == false) {
            return "Rejected: ${check.reasons.joinToString("; ")}"
        }

        mergeProbeAsMirror(taskId, probe)
        return "Mirror added (${probe.host}): ${check.reasons.joinToString(", ")}"
    }

    private suspend fun createNewTaskFromProbe(
        probe: UrlProbeResult,
        expectedAlgo: HashAlgorithm?,
        expectedHex: String?,
        autoStart: Boolean = true
    ): Long {
        val s = settingsRepository.settings.value
        val category = HttpHeaderUtils.categorize(probe.fileName, probe.mimeType)
        val mime = probe.mimeType ?: MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(probe.fileName.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

        // Android 10+ (when not using custom SAF folder): write directly into public
        // Downloads/MirrorPull via MediaStore IS_PENDING=1 + ParcelFileDescriptor FileChannel
        // so large downloads need only 1x disk space with ZERO copy at completion.
        val pendingDirect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && s.customDownloadTreeUri.isBlank()) {
            createPendingMediaStoreEntry(probe.fileName, category, mime, s)
        } else null

        val saveFile: File
        val displayFileName: String
        val initialPublicUri: String?
        if (pendingDirect != null) {
            initialPublicUri = pendingDirect.uri.toString()
            displayFileName = pendingDirect.displayName
            // Non-existent sentinel path inside Downloads so legacy File(savePath).exists() returns false
            saveFile = File(
                Environment.getExternalStorageDirectory(),
                pendingDirect.relativePath + displayFileName
            )
            AppLogger.i("Storage", "Created zero-copy MediaStore target: ${pendingDirect.relativePath}$displayFileName (${probe.totalBytes} bytes)")
            val freeCheckDir = Environment.getExternalStorageDirectory()
            if (!hasEnoughStorage(freeCheckDir, probe.totalBytes, s.minFreeSpaceMb)) {
                val avail = runCatching { StatFs(freeCheckDir.absolutePath).availableBytes }.getOrDefault(-1L)
                AppLogger.w("Storage", "Low free space warning for $displayFileName: avail=$avail bytes, need=${probe.totalBytes} + ${s.minFreeSpaceMb} MB")
                _messages.tryEmit("Low storage warning: less than ${s.minFreeSpaceMb} MB buffer available")
            }
        } else {
            saveFile = resolveOutputFile(probe.fileName, category, s)
            displayFileName = saveFile.name
            initialPublicUri = null
            AppLogger.i("Storage", "Using file staging target: ${saveFile.absolutePath} (${probe.totalBytes} bytes)")
            if (!hasEnoughStorage(saveFile.parentFile ?: context.filesDir, probe.totalBytes, s.minFreeSpaceMb)) {
                val avail = runCatching { StatFs((saveFile.parentFile ?: context.filesDir).absolutePath).availableBytes }.getOrDefault(-1L)
                AppLogger.w("Storage", "Low free space warning for $displayFileName: avail=$avail bytes, need=${probe.totalBytes} + ${s.minFreeSpaceMb} MB")
                _messages.tryEmit("Low storage warning: less than ${s.minFreeSpaceMb} MB buffer available")
            }
        }

        val algo = expectedAlgo ?: probe.serverDigestAlgorithm
        val hex = ChecksumVerifier.normalizeHex(expectedHex) ?: probe.serverDigestHex

        val entity = DownloadEntity(
            fileName = displayFileName,
            normalizedFileName = probe.normalizedFileName,
            savePath = saveFile.absolutePath,
            publicUri = initialPublicUri,
            category = category.name,
            mimeType = probe.mimeType,
            totalBytes = probe.totalBytes,
            downloadedBytes = 0L,
            status = DownloadStatus.QUEUED.name,
            expectedChecksumAlgo = algo?.name,
            expectedChecksumHex = hex,
            fingerprintSerialized = probe.fingerprint?.serialize()
        )
        val taskId = downloadDao.insert(entity)

        val mirrorEntity = MirrorEntity(
            taskId = taskId,
            url = probe.finalUrl,
            host = probe.host,
            headersSerialized = HeaderCodec.encode(probe.headers),
            acceptsRanges = probe.acceptsRanges,
            status = MirrorStatus.IDLE.name,
            maxConnections = s.maxConnectionsPerMirror,
            colorIndex = 0,
            fingerprintSerialized = probe.fingerprint?.serialize(),
            etag = probe.etag,
            latencyMs = probe.latencyMs
        )
        val mirrorId = mirrorDao.insert(mirrorEntity)

        val initialChunks = if (probe.totalBytes > 0 && probe.acceptsRanges) {
            MultiMirrorDownloadEngine.createInitialChunks(
                taskId = taskId,
                totalBytes = probe.totalBytes,
                preferredChunkBytes = s.chunkSizeBytes,
                targetParts = minOf(s.maxTotalConnectionsPerFile, s.maxConnectionsPerMirror).coerceAtLeast(1)
            )
        } else emptyList()

        if (initialChunks.isNotEmpty()) {
            chunkDao.insertAll(initialChunks.map { it.toEntity() })
        }

        val snapshot = DownloadTaskSnapshot(
            id = taskId,
            fileName = displayFileName,
            normalizedFileName = probe.normalizedFileName,
            savePath = saveFile.absolutePath,
            publicUri = initialPublicUri,
            category = category,
            mimeType = probe.mimeType,
            totalBytes = probe.totalBytes,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            etaSeconds = null,
            status = DownloadStatus.QUEUED,
            mirrors = listOf(mirrorEntity.copy(id = mirrorId).toModel()),
            chunks = initialChunks,
            expectedChecksumAlgo = algo,
            expectedChecksumHex = hex,
            computedChecksumHex = null,
            verificationStatus = VerificationStatus.NONE,
            fingerprint = probe.fingerprint
        )
        updateTaskList { list -> listOf(snapshot) + list }
        if (autoStart) startOrResumeTask(taskId)
        return taskId
    }

    private suspend fun mergeProbeAsMirror(taskId: Long, probe: UrlProbeResult) {
        val s = settingsRepository.settings.value
        val existingTask = _tasks.value.firstOrNull { it.id == taskId } ?: return
        val nextColor = existingTask.mirrors.size % 8
        val mirrorEntity = MirrorEntity(
            taskId = taskId,
            url = probe.finalUrl,
            host = probe.host,
            headersSerialized = HeaderCodec.encode(probe.headers),
            acceptsRanges = probe.acceptsRanges,
            status = if (probe.acceptsRanges) MirrorStatus.IDLE.name else MirrorStatus.NO_RANGE.name,
            maxConnections = s.maxConnectionsPerMirror,
            colorIndex = nextColor,
            fingerprintSerialized = probe.fingerprint?.serialize(),
            etag = probe.etag,
            latencyMs = probe.latencyMs
        )
        val mirrorId = mirrorDao.insert(mirrorEntity)
        val mirrorModel = mirrorEntity.copy(id = mirrorId).toModel()

        updateTask(taskId) { t ->
            t.copy(mirrors = t.mirrors + mirrorModel)
        }

        // If the task is actively running right now, inject this mirror live!
        runningHandles[taskId]?.addMirrorLive(mirrorModel)
    }

    fun startOrResumeTask(taskId: Long) {
        if (runningHandles.containsKey(taskId)) return
        val s = settingsRepository.settings.value
        if (!constraintsAllowDownload(s)) {
            _messages.tryEmit(constraintBlockReason(s))
            return
        }

        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        if (task.status == DownloadStatus.COMPLETED) return

        val activeCount = runningHandles.size
        if (activeCount >= s.maxConcurrentDownloads) {
            updateTask(taskId) { it.copy(status = DownloadStatus.QUEUED) }
            _messages.tryEmit("Queued (${s.maxConcurrentDownloads} max active downloads)")
            return
        }

        DownloadForegroundService.ensureStarted(context)
        if (s.dualNetworkEnabled && !s.wifiOnly) {
            dualNetworkManager.startBonding()
        }

        scope.launch {
            val engine = MultiMirrorDownloadEngine(
                client = buildHttpClient(),
                settingsProvider = { settingsRepository.settings.value },
                hostLimiter = hostLimiter,
                laneProvider = dualNetworkManager
            )
            updateTask(taskId) { it.copy(status = DownloadStatus.DOWNLOADING, errorMessage = null) }
            val directMediaUri = if (isDirectMediaStoreTask(task)) {
                runCatching { Uri.parse(task.publicUri!!) }.getOrNull()
            } else null
            val storageFactory: (() -> EngineStorage)? = directMediaUri?.let { uri ->
                { MediaStoreEngineStorage(context.contentResolver, uri, task.savePath) }
            }
            AppLogger.i("Download", "Starting task #$taskId '${task.fileName}' (directMediaStore=${directMediaUri != null}, total=${task.totalBytes}, mirrors=${task.mirrors.size})")

            val finalEvent = engine.runDownload(
                taskId = taskId,
                outputFile = File(task.savePath),
                totalBytes = task.totalBytes,
                initialMirrors = task.mirrors,
                initialChunks = task.chunks,
                expectedChecksumAlgo = task.expectedChecksumAlgo,
                expectedChecksumHex = task.expectedChecksumHex,
                storageFactory = storageFactory,
                onRunningHandleReady = { handle -> runningHandles[taskId] = handle },
                onEvent = { event -> handleEngineEvent(taskId, event) }
            )

            runningHandles.remove(taskId)
            lastPersistedChunkCount.remove(taskId)

            if (finalEvent.status == DownloadStatus.COMPLETED) {
                val finalTotal = if (finalEvent.totalBytes > 0L) finalEvent.totalBytes else finalEvent.downloadedBytes
                downloadDao.markCompleted(
                    taskId,
                    DownloadStatus.COMPLETED.name,
                    finalEvent.downloadedBytes,
                    finalTotal,
                    System.currentTimeMillis()
                )
                finalEvent.verification?.let { ver ->
                    downloadDao.updateVerification(taskId, ver.status.name, ver.computedHex)
                }

                val latestTask = _tasks.value.firstOrNull { it.id == taskId } ?: task
                if (directMediaUri != null) {
                    // Instant zero-copy finalization in public Downloads/MirrorPull!
                    runCatching {
                        context.contentResolver.update(
                            directMediaUri,
                            ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                            null,
                            null
                        )
                    }.onSuccess {
                        AppLogger.i("Storage", "Published zero-copy file to Downloads: ${latestTask.fileName}")
                        _messages.tryEmit("Saved to Downloads/MirrorPull/${latestTask.category.folderName}/${latestTask.fileName}")
                    }.onFailure { err ->
                        AppLogger.e("Storage", "Failed to clear IS_PENDING for ${latestTask.fileName}", err)
                    }
                } else {
                    // Legacy app-private staged file or custom SAF folder
                    val exportedUri = exportToPublicDownloadsIfNeeded(latestTask)
                    if (exportedUri != null) {
                        downloadDao.updatePublicUri(taskId, exportedUri.toString())
                        updateTask(taskId) { it.copy(publicUri = exportedUri.toString()) }
                    }
                }

                finalEvent.verification?.let { ver ->
                    if (settingsRepository.settings.value.saveChecksumReceipt && ver.computedHex != null) {
                        saveChecksumReceipt(latestTask, ver)
                    }
                }
                if (settingsRepository.settings.value.notifyOnComplete) {
                    notifyComplete(task.fileName, finalEvent.verification)
                }
            } else if (finalEvent.status == DownloadStatus.FAILED) {
                AppLogger.e("Download", "Task #$taskId failed: ${finalEvent.errorMessage}")
            }

            // Always advance the queue if a slot freed up (even after pause/failure),
            // and stop dual-network cellular bonding immediately when idle to save battery.
            val nextQueued = _tasks.value.firstOrNull { it.status == DownloadStatus.QUEUED }
            if (nextQueued != null && runningHandles.size < settingsRepository.settings.value.maxConcurrentDownloads) {
                startOrResumeTask(nextQueued.id)
            } else if (runningHandles.isEmpty()) {
                dualNetworkManager.stopBonding()
            }
        }
    }

    private suspend fun handleEngineEvent(taskId: Long, event: EngineProgressEvent) {
        updateTask(taskId) { t ->
            t.copy(
                status = event.status,
                downloadedBytes = event.downloadedBytes,
                totalBytes = if (event.totalBytes > 0) event.totalBytes else t.totalBytes,
                speedBytesPerSec = event.speedBytesPerSec,
                etaSeconds = event.etaSeconds,
                mirrors = event.mirrors,
                chunks = event.chunks,
                computedChecksumHex = event.verification?.computedHex ?: t.computedChecksumHex,
                verificationStatus = event.verification?.status ?: t.verificationStatus,
                errorMessage = event.errorMessage,
                completedAt = if (event.status == DownloadStatus.COMPLETED) System.currentTimeMillis() else t.completedAt
            )
        }
        recordSpeedSample(taskId, event.speedBytesPerSec)

        val now = System.currentTimeMillis()
        val last = lastPersistMs[taskId] ?: 0L
        val terminal = event.status == DownloadStatus.COMPLETED ||
            event.status == DownloadStatus.PAUSED ||
            event.status == DownloadStatus.FAILED
        if (terminal || now - last >= 1500L) {
            lastPersistMs[taskId] = now
            database.withTransaction {
                downloadDao.updateProgress(taskId, event.status.name, event.downloadedBytes, event.errorMessage)
                event.mirrors.forEach { m ->
                    mirrorDao.updateState(m.id, m.status.name, m.bytesDownloaded, m.errorCount, m.lastError, m.latencyMs)
                }
                if (event.chunks.isNotEmpty()) {
                    val prevCount = lastPersistedChunkCount[taskId] ?: -1
                    if (event.chunks.size != prevCount || terminal) {
                        chunkDao.deleteForTask(taskId)
                        chunkDao.insertAll(event.chunks.map { it.toEntity() })
                        lastPersistedChunkCount[taskId] = event.chunks.size
                    } else {
                        event.chunks.forEach { c ->
                            chunkDao.updateChunk(taskId, c.index, c.downloadedBytes, c.mirrorId, c.status.name)
                        }
                    }
                }
            }
        }
    }

    /**
     * Repairs a task that was prematurely marked COMPLETED while missing chunks or byte gaps
     * (e.g., 98% downloaded in earlier betas) without re-downloading already completed chunks.
     */
    fun repairAndResumeTask(taskId: Long) {
        if (runningHandles.containsKey(taskId)) return
        scope.launch {
            val entity = downloadDao.getDownloadById(taskId) ?: return@launch
            val currentSnapshot = _tasks.value.firstOrNull { it.id == taskId }
            val localFile = File(entity.savePath)
            val isDirect = currentSnapshot?.let { isDirectMediaStoreTask(it) } == true
            if (!localFile.exists() && !isDirect) {
                val msg = "Cannot resume: source file not found (${entity.savePath})"
                AppLogger.e("Repair", msg)
                _messages.tryEmit(msg)
                return@launch
            }

            val rawChunks = chunkDao.getChunksForTask(taskId).map { it.toModel() }
            var fixedCount = 0
            val updatedChunks = rawChunks.map { c ->
                if (c.downloadedBytes < c.length) {
                    fixedCount++
                    c.copy(status = com.mirrorpull.app.core.model.ChunkStatus.PENDING, mirrorId = null)
                } else {
                    c
                }
            }.toMutableList()

            if (entity.totalBytes > 0L) {
                val gaps = MultiMirrorDownloadEngine.findMissingByteRanges(updatedChunks, entity.totalBytes)
                var nextIdx = (updatedChunks.maxOfOrNull { it.index } ?: -1) + 1
                // Add only gaps that aren't already covered by the incomplete chunks we just reset
                val existingRanges = updatedChunks.filter { it.status == com.mirrorpull.app.core.model.ChunkStatus.PENDING }
                gaps.forEach { gap ->
                    val alreadyQueued = existingRanges.any {
                        val haveStart = it.startByte + it.downloadedBytes
                        gap.first >= haveStart && gap.last <= it.endByte
                    }
                    if (!alreadyQueued) {
                        updatedChunks += ChunkState(
                            taskId = taskId,
                            index = nextIdx++,
                            startByte = gap.first,
                            endByte = gap.last,
                            downloadedBytes = 0L,
                            mirrorId = null,
                            status = com.mirrorpull.app.core.model.ChunkStatus.PENDING
                        )
                        fixedCount++
                    }
                }
            }

            val repairedDone = updatedChunks.sumOf { it.downloadedBytes.coerceAtMost(it.length) }
            if (fixedCount == 0 && entity.totalBytes > 0L && repairedDone >= entity.totalBytes) {
                val msg = "All chunks already report 100% downloaded ($repairedDone / ${entity.totalBytes} bytes)"
                AppLogger.i("Repair", "Task #$taskId: $msg")
                _messages.tryEmit(msg)
                return@launch
            }

            val missingBytes = if (entity.totalBytes > 0L) (entity.totalBytes - repairedDone).coerceAtLeast(0L) else 0L
            val mirrors = mirrorDao.getMirrorsForTask(taskId).map { it.toModel() }.map { m ->
                if (m.status == MirrorStatus.FAILED) m.copy(status = MirrorStatus.IDLE, errorCount = 0) else m
            }

            database.withTransaction {
                chunkDao.deleteForTask(taskId)
                chunkDao.insertAll(updatedChunks.map { it.toEntity() })
                mirrors.forEach { m ->
                    mirrorDao.updateState(m.id, m.status.name, m.bytesDownloaded, m.errorCount, m.lastError, m.latencyMs)
                }
                downloadDao.update(
                    entity.copy(
                        status = DownloadStatus.QUEUED.name,
                        downloadedBytes = repairedDone,
                        completedAt = null,
                        verificationStatus = VerificationStatus.NONE.name,
                        computedChecksumHex = null,
                        errorMessage = null
                    )
                )
            }

            updateTask(taskId) { t ->
                t.copy(
                    status = DownloadStatus.QUEUED,
                    downloadedBytes = repairedDone,
                    speedBytesPerSec = 0L,
                    etaSeconds = null,
                    chunks = updatedChunks,
                    mirrors = mirrors,
                    completedAt = null,
                    verificationStatus = VerificationStatus.NONE,
                    computedChecksumHex = null,
                    errorMessage = null
                )
            }

            AppLogger.i(
                "Repair",
                "Task #$taskId '${entity.fileName}': queued $fixedCount missing/incomplete chunk(s) (~$missingBytes bytes remaining out of ${entity.totalBytes})"
            )
            _messages.tryEmit("Resuming $fixedCount missing chunk(s) (~${com.mirrorpull.app.ui.components.Formatters.bytes(missingBytes)} remaining)")
            startOrResumeTask(taskId)
        }
    }

    fun pauseTask(taskId: Long) {
        runningHandles[taskId]?.pauseOrCancel()
        updateTask(taskId) { it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = null) }
        scope.launch { downloadDao.updateProgress(taskId, DownloadStatus.PAUSED.name, _tasks.value.firstOrNull { it.id == taskId }?.downloadedBytes ?: 0L, null) }
    }

    fun stopAndKeepTask(taskId: Long) {
        runningHandles[taskId]?.stopAndKeep()
    }

    fun pauseAll() {
        runningHandles.keys.toList().forEach { pauseTask(it) }
    }

    fun resumeAll() {
        _tasks.value.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
            .forEach { startOrResumeTask(it.id) }
    }

    /**
     * Removes a task immediately from the UI list and queues an undoable deletion.
     * Actual DB & optional file deletion commits when the Undo Snackbar expires or is replaced.
     */
    fun removeTask(taskId: Long, deleteFile: Boolean = false) {
        commitPendingDelete()
        runningHandles[taskId]?.pauseOrCancel()
        runningHandles.remove(taskId)
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        updateTaskList { it.filterNot { item -> item.id == taskId } }
        _pendingUndoDelete.value = PendingUndoDelete(snapshot = task, deleteFile = deleteFile)
    }

    fun undoLastDelete() {
        val pending = _pendingUndoDelete.value ?: return
        _pendingUndoDelete.value = null
        val restored = when (pending.snapshot.status) {
            DownloadStatus.DOWNLOADING, DownloadStatus.PROBING, DownloadStatus.VERIFYING ->
                pending.snapshot.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = null)
            else -> pending.snapshot
        }
        updateTaskList { list -> (listOf(restored) + list).sortedByDescending { it.createdAt } }
    }

    fun commitPendingDelete() {
        val pending = _pendingUndoDelete.value ?: return
        _pendingUndoDelete.value = null
        val task = pending.snapshot
        scope.launch {
            downloadDao.deleteById(task.id)
            if (pending.deleteFile) {
                task.publicUri?.let { raw ->
                    runCatching {
                        val uri = Uri.parse(raw)
                        val doc = DocumentFile.fromSingleUri(context, uri)
                        if (doc?.exists() == true && doc.delete()) return@runCatching
                        context.contentResolver.delete(uri, null, null)
                    }
                }
                runCatching { File(task.savePath).delete() }
            }
        }
    }

    fun setManualHostLimit(host: String, maxConnections: Int) {
        hostLimiter.setManualRule(host, maxConnections)
    }

    fun removeHostLimit(host: String) {
        hostLimiter.removeRule(host)
    }

    fun pauseMirror(taskId: Long, mirrorId: Long) {
        scope.launch {
            runningHandles[taskId]?.pauseMirror(mirrorId)
            updateTask(taskId) { t ->
                t.copy(
                    mirrors = t.mirrors.map { m ->
                        if (m.id == mirrorId) m.copy(status = MirrorStatus.PAUSED, speedBytesPerSec = 0L) else m
                    }
                )
            }
            val m = _tasks.value.firstOrNull { it.id == taskId }?.mirrors?.firstOrNull { it.id == mirrorId }
            if (m != null) {
                mirrorDao.updateState(mirrorId, MirrorStatus.PAUSED.name, m.bytesDownloaded, m.errorCount, m.lastError, m.latencyMs)
            }
        }
    }

    fun resumeMirror(taskId: Long, mirrorId: Long) {
        scope.launch {
            updateTask(taskId) { t ->
                t.copy(
                    mirrors = t.mirrors.map { m ->
                        if (m.id == mirrorId) m.copy(status = MirrorStatus.IDLE, errorCount = 0, lastError = null) else m
                    }
                )
            }
            val m = _tasks.value.firstOrNull { it.id == taskId }?.mirrors?.firstOrNull { it.id == mirrorId }
            if (m != null) {
                mirrorDao.updateState(mirrorId, MirrorStatus.IDLE.name, m.bytesDownloaded, 0, null, m.latencyMs)
            }
            runningHandles[taskId]?.resumeMirror(mirrorId)
        }
    }

    fun removeMirror(taskId: Long, mirrorId: Long) {
        scope.launch {
            runningHandles[taskId]?.pauseMirror(mirrorId)
            mirrorDao.deleteById(mirrorId)
            updateTask(taskId) { t -> t.copy(mirrors = t.mirrors.filterNot { it.id == mirrorId }) }
        }
    }

    fun requestMirrorRefresh(taskId: Long, mirror: MirrorSource) {
        _refreshRequest.value = RefreshMirrorRequest(taskId, mirror.id, mirror.host, mirror.url)
    }

    fun cancelMirrorRefresh() {
        _refreshRequest.value = null
    }

    fun completeMirrorRefresh(newUrl: String, headers: Map<String, String>) {
        val req = _refreshRequest.value ?: return
        _refreshRequest.value = null
        scope.launch {
            val host = runCatching { URI(newUrl).host ?: req.host }.getOrDefault(req.host)
            val fullHeaders = applyDefaultUserAgent(headers, settingsRepository.settings.value)
            mirrorDao.refreshMirror(req.mirrorId, newUrl, host, HeaderCodec.encode(fullHeaders), MirrorStatus.IDLE.name)
            updateTask(req.taskId) { t ->
                t.copy(
                    mirrors = t.mirrors.map { m ->
                        if (m.id == req.mirrorId) m.copy(
                            url = newUrl,
                            host = host,
                            headers = fullHeaders,
                            status = MirrorStatus.IDLE,
                            errorCount = 0,
                            lastError = null
                        ) else m
                    }
                )
            }
            val handle = runningHandles[req.taskId]
            if (handle != null) {
                handle.refreshMirrorLive(req.mirrorId, newUrl, host, fullHeaders)
            } else {
                startOrResumeTask(req.taskId)
            }
            _messages.tryEmit("Refreshed expired mirror ($host)")
        }
    }

    suspend fun verifyTaskNow(taskId: Long, algo: HashAlgorithm, expectedHex: String?) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        val file = File(task.savePath)
        val hasLocal = file.exists()
        val pubUri = task.publicUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (!hasLocal && pubUri == null) {
            _messages.tryEmit("File not found on disk")
            return
        }
        val cleanExpected = ChecksumVerifier.normalizeHex(expectedHex)
        downloadDao.updateExpectedChecksum(taskId, algo.name, cleanExpected)
        updateTask(taskId) {
            it.copy(
                expectedChecksumAlgo = algo,
                expectedChecksumHex = cleanExpected,
                verificationStatus = VerificationStatus.VERIFYING
            )
        }
        val result = if (hasLocal) {
            ChecksumVerifier.verifyFile(file, algo, cleanExpected)
        } else {
            val stream = runCatching { context.contentResolver.openInputStream(pubUri!!) }.getOrNull()
            if (stream == null) {
                VerificationResult(VerificationStatus.ERROR, algo, expectedHex = cleanExpected, message = "Unable to open exported file")
            } else {
                ChecksumVerifier.verifyStream(stream, task.totalBytes, algo, cleanExpected)
            }
        }
        downloadDao.updateVerification(taskId, result.status.name, result.computedHex)
        updateTask(taskId) {
            it.copy(
                computedChecksumHex = result.computedHex,
                verificationStatus = result.status
            )
        }
        _messages.tryEmit(result.message ?: "Verification finished")
    }

    suspend fun fetchChecksumFromSidecar(taskId: Long, sidecarUrl: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(sidecarUrl.trim()).get().build()
                buildHttpClient().newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
            }.onSuccess { text ->
                val parsed = ChecksumVerifier.parseSidecarContent(text, task.fileName)
                if (parsed == null) {
                    _messages.tryEmit("Could not parse checksum from sidecar file")
                } else {
                    verifyTaskNow(taskId, parsed.algorithm, parsed.hex)
                }
            }.onFailure { err ->
                _messages.tryEmit("Failed to fetch sidecar checksum: ${err.message}")
            }
        }
    }

    fun exportMetalink(task: DownloadTaskSnapshot): File? {
        return runCatching {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val outFile = File(exportDir, "${task.fileName}.meta4")
            outFile.writeText(MetalinkCodec.export(task))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/metalink4+xml"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Export Metalink").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            outFile
        }.onFailure {
            _messages.tryEmit("Export failed: ${it.message}")
        }.getOrNull()
    }

    fun importMetalinkXml(xml: String) {
        scope.launch {
            val files = MetalinkCodec.import(xml)
            if (files.isEmpty()) {
                _messages.tryEmit("No valid <file> entries found in Metalink XML")
                return@launch
            }
            files.forEach { file ->
                createTaskFromMultipleUrls(
                    urls = file.urls,
                    customFileName = file.fileName,
                    expectedAlgo = file.hashAlgorithm,
                    expectedHex = file.hashHex
                )
            }
        }
    }

    fun openCompletedFile(task: DownloadTaskSnapshot) {
        runCatching {
            val file = File(task.savePath)
            val pubUri = task.publicUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            val uri = when {
                pubUri != null -> pubUri
                file.exists() -> FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                else -> {
                    _messages.tryEmit("File no longer exists on disk")
                    return
                }
            }
            val mime = task.mimeType ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(task.fileName.substringAfterLast('.', "").lowercase()) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            _messages.tryEmit("No app found to open this file type")
        }
    }

    fun shareCompletedFile(task: DownloadTaskSnapshot) {
        runCatching {
            val file = File(task.savePath)
            val pubUri = task.publicUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            val uri = when {
                pubUri != null -> pubUri
                file.exists() -> FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                else -> {
                    _messages.tryEmit("File no longer exists on disk")
                    return
                }
            }
            val mime = task.mimeType ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(task.fileName.substringAfterLast('.', "").lowercase()) ?: "*/*"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share ${task.fileName}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            _messages.tryEmit("Unable to share file: ${it.message}")
        }
    }

    private val _lanShareUrl = MutableStateFlow<String?>(null)
    val lanShareUrl: StateFlow<String?> = _lanShareUrl.asStateFlow()

    private val _lanTransferEvents = MutableStateFlow<List<com.mirrorpull.app.core.transfer.TransferLogEvent>>(emptyList())
    val lanTransferEvents: StateFlow<List<com.mirrorpull.app.core.transfer.TransferLogEvent>> = _lanTransferEvents.asStateFlow()

    private var lanServer: com.mirrorpull.app.core.transfer.LanTransferServer? = null
    @Volatile private var lanSharedTaskIds: Set<Long>? = null

    fun startLanShare(onlyTaskIds: Set<Long>? = null): String {
        lanSharedTaskIds = onlyTaskIds
        lanServer?.takeIf { it.isRunning }?.let {
            val url = it.serverUrl()
            _lanShareUrl.value = url
            return url
        }
        val uploadTmp = File(context.cacheDir, "lan_uploads").apply { mkdirs() }
        val server = com.mirrorpull.app.core.transfer.LanTransferServer(
            sharedFilesProvider = {
                val filterIds = lanSharedTaskIds
                _tasks.value
                    .filter { t ->
                        t.status == DownloadStatus.COMPLETED && (filterIds == null || t.id in filterIds)
                    }
                    .mapNotNull { t ->
                        val local = File(t.savePath)
                        val pubUri = t.publicUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
                        if (!local.exists() && pubUri == null) return@mapNotNull null
                        val mime = t.mimeType ?: MimeTypeMap.getSingleton()
                            .getMimeTypeFromExtension(t.fileName.substringAfterLast('.', "").lowercase())
                            ?: "application/octet-stream"
                        com.mirrorpull.app.core.transfer.SharedFileItem(
                            id = t.id.toString(),
                            fileName = t.fileName,
                            sizeBytes = if (local.exists()) local.length() else t.totalBytes.coerceAtLeast(0L),
                            mimeType = mime,
                            openStream = {
                                if (pubUri != null) {
                                    runCatching { context.contentResolver.openInputStream(pubUri) }.getOrNull()
                                } else {
                                    runCatching { local.inputStream() }.getOrNull()
                                }
                            }
                        )
                    }
            },
            uploadTempDir = uploadTmp,
            onFileUploaded = { fileName, tempFile, bytes ->
                scope.launch { importUploadedFile(fileName, tempFile, bytes) }
            },
            onTransferEvent = { ev ->
                _lanTransferEvents.value = (listOf(ev) + _lanTransferEvents.value).take(30)
            }
        )
        val url = server.start()
        lanServer = server
        _lanShareUrl.value = url
        AppLogger.i("WifiServer", "Started at $url (filter=${onlyTaskIds?.size ?: "all"})")
        return url
    }

    fun stopLanShare() {
        lanServer?.stop()
        lanServer = null
        lanSharedTaskIds = null
        _lanShareUrl.value = null
        AppLogger.i("WifiServer", "Stopped")
    }

    private suspend fun importUploadedFile(fileName: String, tempFile: File, bytes: Long) {
        withContext(Dispatchers.IO) {
            val clean = HttpHeaderUtils.sanitizeFileName(fileName)
            val category = HttpHeaderUtils.categorize(clean, null)
            val mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(clean.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val dest = resolveOutputFile(clean, category, settingsRepository.settings.value)
            runCatching {
                tempFile.copyTo(dest, overwrite = true)
                tempFile.delete()
            }
            val now = System.currentTimeMillis()
            val taskId = downloadDao.insert(
                DownloadEntity(
                    fileName = dest.name,
                    normalizedFileName = HttpHeaderUtils.normalizeFileName(dest.name),
                    savePath = dest.absolutePath,
                    publicUri = null,
                    category = category.name,
                    mimeType = mime,
                    totalBytes = bytes,
                    downloadedBytes = bytes,
                    status = DownloadStatus.COMPLETED.name,
                    expectedChecksumAlgo = null,
                    expectedChecksumHex = null,
                    computedChecksumHex = null,
                    verificationStatus = VerificationStatus.NONE.name,
                    fingerprintSerialized = null,
                    errorMessage = null,
                    createdAt = now,
                    completedAt = now
                )
            )
            val snapshot = DownloadTaskSnapshot(
                id = taskId,
                fileName = dest.name,
                normalizedFileName = HttpHeaderUtils.normalizeFileName(dest.name),
                savePath = dest.absolutePath,
                category = category,
                mimeType = mime,
                totalBytes = bytes,
                downloadedBytes = bytes,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                status = DownloadStatus.COMPLETED,
                mirrors = emptyList(),
                chunks = emptyList(),
                expectedChecksumAlgo = null,
                expectedChecksumHex = null,
                computedChecksumHex = null,
                verificationStatus = VerificationStatus.NONE,
                fingerprint = null,
                createdAt = now,
                completedAt = now
            )
            val exported = exportToPublicDownloadsIfNeeded(snapshot)
            val finalSnap = if (exported != null) {
                downloadDao.updatePublicUri(taskId, exported.toString())
                snapshot.copy(publicUri = exported.toString())
            } else snapshot
            updateTaskList { list -> listOf(finalSnap) + list }
            _messages.tryEmit("Received via Wi-Fi: ${dest.name}")
        }
    }

    suspend fun addBookmark(title: String, url: String) {
        browserDao.insertBookmark(BrowserBookmarkEntity(title = title.ifBlank { url }, url = url))
    }

    suspend fun deleteBookmark(id: Long) {
        browserDao.deleteBookmark(id)
    }

    suspend fun addHistory(title: String, url: String) {
        if (url.isBlank() || url == "about:blank") return
        browserDao.insertHistory(BrowserHistoryEntity(title = title.ifBlank { url }, url = url))
    }

    suspend fun clearHistory() {
        browserDao.clearHistory()
    }

    private fun resolveOutputFile(fileName: String, category: FileCategory, settings: AppSettings): File {
        val base = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MirrorPull")
        } else {
            // Android 10+ downloads in app-private staging dir for fast concurrent FileChannel writes,
            // then exports atomically into public Downloads/MirrorPull via MediaStore upon completion.
            val ext = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "downloads")
            File(ext, "MirrorPull")
        }
        val dir = if (settings.autoCategorize) File(base, category.folderName) else base
        dir.mkdirs()
        var target = File(dir, fileName)
        if (target.exists()) {
            val dot = fileName.lastIndexOf('.')
            val stem = if (dot > 0) fileName.substring(0, dot) else fileName
            val ext = if (dot > 0) fileName.substring(dot) else ""
            var i = 1
            while (target.exists()) {
                target = File(dir, "$stem ($i)$ext")
                i++
            }
        }
        return target
    }

    private data class PendingMediaStoreTarget(
        val uri: Uri,
        val displayName: String,
        val relativePath: String
    )

    private fun isDirectMediaStoreTask(task: DownloadTaskSnapshot): Boolean {
        val pub = task.publicUri ?: return false
        if (!pub.startsWith("content://media/")) return false
        val appExt = context.getExternalFilesDir(null)?.absolutePath
        val inAppDir = (appExt != null && task.savePath.startsWith(appExt)) ||
            task.savePath.startsWith(context.filesDir.absolutePath)
        return !inAppDir
    }

    private fun createPendingMediaStoreEntry(
        fileName: String,
        category: FileCategory,
        mime: String,
        settings: AppSettings
    ): PendingMediaStoreTarget? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val relativePath = if (settings.autoCategorize) {
            "${Environment.DIRECTORY_DOWNLOADS}/MirrorPull/${category.folderName}/"
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/MirrorPull/"
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return runCatching {
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
            // Verify the FD actually opens in rw mode on this device before committing
            val probePfd = resolver.openFileDescriptor(uri, "rw")
            if (probePfd == null) {
                runCatching { resolver.delete(uri, null, null) }
                AppLogger.w("Storage", "MediaStore openFileDescriptor('rw') returned null; falling back to staging")
                return@runCatching null
            }
            probePfd.close()
            val actualName = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: fileName
            PendingMediaStoreTarget(uri = uri, displayName = actualName, relativePath = relativePath)
        }.onFailure { err ->
            AppLogger.w("Storage", "Direct MediaStore entry unavailable (${err.message}); falling back to staging")
        }.getOrNull()
    }

    private class MediaStoreEngineStorage(
        private val resolver: android.content.ContentResolver,
        private val uri: Uri,
        private val displayPath: String
    ) : EngineStorage {
        private var pfd: ParcelFileDescriptor? = null
        private var fos: FileOutputStream? = null
        private var ch: FileChannel? = null

        private fun ensureOpen(): FileChannel {
            ch?.let { return it }
            val opened = resolver.openFileDescriptor(uri, "rw")
                ?: error("Unable to open MediaStore file descriptor for $uri")
            val stream = FileOutputStream(opened.fileDescriptor)
            pfd = opened
            fos = stream
            return stream.channel.also { ch = it }
        }

        override val channel: FileChannel get() = ensureOpen()

        override fun currentLength(): Long = runCatching {
            ensureOpen()
            val fd = pfd?.fileDescriptor ?: return@runCatching 0L
            Os.fstat(fd).st_size
        }.getOrDefault(0L)

        override fun setLength(bytes: Long) {
            ensureOpen()
            val fd = pfd?.fileDescriptor ?: return
            Os.ftruncate(fd, bytes)
        }

        override fun openReadStream(): InputStream =
            resolver.openInputStream(uri) ?: error("Unable to open MediaStore input stream for $uri")

        override fun openWriteStream(): OutputStream =
            resolver.openOutputStream(uri, "w") ?: error("Unable to open MediaStore output stream for $uri")

        override fun description(): String = displayPath

        override fun close() {
            runCatching { ch?.close() }
            runCatching { fos?.close() }
            runCatching { pfd?.close() }
            ch = null
            fos = null
            pfd = null
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
        exportJob = null
        _exportProgress.value = null
        AppLogger.i("Storage", "Export cancelled by user")
    }

    fun exportTaskToExternalDrive(taskId: Long, treeUri: Uri) {
        if (exportJob?.isActive == true) {
            _messages.tryEmit("Another export is already in progress")
            return
        }
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        exportJob = scope.launch {
            val localFile = File(task.savePath)
            val isStagedLocal = localFile.exists() && !isDirectMediaStoreTask(task)
            val sourceUri = task.publicUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            if (!isStagedLocal && sourceUri == null) {
                val msg = "Cannot export: source file not found"
                AppLogger.e("Storage", msg)
                _messages.tryEmit(msg)
                return@launch
            }

            val totalSize = if (isStagedLocal) localFile.length() else task.totalBytes.coerceAtLeast(0L)
            val mime = task.mimeType ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(task.fileName.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"

            val settings = settingsRepository.settings.value
            val root = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
            if (root == null || !root.canWrite()) {
                val msg = "Selected folder is not writable — please pick a folder on the external drive"
                AppLogger.e("Storage", "External export failed: $msg ($treeUri)")
                _messages.tryEmit(msg)
                return@launch
            }

            val targetDir = if (settings.autoCategorize) {
                root.findFile(task.category.folderName) ?: root.createDirectory(task.category.folderName) ?: root
            } else root
            var displayName = task.fileName
            if (targetDir.findFile(displayName) != null) {
                val dot = task.fileName.lastIndexOf('.')
                val stem = if (dot > 0) task.fileName.substring(0, dot) else task.fileName
                val ext = if (dot > 0) task.fileName.substring(dot) else ""
                var i = 1
                while (targetDir.findFile("$stem ($i)$ext") != null) i++
                displayName = "$stem ($i)$ext"
            }

            val destLabel = root.name ?: "External Drive"
            val doc = runCatching { targetDir.createFile(mime, displayName) }.getOrNull()
            if (doc == null) {
                val msg = "Could not create '$displayName' on $destLabel"
                AppLogger.e("Storage", msg)
                _messages.tryEmit(msg)
                return@launch
            }

            AppLogger.i("Storage", "Exporting '${task.fileName}' ($totalSize bytes) to '$destLabel/$displayName' (move=$isStagedLocal)")
            _exportProgress.value = ExportProgress(
                taskId = taskId,
                fileName = task.fileName,
                copiedBytes = 0L,
                totalBytes = totalSize,
                speedBps = 0L,
                destinationLabel = destLabel
            )

            var copiedBytes = 0L
            var lastTickMs = System.currentTimeMillis()
            var lastTickBytes = 0L
            try {
                val out = context.contentResolver.openOutputStream(doc.uri)
                    ?: error("Unable to open output stream on $destLabel")
                val input = if (isStagedLocal) {
                    localFile.inputStream()
                } else {
                    context.contentResolver.openInputStream(sourceUri!!)
                        ?: error("Unable to open source file stream")
                }

                out.use { output ->
                    input.use { src ->
                        val buf = ByteArray(512 * 1024)
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().let { ctx ->
                                if (!ctx[kotlinx.coroutines.Job]!!.isActive) {
                                    throw kotlinx.coroutines.CancellationException("Export cancelled")
                                }
                            }
                            val read = src.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            copiedBytes += read

                            val now = System.currentTimeMillis()
                            if (now - lastTickMs >= 350L) {
                                val dt = ((now - lastTickMs).coerceAtLeast(1L)) / 1000.0
                                val speed = ((copiedBytes - lastTickBytes) / dt).toLong().coerceAtLeast(0L)
                                lastTickMs = now
                                lastTickBytes = copiedBytes
                                _exportProgress.value = ExportProgress(
                                    taskId = taskId,
                                    fileName = task.fileName,
                                    copiedBytes = copiedBytes,
                                    totalBytes = totalSize,
                                    speedBps = speed,
                                    destinationLabel = destLabel
                                )
                            }
                        }
                        output.flush()
                    }
                }

                if (totalSize > 0L && copiedBytes != totalSize) {
                    error("Incomplete export: $copiedBytes / $totalSize bytes")
                }

                if (isStagedLocal) {
                    runCatching { localFile.delete() }
                    downloadDao.updatePublicUri(taskId, doc.uri.toString())
                    updateTask(taskId) { it.copy(publicUri = doc.uri.toString()) }
                    AppLogger.i("Storage", "Moved '${task.fileName}' to '$destLabel/$displayName' ($copiedBytes bytes) and freed internal staging copy")
                    _messages.tryEmit("Moved to $destLabel/$displayName — internal space freed!")
                } else {
                    AppLogger.i("Storage", "Copied '${task.fileName}' to '$destLabel/$displayName' ($copiedBytes bytes)")
                    _messages.tryEmit("Copied to $destLabel/$displayName")
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                runCatching { doc.delete() }
                AppLogger.i("Storage", "Export of '${task.fileName}' cancelled; partial file removed, source intact")
                _messages.tryEmit("Export cancelled — original file kept intact")
            } catch (e: Exception) {
                runCatching { doc.delete() }
                val extraHint = if (totalSize >= 4L * 1024L * 1024L * 1024L && copiedBytes in (3900L * 1024 * 1024)..(4300L * 1024 * 1024)) {
                    " (FAT32 drives cannot store files over 4 GB — use exFAT/NTFS)"
                } else ""
                val msg = "Export to $destLabel failed: ${e.message}$extraHint"
                AppLogger.e("Storage", msg, e)
                _messages.tryEmit(msg)
            } finally {
                _exportProgress.value = null
                exportJob = null
            }
        }
    }

    fun exportTaskToDownloads(taskId: Long) {
        if (exportJob?.isActive == true) {
            _messages.tryEmit("Another export is already in progress")
            return
        }
        exportJob = scope.launch {
            try {
                val task = _tasks.value.firstOrNull { it.id == taskId } ?: return@launch
                if (task.publicUri != null) {
                    _messages.tryEmit("Already exported to Downloads")
                    return@launch
                }
                val exportedUri = exportToPublicDownloadsIfNeeded(task)
                if (exportedUri != null) {
                    downloadDao.updatePublicUri(taskId, exportedUri.toString())
                    updateTask(taskId) { it.copy(publicUri = exportedUri.toString()) }
                }
            } finally {
                _exportProgress.value = null
                exportJob = null
            }
        }
    }

    private suspend fun exportToPublicDownloadsIfNeeded(task: DownloadTaskSnapshot): Uri? {
        val source = File(task.savePath)
        if (!source.exists()) {
            AppLogger.w("Storage", "Export skipped: source does not exist (${task.savePath})")
            return null
        }

        return withContext(Dispatchers.IO) {
            val settings = settingsRepository.settings.value
            val mime = task.mimeType ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(source.extension.lowercase()) ?: "application/octet-stream"

            // 1. Custom SAF folder (SD card / USB drive) if configured by user
            if (settings.customDownloadTreeUri.isNotBlank()) {
                val safUri = exportToSafTree(source, task.category, mime, settings)
                if (safUri != null) return@withContext safUri
            }

            // 2. Android 10+ public Downloads/MirrorPull via MediaStore (legacy staged files only)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null

            val sourceSize = source.length()
            val extDir = Environment.getExternalStorageDirectory()
            val availBytes = runCatching { StatFs(extDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            val neededBytes = sourceSize + 64L * 1024L * 1024L
            if (availBytes < neededBytes) {
                val needGb = String.format(java.util.Locale.US, "%.1f GB", sourceSize / (1024.0 * 1024.0 * 1024.0))
                val availGb = String.format(java.util.Locale.US, "%.1f GB", availBytes / (1024.0 * 1024.0 * 1024.0))
                val msg = "Not enough free space to copy ${source.name} to Downloads (need ~$needGb free for copy, have $availGb). File is safe in app storage — use Export to External Drive, Wi-Fi Transfer, Share, or free space."
                AppLogger.e("Storage", msg)
                _messages.tryEmit(msg)
                return@withContext null
            }

            val relativePath = if (settings.autoCategorize) {
                "${Environment.DIRECTORY_DOWNLOADS}/MirrorPull/${task.category.folderName}/"
            } else {
                "${Environment.DIRECTORY_DOWNLOADS}/MirrorPull/"
            }

            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, source.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
            _exportProgress.value = ExportProgress(
                taskId = task.id,
                fileName = task.fileName,
                copiedBytes = 0L,
                totalBytes = sourceSize,
                speedBps = 0L,
                destinationLabel = "Downloads"
            )
            var lastTickMs = System.currentTimeMillis()
            var lastTickBytes = 0L
            try {
                var copiedBytes = 0L
                val outStream = resolver.openOutputStream(uri) ?: error("Unable to open MediaStore output stream")
                outStream.use { out ->
                    source.inputStream().use { input ->
                        val buffer = ByteArray(512 * 1024)
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().let { ctx ->
                                if (!ctx[kotlinx.coroutines.Job]!!.isActive) {
                                    throw kotlinx.coroutines.CancellationException("Export cancelled")
                                }
                            }
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            copiedBytes += read
                            val now = System.currentTimeMillis()
                            if (now - lastTickMs >= 350L) {
                                val dt = ((now - lastTickMs).coerceAtLeast(1L)) / 1000.0
                                val speed = ((copiedBytes - lastTickBytes) / dt).toLong().coerceAtLeast(0L)
                                lastTickMs = now
                                lastTickBytes = copiedBytes
                                _exportProgress.value = ExportProgress(
                                    taskId = task.id,
                                    fileName = task.fileName,
                                    copiedBytes = copiedBytes,
                                    totalBytes = sourceSize,
                                    speedBps = speed,
                                    destinationLabel = "Downloads"
                                )
                            }
                        }
                    }
                }
                if (copiedBytes != sourceSize) {
                    error("Incomplete export: $copiedBytes / $sourceSize bytes")
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                runCatching { source.delete() }
                AppLogger.i("Storage", "Exported legacy staged file to $relativePath${source.name} ($copiedBytes bytes)")
                _messages.tryEmit("Saved to $relativePath${source.name}")
                uri
            } catch (_: kotlinx.coroutines.CancellationException) {
                runCatching { resolver.delete(uri, null, null) }
                _messages.tryEmit("Export cancelled — original file kept intact")
                null
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                AppLogger.e("Storage", "Export to Downloads failed for ${source.name}", e)
                _messages.tryEmit("Export to Downloads failed: ${e.message}")
                null
            } finally {
                _exportProgress.value = null
            }
        }
    }

    private fun exportToSafTree(
        source: File,
        category: FileCategory,
        mime: String,
        settings: AppSettings
    ): Uri? = runCatching {
        val rootUri = Uri.parse(settings.customDownloadTreeUri)
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return@runCatching null
        val targetDir = if (settings.autoCategorize) {
            root.findFile(category.folderName) ?: root.createDirectory(category.folderName) ?: root
        } else root
        var displayName = source.name
        if (targetDir.findFile(displayName) != null) {
            val dot = source.name.lastIndexOf('.')
            val stem = if (dot > 0) source.name.substring(0, dot) else source.name
            val ext = if (dot > 0) source.name.substring(dot) else ""
            var i = 1
            while (targetDir.findFile("$stem ($i)$ext") != null) i++
            displayName = "$stem ($i)$ext"
        }
        val doc = targetDir.createFile(mime, displayName) ?: return@runCatching null
        var copied = 0L
        val out = context.contentResolver.openOutputStream(doc.uri) ?: return@runCatching null
        out.use { output ->
            source.inputStream().use { input ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    output.write(buf, 0, r)
                    copied += r
                }
            }
        }
        if (copied != source.length()) {
            doc.delete()
            return@runCatching null
        }
        runCatching { source.delete() }
        _messages.tryEmit("Saved to custom folder: $displayName")
        doc.uri
    }.onFailure {
        _messages.tryEmit("Custom folder export failed (${it.message}); falling back to Downloads")
    }.getOrNull()

    private fun hasEnoughStorage(dir: File, expectedBytes: Long, minBufferMb: Int): Boolean {
        return runCatching {
            val stat = StatFs(dir.absolutePath)
            val available = stat.availableBytes
            val required = (if (expectedBytes > 0) expectedBytes else 0L) + minBufferMb.toLong() * 1024L * 1024L
            available >= required
        }.getOrDefault(true)
    }

    private fun saveChecksumReceipt(task: DownloadTaskSnapshot, result: VerificationResult) {
        val hex = result.computedHex ?: return
        val ext = result.algorithm.name.lowercase()
        val receiptName = "${task.fileName}.$ext"
        val content = "$hex  ${task.fileName}\n"
        val settings = settingsRepository.settings.value

        if (settings.customDownloadTreeUri.isNotBlank()) {
            val wroteSaf = runCatching {
                val root = DocumentFile.fromTreeUri(context, Uri.parse(settings.customDownloadTreeUri)) ?: return@runCatching false
                val targetDir = if (settings.autoCategorize) {
                    root.findFile(task.category.folderName) ?: root.createDirectory(task.category.folderName) ?: root
                } else root
                targetDir.findFile(receiptName)?.delete()
                val doc = targetDir.createFile("text/plain", receiptName) ?: return@runCatching false
                context.contentResolver.openOutputStream(doc.uri)?.use { it.write(content.toByteArray()) } ?: return@runCatching false
                true
            }.getOrDefault(false)
            if (wroteSaf) return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val relativePath = if (settings.autoCategorize) {
                    "${Environment.DIRECTORY_DOWNLOADS}/MirrorPull/${task.category.folderName}/"
                } else {
                    "${Environment.DIRECTORY_DOWNLOADS}/MirrorPull/"
                }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, receiptName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching
                resolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
        } else {
            val file = File(task.savePath)
            runCatching {
                File("${file.absolutePath}.$ext").writeText(content)
            }
        }
    }

    private fun notifyComplete(fileName: String, ver: VerificationResult?) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val subtitle = when (ver?.status) {
            VerificationStatus.VERIFIED -> "Completed • ${ver.algorithm.displayName} verified"
            VerificationStatus.MISMATCH -> "Checksum mismatch detected!"
            else -> "Download completed"
        }
        val n = NotificationCompat.Builder(context, MirrorPullApp.CHANNEL_COMPLETED)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(fileName)
            .setContentText(subtitle)
            .setAutoCancel(true)
            .build()
        nm.notify((System.currentTimeMillis() % 100000).toInt(), n)
    }

    private fun constraintsAllowDownload(s: AppSettings): Boolean {
        if (s.wifiOnly && !isOnUnmeteredWifi()) return false
        if (s.chargingOnly && !isCharging()) return false
        if (s.pauseOnLowBattery && isBatteryLow() && !isCharging()) return false
        return true
    }

    private fun constraintBlockReason(s: AppSettings): String = when {
        s.wifiOnly && !isOnUnmeteredWifi() -> "Paused: Wi-Fi only mode is enabled"
        s.chargingOnly && !isCharging() -> "Paused: Waiting for charger"
        else -> "Paused: Low battery protection"
    }

    private fun isOnUnmeteredWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun batteryIntent(): Intent? =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    private fun isCharging(): Boolean {
        val status = batteryIntent()?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: return false
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun isBatteryLow(): Boolean {
        val intent = batteryIntent() ?: return false
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return level >= 0 && scale > 0 && (level * 100 / scale) < 15
    }

    private fun applyDefaultUserAgent(headers: Map<String, String>, s: AppSettings): Map<String, String> {
        if (headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) return headers
        val ua = when (s.userAgentPreset) {
            "DESKTOP" -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            "CUSTOM" -> s.customUserAgent.trim()
            else -> ""
        }
        return if (ua.isNotBlank()) headers + ("User-Agent" to ua) else headers
    }

    private fun updateTaskList(transform: (List<DownloadTaskSnapshot>) -> List<DownloadTaskSnapshot>) {
        _tasks.value = transform(_tasks.value)
    }

    private fun updateTask(taskId: Long, transform: (DownloadTaskSnapshot) -> DownloadTaskSnapshot) {
        _tasks.value = _tasks.value.map { if (it.id == taskId) transform(it) else it }
    }

    private fun loadHostRules(): Map<String, HostConnectionRule> {
        val raw = prefs.getString("host_connection_rules", "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        return buildMap {
            raw.lineSequence().forEach { line ->
                val parts = line.split("|")
                if (parts.size == 3) {
                    val host = parts[0].trim()
                    val max = parts[1].toIntOrNull()?.coerceIn(1, 16) ?: return@forEach
                    val auto = parts[2] == "1"
                    if (host.isNotBlank()) put(host, HostConnectionRule(host, max, auto))
                }
            }
        }
    }

    private fun saveHostRules(rules: Map<String, HostConnectionRule>) {
        val encoded = rules.values.joinToString("\n") { r ->
            "${r.host}|${r.maxConnections}|${if (r.isAuto) "1" else "0"}"
        }
        prefs.edit().putString("host_connection_rules", encoded).apply()
    }

    private fun MirrorEntity.toModel() = MirrorSource(
        id = id,
        taskId = taskId,
        url = url,
        host = host,
        headers = HeaderCodec.decode(headersSerialized),
        acceptsRanges = acceptsRanges,
        status = safeMirrorStatus(status),
        bytesDownloaded = bytesDownloaded,
        maxConnections = maxConnections,
        errorCount = errorCount,
        lastError = lastError,
        colorIndex = colorIndex,
        fingerprint = ProbeFingerprint.deserialize(fingerprintSerialized),
        etag = etag,
        latencyMs = latencyMs
    )

    private fun ChunkEntity.toModel() = ChunkState(
        id = id,
        taskId = taskId,
        index = chunkIndex,
        startByte = startByte,
        endByte = endByte,
        downloadedBytes = downloadedBytes,
        mirrorId = mirrorId,
        status = safeChunkStatus(status)
    )

    private fun ChunkState.toEntity() = ChunkEntity(
        taskId = taskId,
        chunkIndex = index,
        startByte = startByte,
        endByte = endByte,
        downloadedBytes = downloadedBytes,
        mirrorId = mirrorId,
        status = status.name
    )
}
