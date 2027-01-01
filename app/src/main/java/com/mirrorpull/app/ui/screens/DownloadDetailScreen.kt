package com.mirrorpull.app.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.DownloadTaskSnapshot
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MirrorSource
import com.mirrorpull.app.core.model.MirrorStatus
import com.mirrorpull.app.ui.components.ChunkGridMap
import com.mirrorpull.app.ui.components.DeleteConfirmDialog
import com.mirrorpull.app.ui.components.Formatters
import com.mirrorpull.app.ui.components.LatencyBadge
import com.mirrorpull.app.ui.components.StatusPill
import com.mirrorpull.app.ui.components.VerificationChip
import com.mirrorpull.app.ui.components.mirrorColor
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadDetailScreen(
    task: DownloadTaskSnapshot,
    speedHistory: List<Long>,
    dualNetworkStatus: com.mirrorpull.app.core.engine.DualNetworkStatus,
    onBack: () -> Unit,
    onPause: () -> Unit,
    onStopAndKeep: () -> Unit,
    onResume: () -> Unit,
    onDelete: (deleteFile: Boolean) -> Unit,
    onOpenFile: () -> Unit,
    onShareFile: () -> Unit,
    onShareViaWifi: () -> Unit,
    onExportToDownloads: () -> Unit,
    onExportToExternalDrive: (android.net.Uri) -> Unit,
    exportProgress: com.mirrorpull.app.core.service.ExportProgress?,
    onCancelExport: () -> Unit,
    onRepairAndResume: () -> Unit,
    onOpenLogs: () -> Unit,
    onExportMetalink: () -> Unit,
    onAddMirror: suspend (url: String) -> String,
    onPauseMirror: (Long) -> Unit,
    onResumeMirror: (Long) -> Unit,
    onRemoveMirror: (Long) -> Unit,
    onRefreshMirrorInBrowser: (MirrorSource) -> Unit,
    onVerifyChecksum: suspend (HashAlgorithm, String?) -> Unit,
    onFetchSidecar: suspend (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    val externalDriveLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) onExportToExternalDrive(uri)
    }

    var showAddMirrorDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var mirrorResultText by remember { mutableStateOf<String?>(null) }
    var expectedInput by remember(task.expectedChecksumHex) { mutableStateOf(task.expectedChecksumHex.orEmpty()) }
    var sidecarUrl by remember { mutableStateOf("") }
    var selectedAlgo by remember(task.expectedChecksumAlgo) {
        mutableStateOf(task.expectedChecksumAlgo ?: HashAlgorithm.SHA256)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Text(
                        task.fileName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                actions = {
                    IconButton(onClick = onExportMetalink) {
                        Icon(Icons.Rounded.Share, contentDescription = "Export Metalink")
                    }
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete task")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "overview") {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${(task.progress * 100).toInt()}% • ${Formatters.bytes(task.downloadedBytes)}" +
                                        if (task.totalBytes > 0) " / ${Formatters.bytes(task.totalBytes)}" else "",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "${Formatters.speed(task.speedBytesPerSec)} • ETA ${Formatters.eta(task.etaSeconds)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (task.status == DownloadStatus.COMPLETED) {
                                    Text(
                                        when {
                                            task.publicUri?.startsWith("content://com.android.externalstorage") == true ->
                                                "Saved to custom folder (SD/USB)"
                                            task.publicUri != null ->
                                                "Saved to Downloads/MirrorPull/${task.category.folderName}"
                                            else -> task.savePath
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            VerificationChip(
                                status = task.verificationStatus,
                                hasExpectedHash = !task.expectedChecksumHex.isNullOrBlank()
                            )
                        }

                        if (task.status == DownloadStatus.DOWNLOADING && speedHistory.size >= 2) {
                            com.mirrorpull.app.ui.components.SpeedSparkline(
                                samples = speedHistory,
                                color = MaterialTheme.colorScheme.primary,
                                height = 46.dp
                            )
                        }

                        if (task.status == DownloadStatus.DOWNLOADING || dualNetworkStatus.bondingRequested) {
                            com.mirrorpull.app.ui.components.DualNetworkMeter(dualNetworkStatus)
                        }

                        // Compact 2x2 File Download Stats Grid
                        val completedChunks = task.chunks.count { it.isComplete }
                        val activeMirrors = task.mirrors.count { it.status == MirrorStatus.ACTIVE }
                        val storageShort = when {
                            task.publicUri?.startsWith("content://com.android.externalstorage") == true -> "SD / USB"
                            task.publicUri != null -> "Downloads"
                            task.savePath.contains("/Android/data/") -> "App storage"
                            else -> "Internal"
                        }
                        val durLabel = task.completedAt?.let {
                            val sec = ((it - task.createdAt) / 1000L).coerceAtLeast(1L)
                            Formatters.eta(sec)
                        }
                        val timingValue = when {
                            task.status == DownloadStatus.DOWNLOADING -> "${Formatters.speed(task.speedBytesPerSec)} • ${Formatters.eta(task.etaSeconds)}"
                            durLabel != null -> "Took $durLabel"
                            else -> Formatters.speed(task.speedBytesPerSec)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DetailStatTile(
                                    label = "Progress",
                                    value = "${(task.progress * 100).toInt()}% (${Formatters.bytes(task.downloadedBytes)})",
                                    modifier = Modifier.weight(1f)
                                )
                                DetailStatTile(
                                    label = "Parts",
                                    value = if (task.chunks.isNotEmpty()) "$completedChunks / ${task.chunks.size} done" else "Single stream",
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DetailStatTile(
                                    label = if (task.status == DownloadStatus.DOWNLOADING) "Speed & ETA" else "Duration",
                                    value = timingValue,
                                    modifier = Modifier.weight(1f)
                                )
                                DetailStatTile(
                                    label = "Storage & Mirrors",
                                    value = "$storageShort • ${if (activeMirrors > 0) "$activeMirrors/" else ""}${task.mirrors.size} mirrors",
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        if (task.chunks.isNotEmpty()) {
                            ChunkGridMap(chunks = task.chunks, mirrors = task.mirrors)
                            Text(
                                "$completedChunks / ${task.chunks.size} chunks completed • Colors match each mirror; empty white space means bytes still remaining.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (task.canStopAndKeep) {
                                Button(onClick = onStopAndKeep, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Stop & Keep")
                                }
                            } else if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
                                Button(onClick = onPause, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Pause")
                                }
                            } else if (task.status == DownloadStatus.COMPLETED) {
                                Button(onClick = onOpenFile, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Open File")
                                }
                            } else {
                                Button(onClick = onResume, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Resume")
                                }
                            }

                            OutlinedButton(
                                onClick = { showAddMirrorDialog = true },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add Mirror")
                            }
                        }

                        if (task.status == DownloadStatus.COMPLETED) {
                            val incompleteChunkCount = task.chunks.count { it.downloadedBytes < it.length }
                            val missingGaps = if (task.totalBytes > 0L && task.chunks.isNotEmpty()) {
                                com.mirrorpull.app.core.engine.MultiMirrorDownloadEngine.findMissingByteRanges(task.chunks, task.totalBytes)
                            } else emptyList()
                            val missingBytes = when {
                                missingGaps.isNotEmpty() -> missingGaps.sumOf { (it.last - it.first) + 1L }
                                task.totalBytes > 0L && task.downloadedBytes < task.totalBytes -> task.totalBytes - task.downloadedBytes
                                else -> 0L
                            }
                            if (missingBytes > 0L || incompleteChunkCount > 0) {
                                androidx.compose.material3.Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFFF59E0B).copy(alpha = 0.14f),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.5f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Incomplete download detected (~${Formatters.bytes(missingBytes)} missing" +
                                                (if (incompleteChunkCount > 0) ", $incompleteChunkCount chunk(s)" else "") +
                                                "). You can resume only the remaining bytes without re-downloading.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFFD97706)
                                        )
                                        Button(
                                            onClick = onRepairAndResume,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Resume Missing ${Formatters.bytes(missingBytes)}")
                                        }
                                    }
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = onShareFile, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Share File")
                                }
                                OutlinedButton(onClick = onShareViaWifi, modifier = Modifier.weight(1f)) {
                                    Icon(androidx.compose.material.icons.Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Send Wi-Fi")
                                }
                            }

                            val activeExport = exportProgress?.takeIf { it.taskId == task.id }
                            if (activeExport != null) {
                                androidx.compose.material3.Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "Exporting to ${activeExport.destinationLabel} (${(activeExport.progress * 100).toInt()}%)",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(onClick = onCancelExport) { Text("Cancel") }
                                        }
                                        androidx.compose.material3.LinearProgressIndicator(
                                            progress = { activeExport.progress },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Text(
                                            "${Formatters.bytes(activeExport.copiedBytes)} / ${Formatters.bytes(activeExport.totalBytes)} • ${Formatters.speed(activeExport.speedBps)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { externalDriveLauncher.launch(null) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Export to External Drive (USB / SD)")
                                }
                            }

                            if (task.publicUri == null && activeExport == null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(onClick = onExportToDownloads, modifier = Modifier.weight(1f)) {
                                        Text("Export to Downloads")
                                    }
                                    OutlinedButton(onClick = onOpenLogs) {
                                        Text("View Logs")
                                    }
                                }
                            }
                        }

                        if (!task.errorMessage.isNullOrBlank()) {
                            Text(
                                text = task.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFEF4444)
                            )
                            OutlinedButton(onClick = onOpenLogs) {
                                Text("View Logs")
                            }
                        }

                        mirrorResultText?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            item(key = "mirrors-header") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Mirror Pool (${task.mirrors.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Add the same file from other websites to pull parts in parallel for faster speed. Expired links can be refreshed in the browser.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val maxMirrorBytes = task.mirrors.maxOfOrNull { it.bytesDownloaded }?.coerceAtLeast(1L) ?: 1L
            items(task.mirrors, key = { it.id }) { mirror ->
                MirrorSourceCard(
                    mirror = mirror,
                    contributionFraction = (mirror.bytesDownloaded.toFloat() / maxMirrorBytes.toFloat()).coerceIn(0f, 1f),
                    canRemove = task.mirrors.size > 1,
                    onCopyUrl = { clipboard.setText(AnnotatedString(mirror.url)) },
                    onPause = { onPauseMirror(mirror.id) },
                    onResume = { onResumeMirror(mirror.id) },
                    onRefresh = { onRefreshMirrorInBrowser(mirror) },
                    onRemove = { onRemoveMirror(mirror.id) }
                )
            }

            item(key = "checksum") {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Checksum & Integrity", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            "Paste an official hash (or .sha256 URL) to prove zero corruption. Without an expected hash, MirrorPull computes the hash and labels it \"Hashed\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HashAlgorithm.entries.forEach { algo ->
                                FilterChip(
                                    selected = selectedAlgo == algo,
                                    onClick = { selectedAlgo = algo },
                                    label = { Text(algo.displayName) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = expectedInput,
                            onValueChange = { expectedInput = it },
                            label = { Text("Expected ${selectedAlgo.displayName} (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                scope.launch {
                                    onVerifyChecksum(selectedAlgo, expectedInput.trim().ifBlank { null })
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Verify / Compute ${selectedAlgo.displayName}")
                        }

                        OutlinedTextField(
                            value = sidecarUrl,
                            onValueChange = { sidecarUrl = it },
                            label = { Text("Or fetch .sha256 / .md5 URL") },
                            singleLine = true,
                            trailingIcon = {
                                TextButton(
                                    onClick = {
                                        if (sidecarUrl.isNotBlank()) {
                                            scope.launch { onFetchSidecar(sidecarUrl) }
                                        }
                                    }
                                ) { Text("Fetch") }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (!task.computedChecksumHex.isNullOrBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Computed hash",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        task.computedChecksumHex,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                                    )
                                }
                                IconButton(onClick = {
                                    clipboard.setText(AnnotatedString(task.computedChecksumHex))
                                }) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy hash")
                                }
                            }
                        }

                        task.fingerprint?.let { fp ->
                            Text(
                                "Byte-probe fingerprint (${Formatters.bytes(fp.sampleSize.toLong())} start): ${fp.startHash.take(16)}…",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showDeleteDialog) {
        DeleteConfirmDialog(
            fileName = task.fileName,
            onConfirm = { deleteFile ->
                showDeleteDialog = false
                onDelete(deleteFile)
                onBack()
            },
            onDismiss = { showDeleteDialog = false }
        )
    }

    if (showAddMirrorDialog) {
        var newUrl by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddMirrorDialog = false },
            title = { Text("Add Verified Mirror") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "MirrorPull will probe the URL, check byte size & MIME type, and verify its byte-probe fingerprint before joining the pool.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newUrl,
                        onValueChange = { newUrl = it },
                        label = { Text("Mirror URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (newUrl.isNotBlank()) {
                        showAddMirrorDialog = false
                        scope.launch {
                            mirrorResultText = onAddMirror(newUrl.trim())
                        }
                    }
                }) { Text("Probe & Add") }
            },
            dismissButton = {
                TextButton(onClick = { showAddMirrorDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MirrorSourceCard(
    mirror: MirrorSource,
    contributionFraction: Float,
    canRemove: Boolean,
    onCopyUrl: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit
) {
    val dotColor = mirrorColor(mirror.colorIndex)
    val statusColor = when (mirror.status) {
        MirrorStatus.ACTIVE -> Color(0xFF10B981)
        MirrorStatus.IDLE -> Color(0xFF0EA5E9)
        MirrorStatus.EXPIRED -> Color(0xFFF59E0B)
        MirrorStatus.QUARANTINED, MirrorStatus.FAILED -> Color(0xFFEF4444)
        MirrorStatus.NO_RANGE -> Color(0xFF8B5CF6)
        else -> Color(0xFF64748B)
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(mirror.host, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${Formatters.bytes(mirror.bytesDownloaded)} • ${Formatters.speed(mirror.speedBytesPerSec)}" +
                            if (!mirror.acceptsRanges) " • No Range" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(mirror.status.name, statusColor)
            }
            if (mirror.bytesDownloaded > 0L) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(contributionFraction.coerceIn(0.03f, 1f))
                            .height(5.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(dotColor)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                LatencyBadge(mirror.host, mirror.latencyMs)
                if (mirror.activeConnections > 0) {
                    StatusPill("${mirror.activeConnections} conn", dotColor)
                }
            }
            Text(
                mirror.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!mirror.lastError.isNullOrBlank()) {
                Text(mirror.lastError, style = MaterialTheme.typography.bodySmall, color = Color(0xFFEF4444))
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (mirror.status == MirrorStatus.ACTIVE || mirror.status == MirrorStatus.IDLE) {
                    TextButton(onClick = onPause) {
                        Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pause")
                    }
                } else if (mirror.status == MirrorStatus.PAUSED) {
                    TextButton(onClick = onResume) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Resume")
                    }
                }
                if (mirror.status == MirrorStatus.EXPIRED || mirror.status == MirrorStatus.FAILED) {
                    OutlinedButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Refresh")
                    }
                }
                IconButton(onClick = onCopyUrl, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy mirror URL", modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.weight(1f))
                if (canRemove) {
                    TextButton(onClick = onRemove) {
                        Text("Remove", color = Color(0xFFEF4444))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailStatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
