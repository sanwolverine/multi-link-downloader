package com.mirrorpull.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MatchConfidence
import com.mirrorpull.app.core.service.PendingMirrorPrompt
import com.mirrorpull.app.ui.components.Formatters
import com.mirrorpull.app.ui.components.StatusPill

@Composable
fun AddDownloadDialog(
    defaultAlgo: HashAlgorithm,
    onDismiss: () -> Unit,
    onSubmitUrls: (urls: List<String>, customFileName: String?, algo: HashAlgorithm?, expectedHex: String?) -> Unit,
    onImportMetalink: (xml: String) -> Unit
) {
    var urlsText by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var expectedHash by remember { mutableStateOf("") }
    var selectedAlgo by remember { mutableStateOf(defaultAlgo) }
    var showMetalinkMode by remember { mutableStateOf(false) }
    var metalinkXml by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (showMetalinkMode) "Import Metalink (.meta4)" else "Add Download / Mirrors")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !showMetalinkMode,
                        onClick = { showMetalinkMode = false },
                        label = { Text("URL(s)") }
                    )
                    FilterChip(
                        selected = showMetalinkMode,
                        onClick = { showMetalinkMode = true },
                        label = { Text("Metalink XML") }
                    )
                }

                if (showMetalinkMode) {
                    OutlinedTextField(
                        value = metalinkXml,
                        onValueChange = { metalinkXml = it },
                        label = { Text("Paste .meta4 XML") },
                        minLines = 5,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text(
                        "Paste one link, or multiple mirror links (one per line) for the same file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = urlsText,
                        onValueChange = { urlsText = it },
                        label = { Text("Download URL(s)") },
                        placeholder = { Text("https://mirror1.example/file.zip\nhttps://mirror2.example/file.zip") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = fileName,
                        onValueChange = { fileName = it },
                        label = { Text("File name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = expectedHash,
                        onValueChange = { expectedHash = it },
                        label = { Text("Expected checksum (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (expectedHash.isNotBlank()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HashAlgorithm.entries.forEach { algo ->
                                FilterChip(
                                    selected = selectedAlgo == algo,
                                    onClick = { selectedAlgo = algo },
                                    label = { Text(algo.displayName) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (showMetalinkMode) {
                        if (metalinkXml.isNotBlank()) {
                            onImportMetalink(metalinkXml)
                            onDismiss()
                        }
                    } else {
                        val urls = urlsText.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
                        if (urls.isNotEmpty()) {
                            onSubmitUrls(
                                urls,
                                fileName.trim().ifBlank { null },
                                if (expectedHash.isNotBlank()) selectedAlgo else null,
                                expectedHash.trim().ifBlank { null }
                            )
                            onDismiss()
                        }
                    }
                }
            ) {
                Text(if (showMetalinkMode) "Import" else "Download")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun MirrorMatchDialog(
    prompt: PendingMirrorPrompt.MatchFound,
    onMerge: (targetTaskId: Long) -> Unit,
    onCreateSeparate: () -> Unit,
    onDismiss: () -> Unit
) {
    val best = prompt.matches.first()
    val badgeColor = when (best.confidence) {
        MatchConfidence.EXACT_DIGEST, MatchConfidence.EXACT_FINGERPRINT -> Color(0xFF10B981)
        MatchConfidence.SIZE_AND_NAME -> Color(0xFF0EA5E9)
        else -> Color(0xFFF59E0B)
    }
    val badgeLabel = when (best.confidence) {
        MatchConfidence.EXACT_DIGEST -> "Exact Digest Match"
        MatchConfidence.EXACT_FINGERPRINT -> "Fingerprint Verified"
        MatchConfidence.SIZE_AND_NAME -> "Size + Name Match"
        MatchConfidence.SIZE_ONLY -> "Size Only Match"
        MatchConfidence.NO_MATCH -> "No Match"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Matching File Found!") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusPill(badgeLabel, badgeColor)
                Text(
                    "New mirror from ${prompt.probe.host} matches an existing download:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(best.targetFileName, fontWeight = FontWeight.SemiBold)
                        Text(
                            Formatters.bytes(prompt.probe.totalBytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        best.reasons.forEach { reason ->
                            Text("• $reason", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(
                    "Merging uses both servers in parallel to speed up the download.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = { onMerge(best.targetTaskId) }) {
                Text("Merge as Mirror")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onCreateSeparate) {
                Text("Download Separately")
            }
        }
    )
}
