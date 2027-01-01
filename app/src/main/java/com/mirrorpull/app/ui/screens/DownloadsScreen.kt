package com.mirrorpull.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.DownloadTaskSnapshot
import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.ui.components.DeleteConfirmDialog
import com.mirrorpull.app.ui.components.Formatters
import com.mirrorpull.app.ui.components.MultiMirrorProgressBar
import com.mirrorpull.app.ui.components.StatusPill
import com.mirrorpull.app.ui.components.VerificationChip

private enum class TaskFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed")
}

private enum class TaskSort(val label: String) {
    NEWEST("Newest"),
    NAME("Name"),
    SIZE("Size"),
    PROGRESS("Progress"),
    SPEED("Speed")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    tasks: List<DownloadTaskSnapshot>,
    speedHistory: List<Long>,
    dualNetworkStatus: com.mirrorpull.app.core.engine.DualNetworkStatus,
    wifiShareActive: Boolean,
    onOpenWifiShare: () -> Unit,
    onOpenAddDialog: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenDetail: (Long) -> Unit,
    onPause: (Long) -> Unit,
    onStopAndKeep: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onDelete: (taskId: Long, deleteFile: Boolean) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit
) {
    var filter by remember { mutableStateOf(TaskFilter.ALL) }
    var sort by remember { mutableStateOf(TaskSort.NEWEST) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var pendingDeleteTask by remember { mutableStateOf<DownloadTaskSnapshot?>(null) }

    fun countFor(f: TaskFilter): Int = when (f) {
        TaskFilter.ALL -> tasks.size
        TaskFilter.ACTIVE -> tasks.count {
            it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED ||
                it.status == DownloadStatus.PROBING || it.status == DownloadStatus.VERIFYING
        }
        TaskFilter.PAUSED -> tasks.count { it.status == DownloadStatus.PAUSED }
        TaskFilter.COMPLETED -> tasks.count { it.status == DownloadStatus.COMPLETED }
        TaskFilter.FAILED -> tasks.count { it.status == DownloadStatus.FAILED }
    }

    val filtered = remember(tasks, filter, sort, searchQuery) {
        val byFilter = when (filter) {
            TaskFilter.ALL -> tasks
            TaskFilter.ACTIVE -> tasks.filter {
                it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED ||
                    it.status == DownloadStatus.PROBING || it.status == DownloadStatus.VERIFYING
            }
            TaskFilter.PAUSED -> tasks.filter { it.status == DownloadStatus.PAUSED }
            TaskFilter.COMPLETED -> tasks.filter { it.status == DownloadStatus.COMPLETED }
            TaskFilter.FAILED -> tasks.filter { it.status == DownloadStatus.FAILED }
        }
        val q = searchQuery.trim().lowercase()
        val byQuery = if (q.isEmpty()) byFilter else byFilter.filter { t ->
            t.fileName.lowercase().contains(q) || t.mirrors.any { it.host.lowercase().contains(q) }
        }
        when (sort) {
            TaskSort.NEWEST -> byQuery.sortedByDescending { it.createdAt }
            TaskSort.NAME -> byQuery.sortedBy { it.fileName.lowercase() }
            TaskSort.SIZE -> byQuery.sortedByDescending { it.totalBytes }
            TaskSort.PROGRESS -> byQuery.sortedByDescending { it.progress }
            TaskSort.SPEED -> byQuery.sortedByDescending { it.speedBytesPerSec }
        }
    }

    val activeTasks = tasks.filter { it.status == DownloadStatus.DOWNLOADING }
    val totalSpeed = activeTasks.sumOf { it.speedBytesPerSec }
    val totalMirrors = activeTasks.sumOf { it.mirrors.size }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("MirrorPull", fontWeight = FontWeight.Bold)
                        if (activeTasks.isNotEmpty()) {
                            Text(
                                "${activeTasks.size} active • ${Formatters.speed(totalSpeed)} • $totalMirrors mirror(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = {
                        showSearch = !showSearch
                        if (!showSearch) searchQuery = ""
                    }) {
                        Icon(
                            if (showSearch) androidx.compose.material.icons.Icons.Rounded.Close
                            else androidx.compose.material.icons.Icons.Rounded.Search,
                            contentDescription = "Search downloads"
                        )
                    }
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(androidx.compose.material.icons.Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort")
                        }
                        androidx.compose.material3.DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false }
                        ) {
                            TaskSort.entries.forEach { entry ->
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(if (sort == entry) "✓ ${entry.label}" else entry.label) },
                                    onClick = {
                                        sort = entry
                                        showSortMenu = false
                                    }
                                )
                            }
                        }
                    }
                    IconButton(onClick = onOpenWifiShare) {
                        Box(
                            modifier = Modifier.size(34.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = if (wifiShareActive) {
                                    Modifier
                                        .size(32.dp)
                                        .background(Color(0xFF10B981).copy(alpha = 0.18f), CircleShape)
                                        .border(1.dp, Color(0xFF10B981).copy(alpha = 0.65f), CircleShape)
                                } else {
                                    Modifier.size(32.dp)
                                },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (wifiShareActive) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                                    contentDescription = if (wifiShareActive) "Wi-Fi Server On" else "Wi-Fi Server Off",
                                    tint = if (wifiShareActive) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            if (wifiShareActive) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(10.dp)
                                        .background(Color(0xFF10B981), CircleShape)
                                        .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                )
                            }
                        }
                    }
                    if (activeTasks.isNotEmpty()) {
                        IconButton(onClick = onPauseAll) {
                            Icon(Icons.Rounded.Pause, contentDescription = "Pause all")
                        }
                    } else if (tasks.any { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }) {
                        IconButton(onClick = onResumeAll) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume all")
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onOpenAddDialog) {
                Icon(Icons.Rounded.Add, contentDescription = "Add download")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (showSearch) {
                androidx.compose.material3.OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search filename or mirror host…") },
                    singleLine = true,
                    shape = RoundedCornerShape(99.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            if (wifiShareActive) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF10B981).copy(alpha = 0.14f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.45f)),
                    onClick = onOpenWifiShare,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(Color(0xFF10B981), CircleShape)
                        )
                        Text(
                            text = "Wi-Fi Server ON — tap to manage or turn off",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF10B981),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(TaskFilter.entries) { entry ->
                    val count = countFor(entry)
                    FilterChip(
                        selected = filter == entry,
                        onClick = { filter = entry },
                        label = { Text(if (count > 0) "${entry.label} ($count)" else entry.label) }
                    )
                }
            }

            if (filtered.isEmpty()) {
                EmptyDownloadsState(onOpenAddDialog = onOpenAddDialog, onOpenBrowser = onOpenBrowser)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 108.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (activeTasks.isNotEmpty()) {
                        item(key = "speed-banner") {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Rounded.Speed,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                Formatters.speed(totalSpeed),
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                "Combined throughput across $totalMirrors mirror source(s)",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        val peak = speedHistory.maxOrNull() ?: totalSpeed
                                        if (peak > 0L) {
                                            StatusPill("Peak ${Formatters.speed(peak)}", MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                    if (speedHistory.size >= 2) {
                                        com.mirrorpull.app.ui.components.SpeedSparkline(
                                            samples = speedHistory,
                                            color = MaterialTheme.colorScheme.primary,
                                            height = 40.dp
                                        )
                                    }
                                    com.mirrorpull.app.ui.components.DualNetworkMeter(dualNetworkStatus)
                                }
                            }
                        }
                    }

                    items(filtered, key = { it.id }) { task ->
                        DownloadTaskCard(
                            task = task,
                            onClick = { onOpenDetail(task.id) },
                            onPause = { onPause(task.id) },
                            onStopAndKeep = { onStopAndKeep(task.id) },
                            onResume = { onResume(task.id) },
                            onRequestDelete = { pendingDeleteTask = task }
                        )
                    }
                }
            }
        }
    }

    pendingDeleteTask?.let { target ->
        DeleteConfirmDialog(
            fileName = target.fileName,
            onConfirm = { deleteFile ->
                pendingDeleteTask = null
                onDelete(target.id, deleteFile)
            },
            onDismiss = { pendingDeleteTask = null }
        )
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTaskSnapshot,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onStopAndKeep: () -> Unit,
    onResume: () -> Unit,
    onRequestDelete: () -> Unit
) {
    val completedParts = remember(task.chunks) { task.chunks.count { it.isComplete } }
    val storageLabel = remember(task.publicUri, task.savePath) {
        when {
            task.publicUri?.startsWith("content://com.android.externalstorage") == true -> "SD / USB"
            task.publicUri != null -> "Downloads"
            task.savePath.contains("/Android/data/") -> "App storage"
            else -> "Internal"
        }
    }
    val timingText = remember(task.status, task.completedAt, task.createdAt, task.etaSeconds, task.progress) {
        when (task.status) {
            DownloadStatus.DOWNLOADING -> "ETA ${Formatters.eta(task.etaSeconds)} • ${(task.progress * 100).toInt()}%"
            DownloadStatus.COMPLETED -> {
                val durSec = task.completedAt?.let { ((it - task.createdAt) / 1000L).coerceAtLeast(0L) }
                val durLabel = if (durSec != null && durSec > 0L) "${Formatters.eta(durSec)} • " else ""
                "${durLabel}${(task.progress * 100).toInt()}%"
            }
            else -> if (task.totalBytes > 0) "${(task.progress * 100).toInt()}%" else ""
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (task.status == DownloadStatus.DOWNLOADING) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = categoryIcon(task.category),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(Formatters.bytes(task.downloadedBytes))
                            if (task.totalBytes > 0) append(" / ${Formatters.bytes(task.totalBytes)}")
                            append(" • ${task.mirrors.size} mirror${if (task.mirrors.size == 1) "" else "s"}")
                            if (task.chunks.isNotEmpty()) append(" • $completedParts/${task.chunks.size} parts")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                when (task.status) {
                    DownloadStatus.DOWNLOADING -> {
                        if (task.canStopAndKeep) {
                            OutlinedButton(onClick = onStopAndKeep) {
                                Text("Stop & Keep", style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            FilledTonalIconButton(onClick = onPause) {
                                Icon(Icons.Rounded.Pause, contentDescription = "Pause")
                            }
                        }
                    }
                    DownloadStatus.QUEUED -> {
                        FilledTonalIconButton(onClick = onPause) {
                            Icon(Icons.Rounded.Pause, contentDescription = "Pause")
                        }
                    }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                        FilledTonalIconButton(onClick = onResume) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume")
                        }
                    }
                    else -> Unit
                }
                IconButton(onClick = onRequestDelete) {
                    Icon(
                        imageVector = androidx.compose.material.icons.Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            MultiMirrorProgressBar(
                chunks = task.chunks,
                mirrors = task.mirrors,
                fallbackProgress = task.progress,
                height = 7.dp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        StatusPill(
                            text = when (task.status) {
                                DownloadStatus.DOWNLOADING -> Formatters.speed(task.speedBytesPerSec)
                                DownloadStatus.QUEUED -> "Queued"
                                DownloadStatus.PROBING -> "Probing"
                                DownloadStatus.PAUSED -> "Paused"
                                DownloadStatus.VERIFYING -> "Verifying"
                                DownloadStatus.COMPLETED -> "Completed"
                                DownloadStatus.FAILED -> "Failed"
                                DownloadStatus.CANCELLED -> "Cancelled"
                            },
                            color = statusColor(task.status)
                        )
                    }
                    if (task.verificationStatus != com.mirrorpull.app.core.model.VerificationStatus.NONE) {
                        item {
                            VerificationChip(
                                status = task.verificationStatus,
                                hasExpectedHash = !task.expectedChecksumHex.isNullOrBlank()
                            )
                        }
                    }
                    item {
                        StatusPill(
                            text = storageLabel,
                            color = if (storageLabel == "App storage") Color(0xFFF59E0B) else Color(0xFF64748B)
                        )
                    }
                }

                if (timingText.isNotEmpty()) {
                    Text(
                        text = timingText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            if (!task.errorMessage.isNullOrBlank()) {
                Text(
                    text = task.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFEF4444),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun EmptyDownloadsState(
    onOpenAddDialog: () -> Unit,
    onOpenBrowser: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(68.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Rounded.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("No downloads yet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("How MirrorPull works", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Text("1. Browse or paste links — grab direct files or auto-fetch from hosters like LinkGrabber.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("2. Add mirrors for speed — add the same file from multiple sites to download parts in parallel.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("3. Verify & save directly — SHA-256 checks integrity and saves to Downloads/MirrorPull with 1x disk space.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onOpenBrowser) {
                Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Open Browser")
            }
            OutlinedButton(onClick = onOpenAddDialog) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add URLs")
            }
        }
    }
}

private fun categoryIcon(category: FileCategory): ImageVector = when (category) {
    FileCategory.VIDEO -> Icons.Rounded.VideoFile
    FileCategory.AUDIO -> Icons.Rounded.AudioFile
    FileCategory.ARCHIVE -> Icons.Rounded.Archive
    FileCategory.DOCUMENT -> Icons.Rounded.Description
    FileCategory.APP -> Icons.Rounded.Android
    FileCategory.IMAGE -> Icons.Rounded.Image
    FileCategory.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

private fun statusColor(status: DownloadStatus): Color = when (status) {
    DownloadStatus.DOWNLOADING -> Color(0xFF0EA5E9)
    DownloadStatus.COMPLETED -> Color(0xFF10B981)
    DownloadStatus.VERIFYING, DownloadStatus.PROBING -> Color(0xFF8B5CF6)
    DownloadStatus.PAUSED, DownloadStatus.QUEUED -> Color(0xFFF59E0B)
    DownloadStatus.FAILED, DownloadStatus.CANCELLED -> Color(0xFFEF4444)
}
