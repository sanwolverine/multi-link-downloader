package com.mirrorpull.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.mirrorpull.app.ui.components.StatusPill

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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

    // Clean collapsible sections: everyday controls first, complex power-user settings tucked in Advanced
    var expandedDownloads by remember { mutableStateOf(true) }
    var expandedStorage by remember { mutableStateOf(false) }
    var expandedBrowser by remember { mutableStateOf(false) }
    var expandedMirrors by remember { mutableStateOf(false) }
    var expandedAdvanced by remember { mutableStateOf(false) }
    var expandedApp by remember { mutableStateOf(false) }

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
            TopAppBar(
                title = {
                    Column {
                        Text("Settings", fontWeight = FontWeight.Bold)
                        Text(
                            "Tap any section to customize • Complex options are under Advanced",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. DOWNLOADS & SPEED (Everyday)
            item(key = "downloads") {
                CollapsibleSettingsCard(
                    title = "Downloads & Speed",
                    subtitle = "Speed presets, connections, Wi-Fi + Mobile Data boost, limits",
                    icon = Icons.Rounded.Speed,
                    iconTint = Color(0xFF0EA5E9),
                    expanded = expandedDownloads,
                    onToggle = { expandedDownloads = !expandedDownloads }
                ) {
                    SectionHint("Controls how fast MirrorPull downloads files and which networks it is allowed to use.")

                    Text("Quick speed preset", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val isBalanced = settings.maxTotalConnectionsPerFile == 8 && settings.maxConnectionsPerMirror == 4
                        val isFast = settings.maxTotalConnectionsPerFile == 16 && settings.maxConnectionsPerMirror == 8
                        val isMax = settings.maxTotalConnectionsPerFile == 32 && settings.maxConnectionsPerMirror == 16
                        FilterChip(
                            selected = isBalanced,
                            onClick = { onUpdate { it.copy(maxTotalConnectionsPerFile = 8, maxConnectionsPerMirror = 4) } },
                            label = { Text("Balanced (8/4)") }
                        )
                        FilterChip(
                            selected = isFast,
                            onClick = { onUpdate { it.copy(maxTotalConnectionsPerFile = 16, maxConnectionsPerMirror = 8) } },
                            label = { Text("Fast (16/8)") }
                        )
                        FilterChip(
                            selected = isMax,
                            onClick = { onUpdate { it.copy(maxTotalConnectionsPerFile = 32, maxConnectionsPerMirror = 16) } },
                            label = { Text("Max (32/16)") }
                        )
                    }

                    SliderRow(
                        title = "Simultaneous downloads",
                        subtitle = "How many files download at the same time (others wait in queue)",
                        value = settings.maxConcurrentDownloads,
                        range = 1f..8f,
                        valueLabel = "${settings.maxConcurrentDownloads}",
                        onValueChange = { v -> onUpdate { it.copy(maxConcurrentDownloads = v) } }
                    )
                    SliderRow(
                        title = "Total connections per file",
                        subtitle = "Higher numbers split files into more parallel streams for speed",
                        value = settings.maxTotalConnectionsPerFile,
                        range = 1f..32f,
                        valueLabel = "${settings.maxTotalConnectionsPerFile}",
                        onValueChange = { v -> onUpdate { it.copy(maxTotalConnectionsPerFile = v) } }
                    )
                    SliderRow(
                        title = "Max connections per mirror",
                        subtitle = "Limits connections sent to a single website so it won't block you",
                        value = settings.maxConnectionsPerMirror,
                        range = 1f..16f,
                        valueLabel = "${settings.maxConnectionsPerMirror}",
                        onValueChange = { v -> onUpdate { it.copy(maxConnectionsPerMirror = v) } }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    SwitchRow(
                        title = "Wi-Fi + Mobile Data Boost (No root)",
                        subtitle = "Splits chunks across both Wi-Fi and cellular simultaneously for extra speed",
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
                            dualNetworkStatus.isBonded -> Color(0xFF10B981)
                            dualNetworkStatus.wifiAvailable || dualNetworkStatus.cellularAvailable -> Color(0xFF0EA5E9)
                            else -> Color(0xFFF59E0B)
                        }
                        StatusPill(
                            text = dualNetworkStatus.note ?: "Ready — will bond Wi-Fi + Mobile Data on next download",
                            color = badgeColor
                        )
                        Text(
                            "Keep Mobile Data ON in Quick Settings. On some phones, enable \"Mobile data always active\" in Developer Options so Android keeps both radios awake.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SwitchRow(
                        title = "Wi-Fi only",
                        subtitle = "Automatically pauses downloads when switched to mobile data",
                        checked = settings.wifiOnly,
                        onCheckedChange = { v ->
                            onUpdate { s ->
                                if (v) s.copy(wifiOnly = true, dualNetworkEnabled = false)
                                else s.copy(wifiOnly = false)
                            }
                        }
                    )
                    SliderRow(
                        title = "Global speed limit",
                        subtitle = "Cap download speed so streaming or calls stay smooth (0 = Unlimited)",
                        value = settings.globalSpeedLimitKbps / 512,
                        range = 0f..40f,
                        valueLabel = if (settings.globalSpeedLimitKbps == 0) "Unlimited" else "${settings.globalSpeedLimitKbps} KB/s",
                        onValueChange = { step -> onUpdate { it.copy(globalSpeedLimitKbps = step * 512) } }
                    )
                }
            }

            // 2. STORAGE & FILES (Everyday)
            item(key = "storage") {
                val customLabel = remember(settings.customDownloadTreeUri) {
                    if (settings.customDownloadTreeUri.isBlank()) {
                        "Downloads/MirrorPull (direct, zero-copy)"
                    } else {
                        runCatching {
                            DocumentFile.fromTreeUri(ctx, Uri.parse(settings.customDownloadTreeUri))?.name
                        }.getOrNull() ?: settings.customDownloadTreeUri
                    }
                }

                CollapsibleSettingsCard(
                    title = "Storage & Files",
                    subtitle = customLabel,
                    icon = Icons.Rounded.FolderOpen,
                    iconTint = Color(0xFF10B981),
                    expanded = expandedStorage,
                    onToggle = { expandedStorage = !expandedStorage }
                ) {
                    SectionHint("Android 10+ downloads directly to Downloads/MirrorPull using only 1x disk space with no final copy.")

                    Text("Default download folder", style = MaterialTheme.typography.labelMedium)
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
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Choose SD / USB / Folder")
                        }
                        if (settings.customDownloadTreeUri.isNotBlank()) {
                            TextButton(onClick = { onUpdate { it.copy(customDownloadTreeUri = "") } }) {
                                Text("Reset")
                            }
                        }
                    }

                    Text("When a filename already exists", style = MaterialTheme.typography.labelMedium)
                    FlowChipSelector(
                        items = DuplicatePolicy.entries,
                        selected = settings.duplicatePolicy,
                        label = { it.label },
                        onSelect = { p -> onUpdate { it.copy(duplicatePolicy = p) } }
                    )
                    SwitchRow(
                        title = "Auto-sort into category folders",
                        subtitle = "Places files into Video, Archives, Documents, Apps, or Audio folders",
                        checked = settings.autoCategorize,
                        onCheckedChange = { v -> onUpdate { it.copy(autoCategorize = v) } }
                    )
                }
            }

            // 3. BROWSER & NOTIFICATIONS (Everyday)
            item(key = "browser") {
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

                CollapsibleSettingsCard(
                    title = "Browser & Notifications",
                    subtitle = "AdBlock, link grabbing, background reliability, alerts",
                    icon = Icons.Rounded.Language,
                    iconTint = Color(0xFF8B5CF6),
                    expanded = expandedBrowser,
                    onToggle = { expandedBrowser = !expandedBrowser }
                ) {
                    SectionHint("Customize the built-in browser and prevent Android from killing long background downloads.")

                    SwitchRow(
                        title = "Ad & tracker blocker",
                        subtitle = "Blocks common ad and redirect domains inside the built-in browser",
                        checked = settings.browserAdBlockEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(browserAdBlockEnabled = v) } }
                    )
                    SwitchRow(
                        title = "Desktop mode by default",
                        subtitle = "Requests desktop pages when opening new tabs",
                        checked = settings.browserDesktopMode,
                        onCheckedChange = { v -> onUpdate { it.copy(browserDesktopMode = v) } }
                    )
                    SwitchRow(
                        title = "Auto-detect downloadable files",
                        subtitle = "Catches videos, audio, and archive links automatically as you browse",
                        checked = settings.browserSniffMedia,
                        onCheckedChange = { v -> onUpdate { it.copy(browserSniffMedia = v) } }
                    )
                    SwitchRow(
                        title = "Clear cache & cookies on exit",
                        subtitle = "Wipes browsing cache and cookies whenever MirrorPull closes",
                        checked = settings.browserClearOnExit,
                        onCheckedChange = { v -> onUpdate { it.copy(browserClearOnExit = v) } }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Battery optimization", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (ignoringBatteryOpt) "Unrestricted — safe for long background downloads"
                                else "Restricted — Android may pause downloads when the screen is off",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ignoringBatteryOpt) Color(0xFF10B981) else MaterialTheme.colorScheme.error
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
                        subtitle = "Holds queued downloads until the phone is plugged in",
                        checked = settings.chargingOnly,
                        onCheckedChange = { v -> onUpdate { it.copy(chargingOnly = v) } }
                    )
                    SwitchRow(
                        title = "Pause on low battery (<15%)",
                        subtitle = "Protects battery by pausing active downloads under 15%",
                        checked = settings.pauseOnLowBattery,
                        onCheckedChange = { v -> onUpdate { it.copy(pauseOnLowBattery = v) } }
                    )
                    SwitchRow(
                        title = "Notify when complete",
                        subtitle = "Shows a notification once a download finishes and verifies",
                        checked = settings.notifyOnComplete,
                        onCheckedChange = { v -> onUpdate { it.copy(notifyOnComplete = v) } }
                    )
                }
            }

            // 4. MIRRORS & INTEGRITY (Everyday)
            item(key = "mirrors") {
                CollapsibleSettingsCard(
                    title = "Mirrors & Verification",
                    subtitle = "Match identical files across sites and check integrity",
                    icon = Icons.Rounded.VerifiedUser,
                    iconTint = Color(0xFFF59E0B),
                    expanded = expandedMirrors,
                    onToggle = { expandedMirrors = !expandedMirrors }
                ) {
                    SectionHint("When you add the same file from multiple websites, MirrorPull merges them to boost speed and verifies every byte.")

                    Text("When a matching mirror link is detected", style = MaterialTheme.typography.labelMedium)
                    FlowChipSelector(
                        items = AutoMatchMode.entries,
                        selected = settings.autoMatchMode,
                        label = { it.label },
                        onSelect = { mode -> onUpdate { it.copy(autoMatchMode = mode) } }
                    )
                    Text("Default checksum algorithm", style = MaterialTheme.typography.labelMedium)
                    FlowChipSelector(
                        items = HashAlgorithm.entries,
                        selected = settings.defaultHashAlgorithm,
                        label = { it.displayName },
                        onSelect = { algo -> onUpdate { it.copy(defaultHashAlgorithm = algo) } }
                    )
                    SwitchRow(
                        title = "Auto-verify on completion",
                        subtitle = "Hashes finished files automatically (shows Verified if an expected hash matches)",
                        checked = settings.autoVerifyChecksum,
                        onCheckedChange = { v -> onUpdate { it.copy(autoVerifyChecksum = v) } }
                    )
                    SwitchRow(
                        title = "Auto-quarantine bad mirrors",
                        subtitle = "Automatically drops any mirror sending corrupted bytes and retries healthy ones",
                        checked = settings.autoQuarantineBadMirror,
                        onCheckedChange = { v -> onUpdate { it.copy(autoQuarantineBadMirror = v) } }
                    )
                    SwitchRow(
                        title = "Save checksum receipt file",
                        subtitle = "Writes a small .sha256/.md5 file next to completed downloads",
                        checked = settings.saveChecksumReceipt,
                        onCheckedChange = { v -> onUpdate { it.copy(saveChecksumReceipt = v) } }
                    )
                }
            }

            // 5. ADVANCED (Power User — Collapsed by default!)
            item(key = "advanced") {
                CollapsibleSettingsCard(
                    title = "Advanced",
                    subtitle = "Fingerprinting, chunk tuning, retries, host rules, HTTP proxy",
                    icon = Icons.Rounded.Tune,
                    iconTint = Color(0xFF64748B),
                    badge = "Power user",
                    expanded = expandedAdvanced,
                    onToggle = { expandedAdvanced = !expandedAdvanced }
                ) {
                    SectionHint("Defaults work well for almost all websites. Adjust these only if a server throttles connections or you need custom tuning.")

                    Text("Byte-probe fingerprint sample size", style = MaterialTheme.typography.labelMedium)
                    Text(
                        "Reads start, middle, and end chunks to prove two mirror URLs serve the exact same file before merging.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowChipSelector(
                        items = ByteProbeMode.entries,
                        selected = settings.byteProbeMode,
                        label = { it.label },
                        onSelect = { mode -> onUpdate { it.copy(byteProbeMode = mode) } }
                    )
                    SwitchRow(
                        title = "Ignore filename difference if fingerprint matches",
                        subtitle = "Merges renamed mirror files when their sampled bytes match identically",
                        checked = settings.ignoreNameDiffOnFingerprint,
                        onCheckedChange = { v -> onUpdate { it.copy(ignoreNameDiffOnFingerprint = v) } }
                    )
                    SwitchRow(
                        title = "Cross-mirror sample verification",
                        subtitle = "Spot-checks newly downloaded chunks against up to 2 healthy peer mirrors",
                        checked = settings.boundaryOverlapCheckEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(boundaryOverlapCheckEnabled = v) } }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    SliderRow(
                        title = "Chunk size (MB, 0 = Auto)",
                        subtitle = "Auto splits files into equal large parts for fewer HTTP round-trips",
                        value = settings.chunkSizeMb,
                        range = 0f..8f,
                        valueLabel = if (settings.chunkSizeMb == 0) "Auto (Equal)" else "${settings.chunkSizeMb} MB",
                        onValueChange = { v -> onUpdate { it.copy(chunkSizeMb = v) } }
                    )
                    SliderRow(
                        title = "Stalled connection rescue",
                        subtitle = "Drops quiet connections after this delay while other streams are flowing",
                        value = settings.stallTimeoutSec,
                        range = 2f..20f,
                        valueLabel = "${settings.stallTimeoutSec}s",
                        onValueChange = { v -> onUpdate { it.copy(stallTimeoutSec = v) } }
                    )
                    SliderRow(
                        title = "Retries per mirror error",
                        subtitle = "How many times to retry a failing mirror before pausing it",
                        value = settings.retryCount,
                        range = 1f..12f,
                        valueLabel = "${settings.retryCount}",
                        onValueChange = { v -> onUpdate { it.copy(retryCount = v) } }
                    )
                    SwitchRow(
                        title = "Dynamic work stealing & tail splitting",
                        subtitle = "Fast mirrors split slow remaining chunks at 95–99% so downloads finish sooner",
                        checked = settings.dynamicWorkStealing,
                        onCheckedChange = { v -> onUpdate { it.copy(dynamicWorkStealing = v) } }
                    )
                    SwitchRow(
                        title = "Enforce Accept-Encoding: identity",
                        subtitle = "Prevents gzip compression from shifting byte-range offsets",
                        checked = settings.enforceIdentityEncoding,
                        onCheckedChange = { v -> onUpdate { it.copy(enforceIdentityEncoding = v) } }
                    )
                    SwitchRow(
                        title = "Pre-allocate disk space",
                        subtitle = "Reserves the full file size upfront (can help reduce fragmentation)",
                        checked = settings.preallocateSpace,
                        onCheckedChange = { v -> onUpdate { it.copy(preallocateSpace = v) } }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Per-host connection limits", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Auto-learned on HTTP 429/503 or added manually (supports *.host.com)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { showAddHostDialog = true }) { Text("Add") }
                    }
                    if (hostRules.isEmpty()) {
                        Text(
                            "No host limits configured yet.",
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

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    Text("HTTP Proxy (optional)", style = MaterialTheme.typography.labelMedium)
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
                            label = { Text("Proxy host") },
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

            // 6. APPEARANCE, UPDATES & DIAGNOSTICS
            item(key = "app") {
                CollapsibleSettingsCard(
                    title = "Appearance, Updates & Logs",
                    subtitle = "v${BuildConfig.VERSION_NAME} • Theme, GitHub updates, diagnostic logs",
                    icon = Icons.Rounded.Palette,
                    iconTint = Color(0xFFEC4899),
                    badge = if (logErrorCount > 0) "$logErrorCount alerts" else null,
                    badgeColor = if (logErrorCount > 0) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary,
                    expanded = expandedApp,
                    onToggle = { expandedApp = !expandedApp }
                ) {
                    Text("Theme", style = MaterialTheme.typography.labelMedium)
                    FlowChipSelector(
                        items = AppThemeMode.entries,
                        selected = settings.themeMode,
                        label = { it.label },
                        onSelect = { m -> onUpdate { it.copy(themeMode = m) } }
                    )
                    SwitchRow(
                        title = "Dynamic Material You colors",
                        subtitle = "Matches app accents to your Android wallpaper palette",
                        checked = settings.dynamicColor,
                        onCheckedChange = { v -> onUpdate { it.copy(dynamicColor = v) } }
                    )
                    SwitchRow(
                        title = "Check for updates on startup",
                        subtitle = "Checks GitHub Releases (sanwolverine/multi-link-downloader)",
                        checked = settings.autoCheckUpdates,
                        onCheckedChange = { v -> onUpdate { it.copy(autoCheckUpdates = v) } }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onCheckForUpdate,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Check Updates", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onOpenLogs,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (logErrorCount > 0) "Logs ($logErrorCount)" else "Logs", maxLines = 1)
                        }
                    }
                    Text(
                        "MirrorPull v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) • Multi-Mirror Segmented Downloader • Zero telemetry",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                    Text(
                        "Use this if a server disconnects or rate-limits you with too many parallel streams.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
private fun CollapsibleSettingsCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconTint: Color,
    expanded: Boolean,
    onToggle: () -> Unit,
    badge: String? = null,
    badgeColor: Color = Color(0xFF64748B),
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = 1.dp,
            color = if (expanded) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(iconTint.copy(alpha = 0.16f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (!badge.isNullOrBlank()) {
                            StatusPill(badge, badgeColor)
                        }
                    }
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    content()
                }
            }
        }
    }
}

@Composable
private fun SectionHint(text: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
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
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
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
    subtitle: String? = null,
    value: Int,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onValueChange: (Int) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value.toFloat().coerceIn(range.start, range.endInclusive),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = range
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> FlowChipSelector(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items.forEach { item ->
            FilterChip(
                selected = item == selected,
                onClick = { onSelect(item) },
                label = { Text(label(item)) }
            )
        }
    }
}
