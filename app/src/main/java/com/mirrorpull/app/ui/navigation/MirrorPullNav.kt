package com.mirrorpull.app.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mirrorpull.app.core.service.AppUpdater
import com.mirrorpull.app.core.service.BatteryOptimizationHelper
import com.mirrorpull.app.core.service.DownloadCoordinator
import com.mirrorpull.app.core.service.PendingMirrorPrompt
import com.mirrorpull.app.core.service.ReleaseUpdateInfo
import com.mirrorpull.app.ui.components.Formatters
import com.mirrorpull.app.ui.screens.AddDownloadDialog
import com.mirrorpull.app.ui.screens.BrowserScreen
import com.mirrorpull.app.ui.screens.DownloadDetailScreen
import com.mirrorpull.app.ui.screens.DownloadsScreen
import com.mirrorpull.app.ui.screens.MirrorMatchDialog
import com.mirrorpull.app.ui.screens.SettingsScreen
import kotlinx.coroutines.launch

private enum class RootTab(val label: String, val icon: ImageVector) {
    DOWNLOADS("Downloads", Icons.Rounded.Download),
    BROWSER("Browser", Icons.Rounded.Language),
    SETTINGS("Settings", Icons.Rounded.Settings)
}

@Composable
fun MirrorPullRoot(coordinator: DownloadCoordinator) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val tasks by coordinator.tasks.collectAsState()
    val totalSpeedHistory by coordinator.totalSpeedHistory.collectAsState()
    val taskSpeedHistories by coordinator.taskSpeedHistories.collectAsState()
    val dualNetworkStatus by coordinator.dualNetworkStatus.collectAsState()
    val lanShareUrl by coordinator.lanShareUrl.collectAsState()
    val lanTransferEvents by coordinator.lanTransferEvents.collectAsState()
    val exportProgress by coordinator.exportProgress.collectAsState()
    val logLines by com.mirrorpull.app.core.util.AppLogger.lines.collectAsState()
    val settings by coordinator.settingsRepository.settings.collectAsState()
    val hostRules by coordinator.hostRules.collectAsState()
    val mirrorPrompt by coordinator.mirrorPrompt.collectAsState()
    val refreshRequest by coordinator.refreshRequest.collectAsState()
    val linkGrabberState by coordinator.linkGrabberState.collectAsState()
    val pendingUndo by coordinator.pendingUndoDelete.collectAsState()
    val bookmarks by coordinator.browserDao.observeBookmarks().collectAsState(initial = emptyList())
    val history by coordinator.browserDao.observeHistory().collectAsState(initial = emptyList())

    var currentTab by remember { mutableStateOf(RootTab.DOWNLOADS) }
    var previousTab by remember { mutableStateOf(RootTab.DOWNLOADS) }
    var selectedTaskId by remember { mutableStateOf<Long?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showWifiShareDialog by remember { mutableStateOf(false) }
    var showLogsDialog by remember { mutableStateOf(false) }
    var browserFullscreen by remember { mutableStateOf(false) }
    var requestedBrowserUrl by remember { mutableStateOf<String?>(null) }

    var availableUpdate by remember { mutableStateOf<ReleaseUpdateInfo?>(null) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableFloatStateOf(0f) }

    var showBatteryPrompt by remember {
        mutableStateOf(
            !BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context) &&
                !BatteryOptimizationHelper.isPromptDismissed(context)
        )
    }

    fun navigateToTab(target: RootTab) {
        if (target != currentTab) {
            previousTab = currentTab
            currentTab = target
        }
    }

    fun checkForUpdate(manual: Boolean) {
        scope.launch {
            AppUpdater.checkForUpdate(context, respectSkipped = !manual)
                .onSuccess { info ->
                    if (info != null) {
                        availableUpdate = info
                    } else if (manual) {
                        snackbarHostState.showSnackbar("MirrorPull is up to date!")
                    }
                }
                .onFailure { err ->
                    if (manual) {
                        snackbarHostState.showSnackbar("Update check failed: ${err.message}")
                    }
                }
        }
    }

    LaunchedEffect(Unit) {
        if (settings.autoCheckUpdates) {
            checkForUpdate(manual = false)
        }
    }

    LaunchedEffect(coordinator) {
        coordinator.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Undo Delete Snackbar: delays actual DB + optional file deletion until snackbar dismisses
    LaunchedEffect(pendingUndo) {
        val item = pendingUndo ?: return@LaunchedEffect
        val label = if (item.deleteFile) {
            "Deleted \"${item.snapshot.fileName}\" & file"
        } else {
            "Removed \"${item.snapshot.fileName}\""
        }
        val result = snackbarHostState.showSnackbar(
            message = label,
            actionLabel = "UNDO",
            duration = SnackbarDuration.Long
        )
        if (result == SnackbarResult.ActionPerformed) {
            coordinator.undoLastDelete()
        } else {
            coordinator.commitPendingDelete()
        }
    }

    LaunchedEffect(refreshRequest) {
        if (refreshRequest != null) {
            selectedTaskId = null
            navigateToTab(RootTab.BROWSER)
        }
    }

    val selectedTask = selectedTaskId?.let { id -> tasks.firstOrNull { it.id == id } }

    BackHandler(enabled = true) {
        when {
            selectedTask != null -> selectedTaskId = null
            currentTab == RootTab.BROWSER -> {
                val target = if (previousTab != RootTab.BROWSER) previousTab else RootTab.DOWNLOADS
                previousTab = RootTab.DOWNLOADS
                currentTab = target
            }
            currentTab == RootTab.SETTINGS -> {
                previousTab = RootTab.DOWNLOADS
                currentTab = RootTab.DOWNLOADS
            }
            else -> activity?.moveTaskToBack(true)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (selectedTask == null && !(currentTab == RootTab.BROWSER && browserFullscreen)) {
                val activeCount = tasks.count {
                    it.status == com.mirrorpull.app.core.model.DownloadStatus.DOWNLOADING ||
                        it.status == com.mirrorpull.app.core.model.DownloadStatus.QUEUED
                }
                NavigationBar {
                    RootTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = { navigateToTab(tab) },
                            icon = {
                                if (tab == RootTab.DOWNLOADS && activeCount > 0) {
                                    androidx.compose.material3.BadgedBox(
                                        badge = { androidx.compose.material3.Badge { Text("$activeCount") } }
                                    ) {
                                        Icon(tab.icon, contentDescription = tab.label)
                                    }
                                } else {
                                    Icon(tab.icon, contentDescription = tab.label)
                                }
                            },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        val browserVisible = selectedTask == null && currentTab == RootTab.BROWSER
        Box(modifier = Modifier.padding(padding)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (browserVisible) 1f else -1f)
                    .graphicsLayer { alpha = if (browserVisible) 1f else 0f }
            ) {
                BrowserScreen(
                    isVisible = browserVisible,
                    settings = settings,
                    bookmarks = bookmarks,
                    history = history,
                    refreshRequest = refreshRequest,
                    requestedBrowserUrl = requestedBrowserUrl,
                    onRequestedBrowserUrlConsumed = { requestedBrowserUrl = null },
                    onCancelRefresh = { coordinator.cancelMirrorRefresh() },
                    onRefreshCaptured = { url, headers ->
                        coordinator.completeMirrorRefresh(url, headers)
                        navigateToTab(RootTab.DOWNLOADS)
                    },
                    onGrabLink = { url, headers, name ->
                        scope.launch {
                            coordinator.submitUrlWithMirrorCheck(url, headers, preferredFileName = name)
                            navigateToTab(RootTab.DOWNLOADS)
                        }
                    },
                    onAddBookmark = { title, url ->
                        scope.launch { coordinator.addBookmark(title, url) }
                    },
                    onDeleteBookmark = { id ->
                        scope.launch { coordinator.deleteBookmark(id) }
                    },
                    onAddHistory = { title, url ->
                        scope.launch { coordinator.addHistory(title, url) }
                    },
                    onClearHistory = {
                        scope.launch { coordinator.clearHistory() }
                    },
                    onFullscreenChanged = { browserFullscreen = it }
                )
            }

            if (!browserVisible) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(2f),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (selectedTask != null) {
                        DownloadDetailScreen(
                            task = selectedTask,
                            speedHistory = taskSpeedHistories[selectedTask.id].orEmpty(),
                            dualNetworkStatus = dualNetworkStatus,
                            onBack = { selectedTaskId = null },
                            onPause = { coordinator.pauseTask(selectedTask.id) },
                            onStopAndKeep = { coordinator.stopAndKeepTask(selectedTask.id) },
                            onResume = { coordinator.startOrResumeTask(selectedTask.id) },
                            onDelete = { deleteFile -> coordinator.removeTask(selectedTask.id, deleteFile) },
                            onOpenFile = { coordinator.openCompletedFile(selectedTask) },
                            onShareFile = { coordinator.shareCompletedFile(selectedTask) },
                            onShareViaWifi = {
                                coordinator.startLanShare(setOf(selectedTask.id))
                                showWifiShareDialog = true
                            },
                            onExportToDownloads = { coordinator.exportTaskToDownloads(selectedTask.id) },
                            onExportToExternalDrive = { treeUri -> coordinator.exportTaskToExternalDrive(selectedTask.id, treeUri) },
                            exportProgress = exportProgress,
                            onCancelExport = { coordinator.cancelExport() },
                            onRepairAndResume = { coordinator.repairAndResumeTask(selectedTask.id) },
                            onOpenLogs = { showLogsDialog = true },
                            onExportMetalink = { coordinator.exportMetalink(selectedTask) },
                            onAddMirror = { url -> coordinator.addMirrorToTaskByUrl(selectedTask.id, url) },
                            onPauseMirror = { mid -> coordinator.pauseMirror(selectedTask.id, mid) },
                            onResumeMirror = { mid -> coordinator.resumeMirror(selectedTask.id, mid) },
                            onRemoveMirror = { mid -> coordinator.removeMirror(selectedTask.id, mid) },
                            onRefreshMirrorInBrowser = { mirror ->
                                coordinator.requestMirrorRefresh(selectedTask.id, mirror)
                            },
                            onVerifyChecksum = { algo, hex ->
                                coordinator.verifyTaskNow(selectedTask.id, algo, hex)
                            },
                            onFetchSidecar = { url ->
                                coordinator.fetchChecksumFromSidecar(selectedTask.id, url)
                            }
                        )
                    } else {
                        when (currentTab) {
                            RootTab.DOWNLOADS -> DownloadsScreen(
                                tasks = tasks,
                                speedHistory = totalSpeedHistory,
                                dualNetworkStatus = dualNetworkStatus,
                                wifiShareActive = lanShareUrl != null,
                                onOpenWifiShare = {
                                    showWifiShareDialog = true
                                },
                                onOpenAddDialog = { showAddDialog = true },
                                onOpenBrowser = { navigateToTab(RootTab.BROWSER) },
                                onOpenDetail = { selectedTaskId = it },
                                onPause = { coordinator.pauseTask(it) },
                                onStopAndKeep = { coordinator.stopAndKeepTask(it) },
                                onResume = { coordinator.startOrResumeTask(it) },
                                onDelete = { id, deleteFile -> coordinator.removeTask(id, deleteFile) },
                                onPauseAll = { coordinator.pauseAll() },
                                onResumeAll = { coordinator.resumeAll() }
                            )
                            RootTab.SETTINGS -> SettingsScreen(
                                settings = settings,
                                dualNetworkStatus = dualNetworkStatus,
                                hostRules = hostRules,
                                onUpdate = { transform ->
                                    scope.launch {
                                        val prev = coordinator.settingsRepository.settings.value
                                        coordinator.settingsRepository.update(transform)
                                        val next = coordinator.settingsRepository.settings.value
                                        if (next.maxConnectionsPerMirror != prev.maxConnectionsPerMirror ||
                                            next.maxTotalConnectionsPerFile != prev.maxTotalConnectionsPerFile
                                        ) {
                                            coordinator.liveScaleActiveTasks()
                                        }
                                        if (next.dualNetworkEnabled != prev.dualNetworkEnabled ||
                                            next.wifiOnly != prev.wifiOnly
                                        ) {
                                            coordinator.syncDualNetworkBondingState()
                                        }
                                    }
                                },
                                onSetHostLimit = { host, max -> coordinator.setManualHostLimit(host, max) },
                                onRemoveHostLimit = { host -> coordinator.removeHostLimit(host) },
                                onCheckForUpdate = { checkForUpdate(manual = true) },
                                logErrorCount = logLines.count { it.contains("[E/") || it.contains("[W/") || it.contains("[CRASH]") },
                                onOpenLogs = { showLogsDialog = true }
                            )
                            RootTab.BROWSER -> Unit
                        }
                    }
                }
            }
        }
    }

    availableUpdate?.let { info ->
        AlertDialog(
            onDismissRequest = { if (!isDownloadingUpdate) availableUpdate = null },
            title = { Text("Update Available: ${info.tagName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (info.apkSizeBytes > 0) {
                        Text(
                            "APK size: ${Formatters.bytes(info.apkSizeBytes)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (info.notes.isNotBlank()) {
                        Text(
                            info.notes.take(400),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isDownloadingUpdate) {
                        LinearProgressIndicator(
                            progress = { updateProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "Downloading & verifying signature… ${(updateProgress * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        Text(
                            "Active downloads will pause safely before installing and can be resumed right after.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isDownloadingUpdate,
                    onClick = {
                        if (!AppUpdater.canInstallPackages(context)) {
                            AppUpdater.openInstallPermissionSettings(context)
                            return@Button
                        }
                        coordinator.pauseAll()
                        isDownloadingUpdate = true
                        updateProgress = 0f
                        scope.launch {
                            AppUpdater.downloadAndVerifyUpdate(context, info) { p ->
                                updateProgress = p
                            }.onSuccess { apkFile ->
                                isDownloadingUpdate = false
                                availableUpdate = null
                                AppUpdater.launchInstaller(context, apkFile)
                            }.onFailure { err ->
                                isDownloadingUpdate = false
                                snackbarHostState.showSnackbar("Update failed: ${err.message}")
                            }
                        }
                    }
                ) {
                    Text(if (AppUpdater.canInstallPackages(context)) "Update Now" else "Allow Installs")
                }
            },
            dismissButton = {
                if (!isDownloadingUpdate) {
                    Column {
                        TextButton(onClick = { availableUpdate = null }) { Text("Later") }
                        TextButton(onClick = {
                            AppUpdater.setSkippedTag(context, info.tagName)
                            availableUpdate = null
                        }) { Text("Skip ${info.tagName}") }
                    }
                }
            }
        )
    }

    if (showBatteryPrompt) {
        AlertDialog(
            onDismissRequest = {
                BatteryOptimizationHelper.setPromptDismissed(context, true)
                showBatteryPrompt = false
            },
            title = { Text("Keep Downloads Running in Background") },
            text = {
                Text(
                    "Android battery optimization can pause or kill multi-mirror downloads when MirrorPull runs in the background or the screen turns off.\n\nAllow unrestricted background usage for reliable downloads?"
                )
            },
            confirmButton = {
                Button(onClick = {
                    showBatteryPrompt = false
                    BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
                }) {
                    Text("Allow Unrestricted")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    BatteryOptimizationHelper.setPromptDismissed(context, true)
                    showBatteryPrompt = false
                }) {
                    Text("Not Now")
                }
            }
        )
    }

    if (showAddDialog) {
        AddDownloadDialog(
            defaultAlgo = settings.defaultHashAlgorithm,
            onDismiss = { showAddDialog = false },
            onFetchLinks = { raw ->
                coordinator.runLinkGrabber(raw)
            },
            onSubmitUrls = { urls, name, algo, hex ->
                scope.launch {
                    coordinator.createTaskFromMultipleUrls(urls, name, algo, hex)
                }
            },
            onSubmitBatch = { urls ->
                scope.launch {
                    urls.forEach { url ->
                        coordinator.createTaskFromMultipleUrls(listOf(url))
                    }
                }
            },
            onImportMetalink = { xml ->
                coordinator.importMetalinkXml(xml)
            }
        )
    }

    if (linkGrabberState.isOpen) {
        com.mirrorpull.app.ui.screens.LinkGrabberSheet(
            state = linkGrabberState,
            onToggleSelect = { coordinator.toggleGrabbedSelection(it) },
            onSelectAll = { coordinator.setAllGrabbedSelected(it) },
            onDownloadSelected = { coordinator.downloadSelectedGrabbed(mergeAsMirrors = false) },
            onMergeSelected = { coordinator.downloadSelectedGrabbed(mergeAsMirrors = true) },
            onOpenInBrowser = { url ->
                coordinator.closeLinkGrabber()
                requestedBrowserUrl = url
                selectedTaskId = null
                navigateToTab(RootTab.BROWSER)
            },
            onDismiss = { coordinator.closeLinkGrabber() }
        )
    }

    if (showWifiShareDialog) {
        com.mirrorpull.app.ui.components.WifiShareDialog(
            isRunning = lanShareUrl != null,
            serverUrl = lanShareUrl,
            events = lanTransferEvents,
            onToggleServer = { enable ->
                if (enable) {
                    coordinator.startLanShare(null)
                    scope.launch { snackbarHostState.showSnackbar("Wi-Fi Server started") }
                } else {
                    coordinator.stopLanShare()
                    scope.launch { snackbarHostState.showSnackbar("Wi-Fi Server stopped") }
                }
            },
            onCopyUrl = { activeUrl ->
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("url", activeUrl))
                scope.launch { snackbarHostState.showSnackbar("Copied $activeUrl") }
            },
            onShareUrl = { activeUrl ->
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, activeUrl)
                }
                runCatching { context.startActivity(android.content.Intent.createChooser(intent, "Share Wi-Fi Transfer URL")) }
            },
            onDismiss = { showWifiShareDialog = false }
        )
    }

    if (showLogsDialog) {
        com.mirrorpull.app.ui.components.DiagnosticLogsDialog(
            lines = logLines,
            onCopy = {
                val text = com.mirrorpull.app.core.util.AppLogger.exportAllText().ifBlank { "No logs yet." }
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("MirrorPull Logs", text))
                scope.launch { snackbarHostState.showSnackbar("Copied logs to clipboard") }
            },
            onShare = {
                val text = com.mirrorpull.app.core.util.AppLogger.exportAllText().ifBlank { "No logs yet." }
                runCatching {
                    val exportDir = java.io.File(context.cacheDir, "exports").apply { mkdirs() }
                    val outFile = java.io.File(exportDir, "mirrorpull-logs.txt")
                    outFile.writeText(text)
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        outFile
                    )
                    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "MirrorPull Diagnostic Logs")
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(android.content.Intent.createChooser(intent, "Share Diagnostic Logs"))
                }.onFailure { err ->
                    scope.launch { snackbarHostState.showSnackbar("Share logs failed: ${err.message}") }
                }
            },
            onClear = {
                com.mirrorpull.app.core.util.AppLogger.clear()
                scope.launch { snackbarHostState.showSnackbar("Logs cleared") }
            },
            onDismiss = { showLogsDialog = false }
        )
    }

    when (val prompt = mirrorPrompt) {
        is PendingMirrorPrompt.MatchFound -> {
            MirrorMatchDialog(
                prompt = prompt,
                onMerge = { targetId -> coordinator.confirmMergePrompt(targetId) },
                onCreateSeparate = { coordinator.confirmCreateSeparateFromPrompt() },
                onDismiss = { coordinator.dismissMirrorPrompt() }
            )
        }
        null -> Unit
    }
}
