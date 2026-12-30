package com.mirrorpull.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mirrorpull.app.core.model.ChunkState
import com.mirrorpull.app.core.model.ChunkStatus
import com.mirrorpull.app.core.model.MirrorSource
import com.mirrorpull.app.core.model.VerificationStatus
import com.mirrorpull.app.ui.theme.MirrorPalette
import java.util.Locale

object Formatters {
    fun bytes(value: Long): String {
        if (value < 0L) return "Unknown size"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = value.toDouble()
        var i = 0
        while (v >= 1024.0 && i < units.lastIndex) {
            v /= 1024.0
            i++
        }
        return if (i == 0) "$value B" else String.format(Locale.US, "%.1f %s", v, units[i])
    }

    fun speed(bps: Long): String {
        if (bps <= 0L) return "0 KB/s"
        return "${bytes(bps)}/s"
    }

    fun eta(seconds: Long?): String {
        if (seconds == null || seconds < 0L) return "--"
        if (seconds < 60L) return "${seconds}s"
        val mins = seconds / 60L
        val secs = seconds % 60L
        if (mins < 60L) return "${mins}m ${secs}s"
        val hours = mins / 60L
        return "${hours}h ${mins % 60L}m"
    }
}

fun mirrorColor(colorIndex: Int): Color = MirrorPalette[colorIndex.coerceAtLeast(0) % MirrorPalette.size]

/**
 * Draws a sleek multi-mirror segmented progress bar where every chunk is painted in
 * the color of the mirror downloading or completing it.
 */
