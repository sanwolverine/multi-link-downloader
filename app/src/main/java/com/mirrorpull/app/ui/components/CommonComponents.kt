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
fun VerificationChip(status: VerificationStatus) {
    when (status) {
        VerificationStatus.VERIFIED -> StatusPill("Verified", Color(0xFF10B981))
        VerificationStatus.MISMATCH -> StatusPill("Hash Mismatch", Color(0xFFEF4444))
        VerificationStatus.VERIFYING -> StatusPill("Verifying…", Color(0xFF0EA5E9))
        VerificationStatus.ERROR -> StatusPill("Verify Error", Color(0xFFF59E0B))
        VerificationStatus.NONE -> Unit
    }
}
