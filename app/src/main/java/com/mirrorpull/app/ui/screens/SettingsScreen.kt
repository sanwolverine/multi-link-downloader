package com.mirrorpull.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.SystemUpdate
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mirrorpull.app.BuildConfig
import com.mirrorpull.app.core.engine.HostConnectionRule
import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.AppThemeMode
import com.mirrorpull.app.core.model.AutoMatchMode
import com.mirrorpull.app.core.model.ByteProbeMode
import com.mirrorpull.app.core.model.DuplicatePolicy
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.service.BatteryOptimizationHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    dualNetworkStatus: com.mirrorpull.app.core.engine.DualNetworkStatus,
    hostRules: List<HostConnectionRule>,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onSetHostLimit: (host: String, maxConnections: Int) -> Unit,
    onRemoveHostLimit: (host: String) -> Unit,
    onCheckForUpdate: () -> Unit,
    logErrorCount: Int = 0,
    onOpenLogs: () -> Unit = {}
) {
    val ctx = LocalContext.current
    var showAddHostDialog by remember { mutableStateOf(false) }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                ctx.contentResolver.takePersistableUriPermission(uri, flags)
            }
            onUpdate { it.copy(customDownloadTreeUri = uri.toString()) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Settings", fontWeight = FontWeight.Bold) })
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "mirror") {
                SettingsSection("Mirror & Matching Engine") {
                    Text("Auto-match behavior", style = MaterialTheme.typography.labelMedium)
                    ChipSelector(
                        items = AutoMatchMode.entries,
                        selected = settings.autoMatchMode,
                        label = { it.label },
                        onSelect = { mode -> onUpdate { it.copy(autoMatchMode = mode) } }
                    )
                    Text("Byte-probe fingerprint sample", style = MaterialTheme.typography.labelMedium)
                    ChipSelector(
                        items = ByteProbeMode.entries,
                        selected = settings.byteProbeMode,
                        label = { it.label },
                        onSelect = { mode -> onUpdate { it.copy(byteProbeMode = mode) } }
                    )
                    SwitchRow(
                        title = "Ignore filename difference if fingerprint matches",
                        subtitle = "Allows merging renamed mirrors hosting the exact same bytes",
                        checked = settings.ignoreNameDiffOnFingerprint,
                        onCheckedChange = { v -> onUpdate { it.copy(ignoreNameDiffOnFingerprint = v) } }
                    )
                    SwitchRow(
                        title = "Auto-quarantine mismatched mirrors",
                        subtitle = "Drops bad mirrors and re-queues chunks on healthy mirrors",
                        checked = settings.autoQuarantineBadMirror,
                        onCheckedChange = { v -> onUpdate { it.copy(autoQuarantineBadMirror = v) } }
                    )
                    SwitchRow(
                        title = "Cross-mirror sample verification",
                        subtitle = "Spot-check downloaded chunks against another healthy mirror",
                        checked = settings.boundaryOverlapCheckEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(boundaryOverlapCheckEnabled = v) } }
                    )
                }
            }

            item(key = "engine") {
                SettingsSection("Engine & Performance") {
                    SliderRow(
                        title = "Max simultaneous downloads",
                        value = settings.maxConcurrentDownloads,
                        range = 1f..8f,
                        valueLabel = "${settings.maxConcurrentDownloads}",
                        onValueChange = { v -> onUpdate { it.copy(maxConcurrentDownloads = v) } }
                    )
                    SliderRow(
                        title = "Total connections per file",
                        value = settings.maxTotalConnectionsPerFile,
                        range = 1f..32f,
                        valueLabel = "${settings.maxTotalConnectionsPerFile}",
                        onValueChange = { v -> onUpdate { it.copy(maxTotalConnectionsPerFile = v) } }
                    )
                    SliderRow(
                        title = "Max connections per mirror",
                        value = settings.maxConnectionsPerMirror,
                        range = 1f..16f,
                        valueLabel = "${settings.maxConnectionsPerMirror}",
                        onValueChange = { v -> onUpdate { it.copy(maxConnectionsPerMirror = v) } }
                    )
                    SliderRow(
                        title = "Stalled connection rescue (seconds)",
                        value = settings.stallTimeoutSec,
                        range = 2f..20f,
                        valueLabel = "${settings.stallTimeoutSec}s",
                        onValueChange = { v -> onUpdate { it.copy(stallTimeoutSec = v) } }
                    )
                    SliderRow(
                        title = "Chunk size (MB, 0 = Auto)",
                        value = settings.chunkSizeMb,
                        range = 0f..8f,
                        valueLabel = if (settings.chunkSizeMb == 0) "Auto (Equal Parts)" else "${settings.chunkSizeMb} MB",
                        onValueChange = { v -> onUpdate { it.copy(chunkSizeMb = v) } }
                    )
                    SliderRow(
                        title = "Global speed limit (KB/s, 0 = Unlimited)",
                        value = settings.globalSpeedLimitKbps / 512,
                        range = 0f..40f,
                        valueLabel = if (settings.globalSpeedLimitKbps == 0) "Unlimited" else "${settings.globalSpeedLimitKbps} KB/s",
                        onValueChange = { step -> onUpdate { it.copy(globalSpeedLimitKbps = step * 512) } }
                    )
                    SliderRow(
                        title = "Retries per mirror error",
                        value = settings.retryCount,
                        range = 1f..12f,
                        valueLabel = "${settings.retryCount}",
                        onValueChange = { v -> onUpdate { it.copy(retryCount = v) } }
                    )
                    SwitchRow(
                        title = "Dynamic work stealing & tail splitting",
                        subtitle = "Fast mirrors split & finish remaining chunks at 99%",
                        checked = settings.dynamicWorkStealing,
                        onCheckedChange = { v -> onUpdate { it.copy(dynamicWorkStealing = v) } }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Per-host connection limits", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Auto-learned on HTTP 429/503 or set manually (supports *.host.com)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { showAddHostDialog = true }) {
                            Text("Add")
                        }
                    }
                    if (hostRules.isEmpty()) {
                        Text(
                            "No host exceptions learned yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        hostRules.forEach { rule ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${rule.host} → max ${rule.maxConnections}${if (rule.isAuto) " (auto)" else ""}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                IconButton(onClick = { onRemoveHostLimit(rule.host) }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Remove rule")
                                }
                            }
                        }
                    }
                }
            }

            item(key = "network") {
                SettingsSection("Network & Proxy") {
                    SwitchRow(
                        title = "Wi-Fi + Mobile Data Boost (No root)",
                        subtitle = "Combines both connections simultaneously using parallel HTTP Range chunks",
                        checked = settings.dualNetworkEnabled,
                        onCheckedChange = { v ->
                            onUpdate { s ->
                                if (v) s.copy(dualNetworkEnabled = true, wifiOnly = false)
                                else s.copy(dualNetworkEnabled = false)
                            }
                        }
                    )
                    if (settings.dualNetworkEnabled) {
                        val badgeColor = when {
                            dualNetworkStatus.isBonded -> androidx.compose.ui.graphics.Color(0xFF10B981)
                            dualNetworkStatus.wifiAvailable || dualNetworkStatus.cellularAvailable -> androidx.compose.ui.graphics.Color(0xFF0EA5E9)
                            else -> androidx.compose.ui.graphics.Color(0xFFF59E0B)
                        }
                        com.mirrorpull.app.ui.components.StatusPill(
                            text = dualNetworkStatus.note ?: "Ready — will bond Wi-Fi + Mobile Data on next download",
                            color = badgeColor
                        )
                        Text(
                            "Tip: Keep Mobile Data turned ON in Quick Settings. On some phones, enable \"Mobile data always active\" in Developer Options so Android keeps both radios awake.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SwitchRow(
                        title = "Wi-Fi only",
                        subtitle = "Pause downloads on metered mobile data",
                        checked = settings.wifiOnly,
                        onCheckedChange = { v ->
                            onUpdate { s ->
                                if (v) s.copy(wifiOnly = true, dualNetworkEnabled = false)
                                else s.copy(wifiOnly = false)
                            }
                        }
                    )
                    SwitchRow(
                        title = "Enforce Accept-Encoding: identity",
                        subtitle = "Prevents gzip compression from breaking byte-range offsets",
                        checked = settings.enforceIdentityEncoding,
                        onCheckedChange = { v -> onUpdate { it.copy(enforceIdentityEncoding = v) } }
                    )
                    var proxyHost by remember(settings.proxyHost) { mutableStateOf(settings.proxyHost) }
                    var proxyPort by remember(settings.proxyPort) {
                        mutableStateOf(if (settings.proxyPort > 0) settings.proxyPort.toString() else "")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = proxyHost,
                            onValueChange = {
                                proxyHost = it
                                onUpdate { s -> s.copy(proxyHost = it) }
                            },
                            label = { Text("HTTP Proxy host") },
                            singleLine = true,
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = proxyPort,
                            onValueChange = { raw ->
                                proxyPort = raw.filter(Char::isDigit)
                                onUpdate { s -> s.copy(proxyPort = proxyPort.toIntOrNull() ?: 0) }
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            item(key = "storage") {
                val customLabel = remember(settings.customDownloadTreeUri) {
                    if (settings.customDownloadTreeUri.isBlank()) {
                        "Public Downloads/MirrorPull (default)"
                    } else {
                        runCatching {
                            DocumentFile.fromTreeUri(ctx, Uri.parse(settings.customDownloadTreeUri))?.name
                        }.getOrNull() ?: settings.customDownloadTreeUri
                    }
                }

                SettingsSection("Storage & Files") {
                    Text("Download location", style = MaterialTheme.typography.labelMedium)
                    Text(
                        customLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { safFolderLauncher.launch(null) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("SD Card / Folder")
                        }
                        if (settings.customDownloadTreeUri.isNotBlank()) {
                            TextButton(onClick = { onUpdate { it.copy(customDownloadTreeUri = "") } }) {
                                Text("Reset")
                            }
                        }
                    }

                    Text("Duplicate file policy", style = MaterialTheme.typography.labelMedium)
                    ChipSelector(
                        items = DuplicatePolicy.entries,
                        selected = settings.duplicatePolicy,
                        label = { it.label },
                        onSelect = { p -> onUpdate { it.copy(duplicatePolicy = p) } }
                    )
                    SwitchRow(
                        title = "Auto-categorize folders",
                        subtitle = "Sort into Video, Archives, Documents, APKs, Audio",
                        checked = settings.autoCategorize,
                        onCheckedChange = { v -> onUpdate { it.copy(autoCategorize = v) } }
                    )
                    SwitchRow(
                        title = "Pre-allocate disk space",
                        subtitle = "Reduces fragmentation and catches low-disk early",
                        checked = settings.preallocateSpace,
                        onCheckedChange = { v -> onUpdate { it.copy(preallocateSpace = v) } }
                    )
                }
            }

            item(key = "integrity") {
                SettingsSection("Integrity & Checksums") {
                    Text("Default hash algorithm", style = MaterialTheme.typography.labelMedium)
                    ChipSelector(
                        items = HashAlgorithm.entries,
                        selected = settings.defaultHashAlgorithm,
                        label = { it.displayName },
                        onSelect = { algo -> onUpdate { it.copy(defaultHashAlgorithm = algo) } }
                    )
                    SwitchRow(
                        title = "Auto-verify on completion",
                        subtitle = "Compute/verify checksum right after download finishes",
                        checked = settings.autoVerifyChecksum,
                        onCheckedChange = { v -> onUpdate { it.copy(autoVerifyChecksum = v) } }
                    )
                    SwitchRow(
                        title = "Save checksum receipt file",
                        subtitle = "Writes a .sha256/.md5 file beside completed downloads",
                        checked = settings.saveChecksumReceipt,
                        onCheckedChange = { v -> onUpdate { it.copy(saveChecksumReceipt = v) } }
                    )
                }
            }

            item(key = "browser") {
                SettingsSection("Built-in Browser & Grabber") {
                    SwitchRow(
                        title = "Ad & popup host blocker",
                        checked = settings.browserAdBlockEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(browserAdBlockEnabled = v) } }
                    )
                    SwitchRow(
                        title = "Desktop mode by default",
                        checked = settings.browserDesktopMode,
                        onCheckedChange = { v -> onUpdate { it.copy(browserDesktopMode = v) } }
                    )
                    SwitchRow(
                        title = "Sniff downloadable media & archives",
                        checked = settings.browserSniffMedia,
                        onCheckedChange = { v -> onUpdate { it.copy(browserSniffMedia = v) } }
                    )
                    SwitchRow(
                        title = "Clear browser cache & cookies on exit",
                        checked = settings.browserClearOnExit,
                        onCheckedChange = { v -> onUpdate { it.copy(browserClearOnExit = v) } }
                    )
                }
            }

            item(key = "alerts") {
                val lifecycleOwner = LocalLifecycleOwner.current
                var ignoringBatteryOpt by remember {
                    mutableStateOf(BatteryOptimizationHelper.isIgnoringBatteryOptimizations(ctx))
                }
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            ignoringBatteryOpt = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(ctx)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                SettingsSection("Battery & Notifications") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Battery optimization", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (ignoringBatteryOpt) "Unrestricted (recommended for background downloads)"
                                else "Optimized — Android may pause downloads in background",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ignoringBatteryOpt) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                            )
                        }
                        if (!ignoringBatteryOpt) {
                            OutlinedButton(
                                onClick = { BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(ctx) }
                            ) {
                                Text("Disable")
                            }
                        }
                    }
                    SwitchRow(
                        title = "Download only while charging",
                        checked = settings.chargingOnly,
                        onCheckedChange = { v -> onUpdate { it.copy(chargingOnly = v) } }
                    )
                    SwitchRow(
                        title = "Pause on low battery (<15%)",
                        checked = settings.pauseOnLowBattery,
                        onCheckedChange = { v -> onUpdate { it.copy(pauseOnLowBattery = v) } }
                    )
                    SwitchRow(
                        title = "Notify when download completes",
                        checked = settings.notifyOnComplete,
                        onCheckedChange = { v -> onUpdate { it.copy(notifyOnComplete = v) } }
                    )
                }
            }

            item(key = "appearance") {
                SettingsSection("Appearance & Updates") {
                    Text("Theme", style = MaterialTheme.typography.labelMedium)
                    ChipSelector(
                        items = AppThemeMode.entries,
                        selected = settings.themeMode,
                        label = { it.label },
                        onSelect = { m -> onUpdate { it.copy(themeMode = m) } }
                    )
                    SwitchRow(
                        title = "Dynamic Material You colors",
                        checked = settings.dynamicColor,
                        onCheckedChange = { v -> onUpdate { it.copy(dynamicColor = v) } }
                    )
                    SwitchRow(
                        title = "Check for updates on startup",
                        subtitle = "Checks GitHub Releases (sanwolverine/multi-link-downloader)",
                        checked = settings.autoCheckUpdates,
                        onCheckedChange = { v -> onUpdate { it.copy(autoCheckUpdates = v) } }
                    )
                    OutlinedButton(
                        onClick = onCheckForUpdate,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.SystemUpdate, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Check for Updates")
                    }
                    Text(
                        "MirrorPull v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\nMulti-Mirror Segmented Downloader • Zero telemetry",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onOpenLogs,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (logErrorCount > 0) "Diagnostic Logs ($logErrorCount error/warning)"
                            else "Diagnostic Logs"
                        )
                    }
                }
            }
        }
    }

    if (showAddHostDialog) {
        var host by remember { mutableStateOf("") }
        var maxConn by remember { mutableIntStateOf(1) }
        AlertDialog(
            onDismissRequest = { showAddHostDialog = false },
            title = { Text("Add Host Connection Limit") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("Host (e.g. *.example.com)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    SliderRow(
                        title = "Max connections",
                        value = maxConn,
                        range = 1f..16f,
                        valueLabel = "$maxConn",
                        onValueChange = { maxConn = it }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (host.isNotBlank()) {
                        onSetHostLimit(host, maxConn)
                        showAddHostDialog = false
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddHostDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderRow(
    title: String,
    value: Int,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onValueChange: (Int) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.toFloat().coerceIn(range.start, range.endInclusive),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = range
        )
    }
}

@Composable
private fun <T> ChipSelector(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items) { item ->
            FilterChip(
                selected = item == selected,
                onClick = { onSelect(item) },
                label = { Text(label(item)) }
            )
        }
    }
}