@Composable
fun MultiMirrorProgressBar(
    chunks: List<ChunkState>,
    mirrors: List<MirrorSource>,
    fallbackProgress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val primaryColor = MaterialTheme.colorScheme.primary
    val mirrorColors = mirrors.associate { it.id to mirrorColor(it.colorIndex) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(trackColor)
    ) {
        if (chunks.isEmpty()) {
            val w = size.width * fallbackProgress.coerceIn(0f, 1f)
            if (w > 0f) {
                drawRoundRect(
                    color = primaryColor,
                    size = Size(w, size.height),
                    cornerRadius = CornerRadius(size.height / 2, size.height / 2)
                )
            }
            return@Canvas
        }

        val totalBytes = chunks.sumOf { it.length }.coerceAtLeast(1L).toFloat()
        val gap = if (chunks.size > 1 && size.width / chunks.size > 4f) 1.5f else 0f
        var x = 0f
        chunks.forEach { chunk ->
            val segW = (chunk.length.toFloat() / totalBytes) * size.width
            val doneFraction = (chunk.downloadedBytes.toFloat() / chunk.length.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            val color = chunk.mirrorId?.let { mirrorColors[it] } ?: primaryColor
            if (doneFraction > 0f) {
                val alpha = if (chunk.status == ChunkStatus.DOWNLOADING) 0.72f else 1f
                drawRect(
                    color = color.copy(alpha = alpha),
                    topLeft = Offset(x, 0f),
                    size = Size((segW - gap).coerceAtLeast(1f) * doneFraction, size.height)
                )
            }
            x += segW
        }
    }
}

/**
 * Full block-grid map for DownloadDetailScreen showing exactly which chunks came from which mirror.
 */
@Composable
fun ChunkGridMap(
    chunks: List<ChunkState>,
    mirrors: List<MirrorSource>,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val primaryColor = MaterialTheme.colorScheme.primary
    val mirrorColors = mirrors.associate { it.id to mirrorColor(it.colorIndex) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(trackColor.copy(alpha = 0.55f))
    ) {
        if (chunks.isEmpty()) return@Canvas
        val cols = when {
            chunks.size <= 16 -> chunks.size.coerceAtLeast(1)
            chunks.size <= 64 -> 16
            else -> 32
        }
        val rows = ((chunks.size + cols - 1) / cols).coerceAtLeast(1)
        val cellGap = 3f
        val cellW = (size.width - cellGap * (cols + 1)) / cols
        val cellH = (size.height - cellGap * (rows + 1)) / rows

        chunks.forEachIndexed { idx, chunk ->
            val r = idx / cols
            val c = idx % cols
            val left = cellGap + c * (cellW + cellGap)
            val top = cellGap + r * (cellH + cellGap)
            val frac = (chunk.downloadedBytes.toFloat() / chunk.length.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            val baseColor = chunk.mirrorId?.let { mirrorColors[it] } ?: primaryColor

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(left, top),
                size = Size(cellW, cellH),
                cornerRadius = CornerRadius(3f, 3f)
            )
            if (frac > 0f) {
                drawRoundRect(
                    color = if (chunk.status == ChunkStatus.DOWNLOADING) baseColor.copy(alpha = 0.65f) else baseColor,
                    topLeft = Offset(left, top),
                    size = Size(cellW * frac, cellH),
                    cornerRadius = CornerRadius(3f, 3f)
                )
            }
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(99.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(text = text, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

@Composable
fun VerificationChip(status: VerificationStatus, hasExpectedHash: Boolean = true) {
    when (status) {
        VerificationStatus.VERIFIED -> if (hasExpectedHash) {
            StatusPill("Verified", Color(0xFF10B981))
        } else {
            StatusPill("Hashed", Color(0xFF0EA5E9))
        }
        VerificationStatus.MISMATCH -> StatusPill("Hash Mismatch", Color(0xFFEF4444))
        VerificationStatus.VERIFYING -> StatusPill("Verifying…", Color(0xFF0EA5E9))
        VerificationStatus.ERROR -> StatusPill("Verify Error", Color(0xFFF59E0B))
        VerificationStatus.NONE -> Unit
    }
}

@Composable
fun LatencyBadge(host: String, latencyMs: Long?) {
    val tier = com.mirrorpull.app.core.engine.LatencyUtils.classify(host, latencyMs)
    val label = com.mirrorpull.app.core.engine.LatencyUtils.formatBadge(host, latencyMs) ?: return
    val color = when (tier) {
        com.mirrorpull.app.core.engine.LatencyTier.LOCAL -> Color(0xFF6366F1)
        com.mirrorpull.app.core.engine.LatencyTier.NEAR -> Color(0xFF10B981)
        com.mirrorpull.app.core.engine.LatencyTier.MEDIUM -> Color(0xFFF59E0B)
        com.mirrorpull.app.core.engine.LatencyTier.FAR -> Color(0xFFEF4444)
        com.mirrorpull.app.core.engine.LatencyTier.UNKNOWN -> Color(0xFF64748B)
    }
    StatusPill(label, color)
}

/**
 * Confirmation dialog shown before deleting any download.
 * "Also delete downloaded file" ALWAYS defaults to false (unchecked).
 */
@Composable
fun DeleteConfirmDialog(
    fileName: String,
    onConfirm: (deleteFile: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var deleteFile by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete download?") },
        text = {
            androidx.compose.foundation.layout.Column(
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Remove \"$fileName\" from your download list?",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = deleteFile,
                        onCheckedChange = { deleteFile = it }
                    )
                    Text(
                        "Also delete downloaded file from device",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.Button(
                onClick = { onConfirm(deleteFile) },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFEF4444),
                    contentColor = Color.White
                )
            ) {
                Text("Delete")
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Smooth filled area sparkline for live download throughput (AB Download Manager / IDM style).
 */
@Composable
fun SpeedSparkline(
    samples: List<Long>,
    color: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.08f))
    ) {
        if (samples.size < 2) return@Canvas
        val maxVal = samples.maxOrNull()?.coerceAtLeast(1024L)?.toFloat() ?: 1024f
        val padY = 6f
        val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
        val stepX = size.width / (samples.size - 1).coerceAtLeast(1).toFloat()

        val linePath = androidx.compose.ui.graphics.Path()
        val fillPath = androidx.compose.ui.graphics.Path()
        samples.forEachIndexed { i, raw ->
            val x = i * stepX
            val y = size.height - padY - ((raw.toFloat() / maxVal) * usableH)
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, size.height)
                fillPath.lineTo(x, y)
            } else {
                val prevX = (i - 1) * stepX
                val prevY = size.height - padY - ((samples[i - 1].toFloat() / maxVal) * usableH)
                val cx = (prevX + x) / 2f
                linePath.cubicTo(cx, prevY, cx, y, x, y)
                fillPath.cubicTo(cx, prevY, cx, y, x, y)
            }
        }
        fillPath.lineTo(size.width, size.height)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.35f), color.copy(alpha = 0.02f))
            )
        )
        drawPath(
            path = linePath,
            color = color,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 3f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
        )
    }
}

