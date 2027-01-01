package com.mirrorpull.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.service.DownloadCoordinator
import com.mirrorpull.app.ui.components.Formatters
import com.mirrorpull.app.ui.components.StatusPill

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkGrabberSheet(
    state: DownloadCoordinator.LinkGrabberState,
    onToggleSelect: (String) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onDownloadSelected: () -> Unit,
    onMergeSelected: () -> Unit,
    onOpenInBrowser: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var categoryFilter by remember { mutableStateOf<FileCategory?>(null) }
    val allFiles = state.allFiles
    val visibleFiles = remember(allFiles, categoryFilter) {
        if (categoryFilter == null) allFiles else allFiles.filter { it.category == categoryFilter }
    }
    val selectedCount = state.selectedUrls.count { url -> allFiles.any { it.url == url } }
    val browserHints = remember(state.results) { state.results.filter { it.requiresBrowser } }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("LinkGrabber", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                if (allFiles.isNotEmpty()) {
                    TextButton(onClick = { onSelectAll(selectedCount < allFiles.size) }) {
                        Text(if (selectedCount < allFiles.size) "Select All" else "Clear All")
                    }
                }
            }

            if (state.isScanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    state.statusText ?: "Fetching download links…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else if (!state.statusText.isNullOrBlank()) {
                Text(
                    state.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (allFiles.size > 1) {
                val presentCategories = allFiles.map { it.category }.distinct()
                if (presentCategories.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = categoryFilter == null,
                                onClick = { categoryFilter = null },
                                label = { Text("All (${allFiles.size})") }
                            )
                        }
                        items(presentCategories) { cat ->
                            val cnt = allFiles.count { it.category == cat }
                            FilterChip(
                                selected = categoryFilter == cat,
                                onClick = { categoryFilter = cat },
                                label = { Text("${cat.label} ($cnt)") }
                            )
                        }
                    }
                }
            }

            if (!state.isScanning && visibleFiles.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.height(280.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visibleFiles, key = { it.url }) { file ->
                        val isChecked = file.url in state.selectedUrls
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isChecked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleSelect(file.url) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { onToggleSelect(file.url) }
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        file.fileName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        StatusPill(file.hosterName, MaterialTheme.colorScheme.primary)
                                        if (file.sizeBytes > 0L) {
                                            Text(
                                                Formatters.bytes(file.sizeBytes),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (file.expectedAlgo != null && !file.expectedHex.isNullOrBlank()) {
                                            Icon(
                                                Icons.Rounded.VerifiedUser,
                                                contentDescription = "Checksum available",
                                                tint = Color(0xFF10B981),
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        file.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!state.isScanning && browserHints.isNotEmpty()) {
                val hint = browserHints.first()
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFF59E0B).copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                hint.note ?: "Needs browser verification",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        OutlinedButton(onClick = { onOpenInBrowser(hint.inputUrl) }) {
                            Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Open")
                        }
                    }
                }
            }

            if (!state.isScanning && allFiles.isNotEmpty()) {
                val selectedFiles = allFiles.filter { it.url in state.selectedUrls }
                val knownSelectedBytes = selectedFiles.filter { it.sizeBytes > 0L }.sumOf { it.sizeBytes }
                val unknownCount = selectedFiles.count { it.sizeBytes <= 0L }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = buildString {
                            append("Selected: ${selectedFiles.size} file(s)")
                            if (knownSelectedBytes > 0L) append(" • ${Formatters.bytes(knownSelectedBytes)}")
                            if (unknownCount > 0) append(" (+$unknownCount unknown size)")
                            if (selectedCount >= 2) append(" — tap Merge Mirrors if they are the same file")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedCount >= 2) {
                        OutlinedButton(
                            onClick = onMergeSelected,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Merge Mirrors", maxLines = 1)
                        }
                    }
                    Button(
                        enabled = selectedCount > 0,
                        onClick = onDownloadSelected,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Download ($selectedCount)", maxLines = 1)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
