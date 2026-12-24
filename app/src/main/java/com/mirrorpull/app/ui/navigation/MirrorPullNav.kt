package com.mirrorpull.app.ui.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.zIndex
import com.mirrorpull.app.core.service.BatteryOptimizationHelper
import com.mirrorpull.app.core.service.DownloadCoordinator
import com.mirrorpull.app.core.service.PendingMirrorPrompt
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
    val settings by coordinator.settingsRepository.settings.collectAsState()
    val mirrorPrompt by coordinator.mirrorPrompt.collectAsState()
    val refreshRequest by coordinator.refreshRequest.collectAsState()
    val bookmarks by coordinator.browserDao.observeBookmarks().collectAsState(initial = emptyList())
    val history by coordinator.browserDao.observeHistory().collectAsState(initial = emptyList())

    var currentTab by remember { mutableStateOf(RootTab.DOWNLOADS) }
    var previousTab by remember { mutableStateOf(RootTab.DOWNLOADS) }
    var selectedTaskId by remember { mutableStateOf<Long?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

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

    LaunchedEffect(coordinator) {
        coordinator.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Jump to browser automatically when refreshing an expired mirror
    LaunchedEffect(refreshRequest) {
        if (refreshRequest != null) {
            selectedTaskId = null
            navigateToTab(RootTab.BROWSER)
        }
    }

    val selectedTask = selectedTaskId?.let { id -> tasks.firstOrNull { it.id == id } }

    // Global back handling:
    // 1. In Download Detail -> back to Downloads list
    // 2. In Browser -> inner BrowserScreen BackHandler goes back in WebView history first;
    //    if at root of WebView history, switch back to previous tab (or Downloads)
    // 3. In Settings -> back to Downloads
    // 4. On Downloads root -> move task to background instead of closing/killing active downloads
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
            if (selectedTask == null) {
                NavigationBar {
                    RootTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = { navigateToTab(tab) },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        val browserVisible = selectedTask == null && currentTab == RootTab.BROWSER
        Box(modifier = Modifier.padding(padding)) {
            // Keep BrowserScreen permanently mounted so loaded websites, tabs, scroll state,
            // cookies/DOM, and grabbed links are preserved when switching between app tabs.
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
                    }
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
                            onBack = { selectedTaskId = null },
                            onPause = { coordinator.pauseTask(selectedTask.id) },
                            onResume = { coordinator.startOrResumeTask(selectedTask.id) },
                            onDelete = { coordinator.removeTask(selectedTask.id) },
                            onOpenFile = { coordinator.openCompletedFile(selectedTask) },
                            onExportMetalink = { coordinator.exportMetalink(selectedTask) },
                            onAddMirror = { url -> coordinator.addMirrorToTaskByUrl(selectedTask.id, url) },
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
                                onOpenAddDialog = { showAddDialog = true },
                                onOpenBrowser = { navigateToTab(RootTab.BROWSER) },
                                onOpenDetail = { selectedTaskId = it },
                                onPause = { coordinator.pauseTask(it) },
                                onResume = { coordinator.startOrResumeTask(it) },
                                onPauseAll = { coordinator.pauseAll() },
                                onResumeAll = { coordinator.resumeAll() }
                            )
                            RootTab.SETTINGS -> SettingsScreen(
                                settings = settings,
                                onUpdate = { transform ->
                                    scope.launch { coordinator.settingsRepository.update(transform) }
                                }
                            )
                            RootTab.BROWSER -> Unit
                        }
                    }
                }
            }
        }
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
            onSubmitUrls = { urls, name, algo, hex ->
                scope.launch {
                    coordinator.createTaskFromMultipleUrls(urls, name, algo, hex)
                }
            },
            onImportMetalink = { xml ->
                coordinator.importMetalinkXml(xml)
            }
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