/**
 * Reusable live Wi-Fi + Mobile Data bonded speed meter with per-network totals and split bar.
 */
@Composable
fun DualNetworkMeter(
    status: com.mirrorpull.app.core.engine.DualNetworkStatus,
    modifier: Modifier = Modifier
) {
    if (!status.bondingRequested) return
    val wSpeed = status.wifiSpeedBps
    val cSpeed = status.cellularSpeedBps
    val sumSpeed = (wSpeed + cSpeed).coerceAtLeast(1L).toFloat()
    val wFrac = if (wSpeed + cSpeed > 0L) {
        (wSpeed.toFloat() / sumSpeed).coerceIn(0.05f, 0.95f)
    } else if (status.wifiBytes + status.cellularBytes > 0L) {
        (status.wifiBytes.toFloat() / (status.wifiBytes + status.cellularBytes).toFloat()).coerceIn(0.05f, 0.95f)
    } else 0.5f

    androidx.compose.foundation.layout.Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        androidx.compose.foundation.lazy.LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item {
                val wifiLabel = buildString {
                    append("Wi-Fi ${Formatters.speed(wSpeed)}")
                    if (status.wifiBytes > 0L) append(" (${Formatters.bytes(status.wifiBytes)})")
                }
                StatusPill(
                    text = wifiLabel,
                    color = if (status.wifiAvailable) Color(0xFF0EA5E9) else Color(0xFF64748B)
                )
            }
            item {
                val mobileLabel = buildString {
                    append("Mobile ${Formatters.speed(cSpeed)}")
                    if (status.cellularBytes > 0L) append(" (${Formatters.bytes(status.cellularBytes)})")
                }
                StatusPill(
                    text = mobileLabel,
                    color = if (status.cellularAvailable) Color(0xFF10B981) else Color(0xFF64748B)
                )
            }
        }
        if (status.isBonded && (wSpeed > 0L || cSpeed > 0L || status.wifiBytes > 0L || status.cellularBytes > 0L)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            ) {
                Surface(
                    color = Color(0xFF0EA5E9),
                    shape = RoundedCornerShape(topStart = 99.dp, bottomStart = 99.dp),
                    modifier = Modifier
                        .weight(wFrac)
                        .height(6.dp)
                ) {}
                Surface(
                    color = Color(0xFF10B981),
                    shape = RoundedCornerShape(topEnd = 99.dp, bottomEnd = 99.dp),
                    modifier = Modifier
                        .weight((1f - wFrac).coerceAtLeast(0.05f))
                        .height(6.dp)
                ) {}
            }
        }
        if (!status.note.isNullOrBlank()) {
            Text(
                text = status.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun WifiShareDialog(
    isRunning: Boolean,
    serverUrl: String?,
    events: List<com.mirrorpull.app.core.transfer.TransferLogEvent>,
    onToggleServer: (Boolean) -> Unit,
    onCopyUrl: (String) -> Unit,
    onShareUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Wi-Fi Transfer")
                StatusPill(
                    text = if (isRunning) "ON" else "OFF",
                    color = if (isRunning) Color(0xFF10B981) else Color(0xFF64748B)
                )
            }
        },
        text = {
            androidx.compose.foundation.layout.Column(
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isRunning) {
                        Color(0xFF10B981).copy(alpha = 0.12f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.foundation.layout.Column(
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Wi-Fi Server",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = if (isRunning) "Running on local Wi-Fi" else "Stopped (off by default)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = isRunning,
                            onCheckedChange = onToggleServer
                        )
                    }
                }
                if (isRunning && serverUrl != null) {
                    Text(
                        "Open this address on any PC, tablet, or phone on the same Wi-Fi to download shared files or upload files directly into MirrorPull:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = serverUrl,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                            ),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = { onCopyUrl(serverUrl) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Copy URL") }
                        androidx.compose.material3.OutlinedButton(
                            onClick = { onShareUrl(serverUrl) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Share") }
                    }
                } else {
                    Text(
                        "Turn on the Wi-Fi server to download shared files or upload files from any device on the same network.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (events.isNotEmpty()) {
                    Text("Recent transfers", style = MaterialTheme.typography.labelMedium)
                    events.take(4).forEach { ev ->
                        val arrow = if (ev.direction == "SENT") "↑ Sent" else "↓ Received"
                        val badgeCol = if (ev.direction == "SENT") Color(0xFF0EA5E9) else Color(0xFF10B981)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                ev.fileName,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            StatusPill("$arrow ${Formatters.bytes(ev.bytes)}", badgeCol)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (isRunning) {
                androidx.compose.material3.Button(
                    onClick = { onToggleServer(false) },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFEF4444),
                        contentColor = Color.White
                    )
                ) { Text("Stop Server") }
            } else {
                androidx.compose.material3.Button(
                    onClick = { onToggleServer(true) },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF10B981),
                        contentColor = Color.White
                    )
                ) { Text("Start Server") }
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(if (isRunning) "Keep Running" else "Close")
            }
        }
    )
}

