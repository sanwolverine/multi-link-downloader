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
    onFetchLinks: (rawInput: String) -> Unit,
    onSubmitUrls: (urls: List<String>, customFileName: String?, algo: HashAlgorithm?, expectedHex: String?) -> Unit,
    onSubmitBatch: (urls: List<String>) -> Unit,
    onImportMetalink: (xml: String) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var urlsText by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var expectedHash by remember { mutableStateOf("") }
    var selectedAlgo by remember { mutableStateOf(defaultAlgo) }
    var inputMode by remember { mutableStateOf(0) } // 0 = Smart Grab, 1 = Mirrors, 2 = Batch, 3 = Metalink
    var metalinkXml by remember { mutableStateOf("") }

    val clipboardPreview = remember {
        runCatching {
            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()?.takeIf { com.mirrorpull.app.core.engine.UrlBatchExpander.containsHttpUrl(it) }
    }

    val expandedUrls = remember(urlsText) {
        com.mirrorpull.app.core.engine.UrlBatchExpander.expandInput(urlsText)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when (inputMode) {
                    1 -> "Add Mirror URLs"
                    2 -> "Batch Download"
                    3 -> "Import Metalink (.meta4)"
                    else -> "LinkGrabber (Auto-Fetch)"
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = inputMode == 0,
                        onClick = { inputMode = 0 },
                        label = { Text("Grab") }
                    )
                    FilterChip(
                        selected = inputMode == 1,
                        onClick = { inputMode = 1 },
                        label = { Text("Mirrors") }
                    )
                    FilterChip(
                        selected = inputMode == 2,
                        onClick = { inputMode = 2 },
                        label = { Text("Batch") }
                    )
                    FilterChip(
                        selected = inputMode == 3,
                        onClick = { inputMode = 3 },
                        label = { Text(".meta4") }
                    )
                }

                if (inputMode == 3) {
                    OutlinedTextField(
                        value = metalinkXml,
                        onValueChange = { metalinkXml = it },
                        label = { Text("Paste .meta4 XML") },
                        minLines = 5,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    if (!clipboardPreview.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = {
                                val pasted = com.mirrorpull.app.core.engine.UrlBatchExpander.expandInput(clipboardPreview)
                                urlsText = if (pasted.isNotEmpty()) pasted.joinToString("\n") else clipboardPreview.trim()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Paste link from clipboard", maxLines = 1)
                        }
                    }
                    Text(
                        when (inputMode) {
                            0 -> "Paste any link (GitHub release, Archive.org, Pixeldrain, Google Drive, Dropbox, MediaFire, SourceForge, or webpage) — MirrorPull fetches the real download link(s) automatically like JDownloader 2."
                            2 -> "Each URL starts a separate download. Supports ranges like https://site.com/part[01-05].zip"
                            else -> "Paste one link, or multiple mirror links (one per line) for the same file."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = urlsText,
                        onValueChange = { urlsText = it },
                        label = { Text(if (inputMode == 0) "Page or Download URL(s)" else "Download URL(s)") },
                        placeholder = {
                            Text(
                                when (inputMode) {
                                    0 -> "https://github.com/owner/repo/releases\nor any file/page URL"
                                    2 -> "https://example.com/file[01-05].zip"
                                    else -> "https://mirror1.example/file.zip\nhttps://mirror2.example/file.zip"
                                }
                            )
                        },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (expandedUrls.size > 1) {
                        StatusPill(
                            text = when (inputMode) {
                                0 -> "${expandedUrls.size} URL(s) to scan"
                                2 -> "${expandedUrls.size} files ready"
                                else -> "${expandedUrls.size} mirrors ready"
                            },
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (inputMode == 1) {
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
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when (inputMode) {
                        3 -> if (metalinkXml.isNotBlank()) {
                            onImportMetalink(metalinkXml)
                            onDismiss()
                        }
                        2 -> if (expandedUrls.isNotEmpty()) {
                            onSubmitBatch(expandedUrls)
                            onDismiss()
                        }
                        1 -> if (expandedUrls.isNotEmpty()) {
                            onSubmitUrls(
                                expandedUrls,
                                fileName.trim().ifBlank { null },
                                if (expectedHash.isNotBlank()) selectedAlgo else null,
                                expectedHash.trim().ifBlank { null }
                            )
                            onDismiss()
                        }
                        else -> if (urlsText.isNotBlank()) {
                            onFetchLinks(urlsText)
                            onDismiss()
                        }
                    }
                }
            ) {
                Text(
                    when (inputMode) {
                        3 -> "Import"
                        2 -> "Queue (${expandedUrls.size.coerceAtLeast(1)})"
                        1 -> "Download"
                        else -> "Fetch Links"
                    }
                )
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