@Composable
fun DiagnosticLogsDialog(
    lines: List<String>,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    var filter by remember { mutableStateOf("All") }
    val filters = listOf("All", "Errors", "Storage", "Engine", "Mirror")
    val filtered = remember(lines, filter) {
        val base = when (filter) {
            "Errors" -> lines.filter { it.contains("[E/") || it.contains("[W/") || it.contains("[CRASH]") }
            "Storage" -> lines.filter { it.contains("/Storage]") || it.contains("ENOSPC", ignoreCase = true) }
            "Engine" -> lines.filter { it.contains("/Engine]") || it.contains("/Download]") }
            "Mirror" -> lines.filter { it.contains("/Mirror]") }
            else -> lines
        }
        base.asReversed() // newest first for immediate visibility
    }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Diagnostic Logs")
                StatusPill("${filtered.size} lines", Color(0xFF0EA5E9))
            }
        },
        text = {
            androidx.compose.foundation.layout.Column(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                androidx.compose.foundation.lazy.LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filters.size) { idx ->
                        val label = filters[idx]
                        androidx.compose.material3.FilterChip(
                            selected = filter == label,
                            onClick = { filter = label },
                            label = { Text(label) }
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp)
                ) {
                    if (filtered.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "No log entries yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        androidx.compose.foundation.lazy.LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(filtered.size) { idx ->
                                val line = filtered[idx]
                                val lineColor = when {
                                    line.contains("[E/") || line.contains("[CRASH]") -> Color(0xFFEF4444)
                                    line.contains("[W/") -> Color(0xFFF59E0B)
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                    ),
                                    color = lineColor
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = onCopy,
                        modifier = Modifier.weight(1f)
                    ) { Text("Copy") }
                    androidx.compose.material3.OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier.weight(1f)
                    ) { Text("Share") }
                    androidx.compose.material3.TextButton(
                        onClick = onClear
                    ) { Text("Clear") }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
