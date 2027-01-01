package com.mirrorpull.app.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.mirrorpull.app.core.engine.HttpHeaderUtils
import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.SniffedLink
import com.mirrorpull.app.core.service.RefreshMirrorRequest
import com.mirrorpull.app.core.storage.BrowserBookmarkEntity
import com.mirrorpull.app.core.storage.BrowserHistoryEntity
import com.mirrorpull.app.ui.components.Formatters
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
private const val PRIVATE_PROFILE_NAME = "mirrorpull_private"
private const val BG_TAB_IDLE_UNLOAD_MS = 5L * 60L * 1000L // 5 min idle releases background WebView

private class BrowserTab(
    val id: Int,
    val isPrivate: Boolean = false,
    initialUrl: String = "",
    initialTitle: String = if (isPrivate) "Private Tab" else "New Tab"
) {
    var url by mutableStateOf(initialUrl)
    var title by mutableStateOf(initialTitle)
    var progress by mutableIntStateOf(0)
    var isLoading by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var desktopMode by mutableStateOf(false)
    var lastActiveMs: Long = System.currentTimeMillis()
    var savedBundle: Bundle? = null
    @Volatile var cachedUrl: String = initialUrl
    @Volatile var cachedUserAgent: String = ""
}

private val AD_HOST_BLOCKLIST = setOf(
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "adservice.google.com",
    "popads.net",
    "popcash.net",
    "propellerads.com",
    "adnxs.com",
    "taboola.com",
    "outbrain.com"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    isVisible: Boolean,
    settings: AppSettings,
    bookmarks: List<BrowserBookmarkEntity>,
    history: List<BrowserHistoryEntity>,
    refreshRequest: RefreshMirrorRequest?,
    requestedBrowserUrl: String? = null,
    onRequestedBrowserUrlConsumed: () -> Unit = {},
    onCancelRefresh: () -> Unit,
    onRefreshCaptured: (url: String, headers: Map<String, String>) -> Unit,
    onGrabLink: (url: String, headers: Map<String, String>, fileName: String?) -> Unit,
    onAddBookmark: (title: String, url: String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onAddHistory: (title: String, url: String) -> Unit,
    onClearHistory: () -> Unit,
    onFullscreenChanged: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val tabs = remember {
        mutableStateListOf(
            BrowserTab(id = 1).apply { desktopMode = settings.browserDesktopMode }
        )
    }
    val webViews = remember { mutableStateMapOf<Int, WebView>() }
    var activeTabId by remember { mutableIntStateOf(1) }
    var nextTabId by remember { mutableIntStateOf(2) }
    val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    var addressInput by remember { mutableStateOf(activeTab.url) }
    var adBlockOn by remember { mutableStateOf(settings.browserAdBlockEnabled) }

    val sniffedLinks = remember { mutableStateListOf<SniffedLink>() }
    var showSniffedSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showTabsSheet by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showFindBar by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var sniffFilter by remember { mutableStateOf("ALL") } // ALL, VIDEO, AUDIO, FILES

    fun setFullscreen(enabled: Boolean) {
        isFullscreen = enabled
        onFullscreenChanged(enabled)
    }

    val supportsMultiProfile = remember {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }

    fun getCookieManagerForTab(tab: BrowserTab): CookieManager {
        if (tab.isPrivate && supportsMultiProfile) {
            runCatching {
                return ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE_NAME).cookieManager
            }
        }
        return CookieManager.getInstance()
    }

    fun clearPrivateProfileDataIfNoPrivateTabsLeft() {
        if (tabs.any { it.isPrivate }) return
        if (supportsMultiProfile) {
            runCatching {
                val store = ProfileStore.getInstance()
                store.getProfile(PRIVATE_PROFILE_NAME)?.let { profile ->
                    profile.cookieManager.removeAllCookies(null)
                    profile.webStorage.deleteAllData()
                }
                store.deleteProfile(PRIVATE_PROFILE_NAME)
            }
        }
    }

    fun captureHeaders(tab: BrowserTab, url: String, pageUrl: String, userAgent: String?): Map<String, String> = buildMap {
        if (!tab.isPrivate || supportsMultiProfile) {
            runCatching { getCookieManagerForTab(tab).getCookie(url) }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        }
        if (pageUrl.startsWith("http")) put("Referer", pageUrl)
        if (!userAgent.isNullOrBlank()) put("User-Agent", userAgent)
    }

    fun handleDetectedDownload(
        tab: BrowserTab,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long
    ) {
        val pageUrl = tab.cachedUrl.ifBlank { tab.url }
        val headers = captureHeaders(tab, url, pageUrl, userAgent ?: tab.cachedUserAgent.ifBlank { null })
        if (refreshRequest != null) {
            onRefreshCaptured(url, headers)
            return
        }
        val fileName = HttpHeaderUtils.extractFileName(contentDisposition, url)
        val link = SniffedLink(url, fileName, mimeType, contentLength, headers, pageUrl, isPrivate = tab.isPrivate)
        if (sniffedLinks.none { it.url == url }) {
            sniffedLinks.add(0, link)
        }
        showSniffedSheet = true
    }

    fun getOrCreateWebView(tab: BrowserTab): WebView {
        webViews[tab.id]?.let { return it }
        return createBrowserWebView(
            context = context,
            isPrivate = tab.isPrivate,
            useMultiProfile = tab.isPrivate && supportsMultiProfile,
            desktopMode = tab.desktopMode,
            adBlockEnabled = { adBlockOn },
            sniffMedia = { settings.browserSniffMedia },
            currentPageUrl = { tab.cachedUrl },
            currentUserAgent = { tab.cachedUserAgent.ifBlank { null } },
            onPageStarted = { url ->
                tab.isLoading = true
                tab.url = url
                tab.cachedUrl = url
                if (activeTabId == tab.id) {
                    addressInput = url
                }
            },
            onPageFinished = { url, title ->
                tab.isLoading = false
                val displayTitle = title.ifBlank { url }
                tab.title = displayTitle
                tab.url = url
                tab.cachedUrl = url
                if (activeTabId == tab.id) {
                    addressInput = url
                }
                if (!tab.isPrivate && url != "about:blank") {
                    onAddHistory(displayTitle, url)
                }
            },
            onProgressChanged = { progress -> tab.progress = progress },
            onHistoryChanged = { canBack -> tab.canGoBack = canBack },
            onDownloadDetected = { url, ua, cd, mime, len ->
                handleDetectedDownload(tab, url, ua, cd, mime, len)
            },
            onMediaSniffed = { url, pageUrl, ua ->
                val headers = captureHeaders(tab, url, pageUrl, ua)
                val name = HttpHeaderUtils.extractFileName(null, url)
                scope.launch {
                    if (sniffedLinks.none { it.url == url }) {
                        sniffedLinks.add(0, SniffedLink(url, name, null, -1L, headers, pageUrl, isPrivate = tab.isPrivate))
                    }
                }
            }
        ).also { wv ->
            tab.cachedUserAgent = runCatching { wv.settings.userAgentString.orEmpty() }.getOrDefault("")
            // Restore saved state if this tab was evicted to save RAM while idle
            val saved = tab.savedBundle
            if (saved != null) {
                runCatching { wv.restoreState(saved) }
                tab.savedBundle = null
            } else if (tab.url.isNotBlank()) {
                wv.loadUrl(tab.url)
            }
            webViews[tab.id] = wv
        }
    }

    fun navigateTo(raw: String, tab: BrowserTab = activeTab) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val dest = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> settings.browserSearchEngine + Uri.encode(trimmed)
        }
        tab.url = dest
        tab.cachedUrl = dest
        tab.savedBundle = null
        tab.lastActiveMs = System.currentTimeMillis()
        if (activeTabId == tab.id) {
            addressInput = dest
        }
        getOrCreateWebView(tab).loadUrl(dest)
    }

    fun switchTab(tab: BrowserTab) {
        activeTab.lastActiveMs = System.currentTimeMillis()
        activeTabId = tab.id
        tab.lastActiveMs = System.currentTimeMillis()
        addressInput = tab.url
        tab.canGoBack = webViews[tab.id]?.canGoBack() == true
    }

    // Periodically unload inactive background tabs (idle > 5 min) to save RAM while preserving state
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            val now = System.currentTimeMillis()
            tabs.filter { it.id != activeTabId && !it.isLoading && (now - it.lastActiveMs) > BG_TAB_IDLE_UNLOAD_MS }
                .forEach { idleTab ->
                    webViews.remove(idleTab.id)?.let { wv ->
                        runCatching {
                            val b = Bundle()
                            wv.saveState(b)
                            idleTab.savedBundle = b
                            (wv.parent as? ViewGroup)?.removeView(wv)
                            wv.destroy()
                        }
                    }
                }
        }
    }

    LaunchedEffect(activeTabId) {
        addressInput = activeTab.url
    }

    LaunchedEffect(refreshRequest) {
        if (refreshRequest != null) {
            navigateTo(refreshRequest.oldUrl, activeTab)
        }
    }

    LaunchedEffect(requestedBrowserUrl) {
        val url = requestedBrowserUrl
        if (!url.isNullOrBlank()) {
            navigateTo(url, activeTab)
            onRequestedBrowserUrlConsumed()
        }
    }

    LaunchedEffect(isVisible) {
        if (!isVisible && isFullscreen) setFullscreen(false)
    }

    BackHandler(enabled = isVisible && (isFullscreen || activeTab.canGoBack)) {
        if (isFullscreen) {
            setFullscreen(false)
            return@BackHandler
        }
        val wv = webViews[activeTab.id]
        if (wv?.canGoBack() == true) {
            wv.goBack()
        } else {
            activeTab.canGoBack = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (settings.browserClearOnExit) {
                runCatching {
                    webViews.values.firstOrNull()?.clearCache(true)
                    CookieManager.getInstance().removeAllCookies(null)
                }
            }
            webViews.values.forEach { wv ->
                runCatching {
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
            }
            webViews.clear()
        }
    }

    Scaffold(
        floatingActionButton = {
            if (isVisible && sniffedLinks.isNotEmpty()) {
                FloatingActionButton(
                    onClick = { showSniffedSheet = true },
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    BadgedBox(badge = { Badge { Text("${sniffedLinks.size}") } }) {
                        Icon(Icons.Rounded.Download, contentDescription = "Grabbed links")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (refreshRequest != null) {
                Surface(
                    color = Color(0xFFF59E0B).copy(alpha = 0.2f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Color(0xFFD97706))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Tap the download link on ${refreshRequest.host} to refresh the expired mirror.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onCancelRefresh) { Text("Cancel") }
                    }
                }
            }

            // Single compact toolbar (~52dp) replacing 3 stacked chrome rows for maximum WebView space
            if (!isFullscreen) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = { webViews[activeTab.id]?.goBack() },
                            enabled = activeTab.canGoBack,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Compact 38dp pill address bar using BasicTextField
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .background(
                                    color = if (activeTab.isPrivate) Color(0xFF7C3AED).copy(alpha = 0.14f)
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(99.dp)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (activeTab.isPrivate) Color(0xFF7C3AED).copy(alpha = 0.4f)
                                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(99.dp)
                                )
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            when {
                                activeTab.isPrivate -> Icon(
                                    Icons.Rounded.PrivacyTip,
                                    contentDescription = "Private tab",
                                    modifier = Modifier.size(15.dp),
                                    tint = Color(0xFF8B5CF6)
                                )
                                activeTab.url.startsWith("https://") -> Icon(
                                    Icons.Rounded.Lock,
                                    contentDescription = "Secure HTTPS",
                                    modifier = Modifier.size(15.dp),
                                    tint = Color(0xFF10B981)
                                )
                                activeTab.url.startsWith("http://") -> Icon(
                                    Icons.Rounded.LockOpen,
                                    contentDescription = "Unencrypted HTTP",
                                    modifier = Modifier.size(15.dp),
                                    tint = Color(0xFFF59E0B)
                                )
                            }
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (addressInput.isEmpty()) {
                                    Text(
                                        text = if (activeTab.isPrivate) "Private search or URL" else "Search or enter URL",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = addressInput,
                                    onValueChange = { addressInput = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                    keyboardActions = KeyboardActions(onGo = { navigateTo(addressInput) }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (addressInput.isNotEmpty() && addressInput != activeTab.url) {
                                IconButton(
                                    onClick = { addressInput = "" },
                                    modifier = Modifier.size(22.dp)
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(15.dp))
                                }
                            } else if (activeTab.url.isNotBlank()) {
                                IconButton(
                                    onClick = { webViews[activeTab.id]?.reload() },
                                    modifier = Modifier.size(22.dp)
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Reload", modifier = Modifier.size(16.dp))
                                }
                            }
                        }

                        // Compact tab switcher badge button [N]
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clickable { showTabsSheet = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .border(
                                        width = 1.6.dp,
                                        color = if (activeTab.isPrivate) Color(0xFF8B5CF6) else MaterialTheme.colorScheme.onSurface,
                                        shape = RoundedCornerShape(6.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${tabs.size}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (activeTab.isPrivate) Color(0xFF8B5CF6) else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        IconButton(
                            onClick = { setFullscreen(true) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Rounded.Fullscreen, contentDescription = "Fullscreen", modifier = Modifier.size(20.dp))
                        }

                        Box {
                            IconButton(onClick = { showMoreMenu = true }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Browser menu", modifier = Modifier.size(20.dp))
                            }
                            DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("New tab") },
                                    leadingIcon = { Icon(Icons.Rounded.Add, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        val newTab = BrowserTab(id = nextTabId++).apply { desktopMode = settings.browserDesktopMode }
                                        tabs.add(newTab)
                                        switchTab(newTab)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("New private tab") },
                                    leadingIcon = { Icon(Icons.Rounded.PrivacyTip, null, tint = Color(0xFF8B5CF6)) },
                                    onClick = {
                                        showMoreMenu = false
                                        val privTab = BrowserTab(id = nextTabId++, isPrivate = true).apply { desktopMode = settings.browserDesktopMode }
                                        tabs.add(privTab)
                                        switchTab(privTab)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Forward") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        webViews[activeTab.id]?.goForward()
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("AdBlock (${if (adBlockOn) "On" else "Off"})") },
                                    leadingIcon = { Icon(Icons.Rounded.Shield, null, tint = if (adBlockOn) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant) },
                                    trailingIcon = if (adBlockOn) { { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) } } else null,
                                    onClick = {
                                        showMoreMenu = false
                                        adBlockOn = !adBlockOn
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Desktop site (${if (activeTab.desktopMode) "On" else "Off"})") },
                                    leadingIcon = { Icon(Icons.Rounded.DesktopWindows, null, tint = if (activeTab.desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
                                    trailingIcon = if (activeTab.desktopMode) { { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) } } else null,
                                    onClick = {
                                        showMoreMenu = false
                                        val nextDesktop = !activeTab.desktopMode
                                        activeTab.desktopMode = nextDesktop
                                        webViews[activeTab.id]?.let { wv ->
                                            wv.settings.userAgentString = if (nextDesktop) DESKTOP_USER_AGENT else null
                                            activeTab.cachedUserAgent = runCatching { wv.settings.userAgentString.orEmpty() }.getOrDefault("")
                                            if (activeTab.url.isNotBlank()) wv.reload()
                                        }
                                    }
                                )
                                val curUrlForBm = activeTab.url.ifBlank { addressInput.trim() }
                                val isBm = curUrlForBm.isNotBlank() && bookmarks.any { it.url == curUrlForBm }
                                DropdownMenuItem(
                                    text = { Text(if (isBm) "Remove bookmark" else "Bookmark page") },
                                    leadingIcon = { Icon(if (isBm) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        if (curUrlForBm.isBlank()) return@DropdownMenuItem
                                        val existing = bookmarks.firstOrNull { it.url == curUrlForBm }
                                        if (existing != null) onDeleteBookmark(existing.id)
                                        else onAddBookmark(activeTab.title, curUrlForBm)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Bookmarks & History") },
                                    leadingIcon = { Icon(Icons.Rounded.History, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        showBookmarksSheet = true
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Scan page for links") },
                                    leadingIcon = { Icon(Icons.Rounded.TravelExplore, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        val wv = webViews[activeTab.id]
                                        if (wv == null) {
                                            Toast.makeText(context, "Open a page first", Toast.LENGTH_SHORT).show()
                                            return@DropdownMenuItem
                                        }
                                        val js = """
                                            (function() {
                                              var exts = /\.(mp4|mkv|webm|avi|mov|flv|m3u8|mp3|m4a|flac|wav|ogg|aac|zip|rar|7z|tar|gz|xz|bz2|iso|apk|pdf|exe|dmg|deb|msi|bin|epub)(\?|$|#)/i;
                                              var found = new Set();
                                              document.querySelectorAll('a[href], video[src], audio[src], source[src]').forEach(function(el) {
                                                var raw = el.getAttribute('href') || el.getAttribute('src') || '';
                                                if (!raw) return;
                                                try {
                                                  var abs = new URL(raw, location.href).href;
                                                  if ((abs.startsWith('http://') || abs.startsWith('https://')) &&
                                                      (el.tagName === 'VIDEO' || el.tagName === 'AUDIO' || el.tagName === 'SOURCE' || exts.test(abs))) {
                                                    found.add(abs);
                                                  }
                                                } catch(e) {}
                                              });
                                              return JSON.stringify(Array.from(found).slice(0, 60));
                                            })();
                                        """.trimIndent()
                                        wv.evaluateJavascript(js) { rawJson ->
                                            val urls = runCatching {
                                                val arr = org.json.JSONArray(org.json.JSONTokener(rawJson).nextValue() as String)
                                                (0 until arr.length()).map { arr.getString(it) }
                                            }.getOrDefault(emptyList())
                                            if (urls.isEmpty()) {
                                                Toast.makeText(context, "No downloadable links found on page", Toast.LENGTH_SHORT).show()
                                            } else {
                                                val pageUrl = activeTab.cachedUrl.ifBlank { activeTab.url }
                                                val ua = activeTab.cachedUserAgent.ifBlank { null }
                                                var added = 0
                                                urls.forEach { linkUrl ->
                                                    if (sniffedLinks.none { it.url == linkUrl }) {
                                                        val hdrs = captureHeaders(activeTab, linkUrl, pageUrl, ua)
                                                        val fname = HttpHeaderUtils.extractFileName(null, linkUrl)
                                                        sniffedLinks.add(0, SniffedLink(linkUrl, fname, null, -1L, hdrs, pageUrl, isPrivate = activeTab.isPrivate))
                                                        added++
                                                    }
                                                }
                                                Toast.makeText(context, "Found ${urls.size} link(s) ($added new)", Toast.LENGTH_SHORT).show()
                                                showSniffedSheet = true
                                            }
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Find in page") },
                                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        showFindBar = !showFindBar
                                        if (!showFindBar) {
                                            webViews[activeTab.id]?.clearMatches()
                                            findQuery = ""
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy URL") },
                                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        val cur = activeTab.url.ifBlank { addressInput.trim() }
                                        if (cur.isNotBlank()) {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("url", cur))
                                            Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Share page") },
                                    leadingIcon = { Icon(Icons.Rounded.Share, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        val cur = activeTab.url.ifBlank { addressInput.trim() }
                                        if (cur.isNotBlank()) {
                                            val intent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, cur)
                                            }
                                            runCatching { context.startActivity(Intent.createChooser(intent, "Share page")) }
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Open in external browser") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        val cur = activeTab.url.ifBlank { addressInput.trim() }
                                        if (cur.startsWith("http")) {
                                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(cur))) }
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Clear browser cache") },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) },
                                    onClick = {
                                        showMoreMenu = false
                                        webViews.values.forEach { runCatching { it.clearCache(true) } }
                                        Toast.makeText(context, "Browser cache cleared", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (showFindBar && !isFullscreen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OutlinedTextField(
                        value = findQuery,
                        onValueChange = { q ->
                            findQuery = q
                            val wv = webViews[activeTab.id]
                            if (q.isBlank()) wv?.clearMatches() else wv?.findAllAsync(q)
                        },
                        singleLine = true,
                        placeholder = { Text("Find in page…") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(99.dp)
                    )
                    IconButton(onClick = { webViews[activeTab.id]?.findNext(false) }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous match")
                    }
                    IconButton(onClick = { webViews[activeTab.id]?.findNext(true) }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next match")
                    }
                    IconButton(onClick = {
                        showFindBar = false
                        findQuery = ""
                        webViews[activeTab.id]?.clearMatches()
                    }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close find")
                    }
                }
            }

            if (activeTab.isLoading && activeTab.progress in 1..99) {
                LinearProgressIndicator(
                    progress = { activeTab.progress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                )
            }

            val hasLoadedUrl = activeTab.url.isNotBlank()
            Box(modifier = Modifier.weight(1f)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    },
                    update = { container ->
                        container.visibility = if (isVisible && hasLoadedUrl) View.VISIBLE else View.GONE
                        val activeWv = if (hasLoadedUrl) getOrCreateWebView(activeTab) else null
                        if (activeWv != null && activeWv.parent == null) {
                            container.addView(
                                activeWv,
                                FrameLayout.LayoutParams(
                                    FrameLayout.LayoutParams.MATCH_PARENT,
                                    FrameLayout.LayoutParams.MATCH_PARENT
                                )
                            )
                        }
                        for (i in 0 until container.childCount) {
                            val child = container.getChildAt(i)
                            child.visibility = if (isVisible && child === activeWv) View.VISIBLE else View.GONE
                        }
                    }
                )

                if (!hasLoadedUrl) {
                    EmptyNewTabView(
                        isPrivate = activeTab.isPrivate,
                        isolatedProfile = supportsMultiProfile,
                        bookmarks = bookmarks,
                        onOpenUrl = { url -> navigateTo(url, activeTab) }
                    )
                }

                // Subtle translucent floating pill to exit fullscreen when edge-to-edge mode is active
                if (isFullscreen) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                        shadowElevation = 4.dp,
                        onClick = { setFullscreen(false) },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.FullscreenExit, contentDescription = "Exit fullscreen", modifier = Modifier.size(16.dp))
                            Text("Exit", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }

    if (isVisible && showTabsSheet) {
        ModalBottomSheet(onDismissRequest = { showTabsSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Open Tabs (${tabs.size})", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            val privTab = BrowserTab(id = nextTabId++, isPrivate = true).apply {
                                desktopMode = settings.browserDesktopMode
                            }
                            tabs.add(privTab)
                            switchTab(privTab)
                            showTabsSheet = false
                        }) {
                            Icon(Icons.Rounded.PrivacyTip, null, Modifier.size(16.dp), tint = Color(0xFF8B5CF6))
                            Spacer(Modifier.width(4.dp))
                            Text("Private")
                        }
                        Button(onClick = {
                            val newTab = BrowserTab(id = nextTabId++).apply {
                                desktopMode = settings.browserDesktopMode
                            }
                            tabs.add(newTab)
                            switchTab(newTab)
                            showTabsSheet = false
                        }) {
                            Icon(Icons.Rounded.Add, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New")
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier.height(260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(tabs, key = { it.id }) { tab ->
                        val isSelected = tab.id == activeTabId
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = when {
                                tab.isPrivate && isSelected -> Color(0xFF7C3AED).copy(alpha = 0.2f)
                                isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    switchTab(tab)
                                    showTabsSheet = false
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (tab.isPrivate) Icons.Rounded.PrivacyTip else Icons.Rounded.Language,
                                    contentDescription = null,
                                    tint = if (tab.isPrivate) Color(0xFF8B5CF6) else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(tab.title.ifBlank { "New Tab" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        tab.url.ifBlank { "Empty tab • DuckDuckGo search" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (tabs.size > 1) {
                                    IconButton(
                                        onClick = {
                                            val idx = tabs.indexOfFirst { it.id == tab.id }
                                            if (idx >= 0) {
                                                tabs.removeAt(idx)
                                                webViews.remove(tab.id)?.let { wv ->
                                                    runCatching {
                                                        (wv.parent as? ViewGroup)?.removeView(wv)
                                                        wv.destroy()
                                                    }
                                                }
                                                if (tab.isPrivate) clearPrivateProfileDataIfNoPrivateTabsLeft()
                                                if (activeTabId == tab.id && tabs.isNotEmpty()) {
                                                    val fallback = tabs[idx.coerceAtMost(tabs.lastIndex)]
                                                    switchTab(fallback)
                                                }
                                            }
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Close tab", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (isVisible && showSniffedSheet) {
        val visibleLinks = sniffedLinks.filter { link ->
            val ext = link.fileName.substringAfterLast('.', "").lowercase()
            when (sniffFilter) {
                "VIDEO" -> ext in setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "m3u8", "ts") || link.mimeType?.startsWith("video/") == true
                "AUDIO" -> ext in setOf("mp3", "m4a", "flac", "wav", "ogg", "aac", "opus") || link.mimeType?.startsWith("audio/") == true
                "FILES" -> ext in setOf("zip", "rar", "7z", "tar", "gz", "xz", "iso", "apk", "pdf", "exe", "dmg", "deb", "msi")
                else -> true
            }
        }
        ModalBottomSheet(onDismissRequest = { showSniffedSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Grabbed Links (${visibleLinks.size})", style = MaterialTheme.typography.titleLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (visibleLinks.size > 1) {
                            TextButton(onClick = {
                                visibleLinks.forEach { link ->
                                    onGrabLink(link.url, link.headers, link.fileName)
                                }
                                showSniffedSheet = false
                            }) { Text("Grab All") }
                        }
                        TextButton(onClick = { sniffedLinks.clear() }) { Text("Clear") }
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf("ALL" to "All", "VIDEO" to "Video", "AUDIO" to "Audio", "FILES" to "Files")) { (key, label) ->
                        FilterChip(
                            selected = sniffFilter == key,
                            onClick = { sniffFilter = key },
                            label = { Text(label) }
                        )
                    }
                }
                Text(
                    "MirrorPull automatically checks if a grabbed link matches an existing download by size, name & byte-probe fingerprint.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(
                    modifier = Modifier.height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visibleLinks, key = { it.url }) { link ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        link.fileName,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val host = runCatching { Uri.parse(link.url).host.orEmpty() }.getOrDefault("")
                                    Text(
                                        buildString {
                                            if (link.contentLength > 0) append("${Formatters.bytes(link.contentLength)} • ")
                                            if (host.isNotBlank()) append("$host • ")
                                            append(link.url)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("url", link.url))
                                        Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy URL", modifier = Modifier.size(16.dp))
                                }
                                Spacer(Modifier.width(4.dp))
                                Button(onClick = {
                                    onGrabLink(link.url, link.headers, link.fileName)
                                    showSniffedSheet = false
                                }) {
                                    Text("Grab")
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (isVisible && showBookmarksSheet) {
        ModalBottomSheet(onDismissRequest = { showBookmarksSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Bookmarks & History", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClearHistory) { Text("Clear History") }
                }
                LazyColumn(modifier = Modifier.height(340.dp)) {
                    if (bookmarks.isNotEmpty()) {
                        item {
                            Text("Bookmarks", fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp))
                        }
                        items(bookmarks, key = { "b-${it.id}" }) { bm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showBookmarksSheet = false
                                        navigateTo(bm.url, activeTab)
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Bookmark, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(bm.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(bm.url, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(
                                    onClick = { onDeleteBookmark(bm.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete bookmark",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    if (history.isNotEmpty()) {
                        item {
                            Text("Recent", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                        }
                        items(history, key = { "h-${it.id}" }) { h ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showBookmarksSheet = false
                                        navigateTo(h.url, activeTab)
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.History, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(h.url, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun EmptyNewTabView(
    isPrivate: Boolean,
    isolatedProfile: Boolean,
    bookmarks: List<BrowserBookmarkEntity>,
    onOpenUrl: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = if (isPrivate) Icons.Rounded.PrivacyTip else Icons.Rounded.Language,
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = if (isPrivate) Color(0xFF7C3AED) else MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (isPrivate) "Private Tab" else "New Tab",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isPrivate) {
                if (isolatedProfile) "Isolated cookies & storage — cleared when all private tabs close. Nothing saved to history."
                else "Nothing saved to history. (WebView multi-profile unavailable on this device.)"
            } else {
                "Enter a website URL above to browse and grab download mirrors."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (bookmarks.isNotEmpty() && !isPrivate) {
            Spacer(Modifier.height(20.dp))
            Text(
                text = "Bookmarks",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(bookmarks.take(8), key = { it.id }) { bm ->
                    FilterChip(
                        selected = false,
                        onClick = { onOpenUrl(bm.url) },
                        label = {
                            Text(bm.title.take(18), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        leadingIcon = { Icon(Icons.Rounded.Bookmark, null, Modifier.size(16.dp)) }
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createBrowserWebView(
    context: Context,
    isPrivate: Boolean,
    useMultiProfile: Boolean,
    desktopMode: Boolean,
    adBlockEnabled: () -> Boolean,
    sniffMedia: () -> Boolean,
    currentPageUrl: () -> String,
    currentUserAgent: () -> String?,
    onPageStarted: (String) -> Unit,
    onPageFinished: (String, String) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onHistoryChanged: (Boolean) -> Unit,
    onDownloadDetected: (url: String, ua: String?, cd: String?, mime: String?, len: Long) -> Unit,
    onMediaSniffed: (url: String, pageUrl: String, ua: String?) -> Unit
): WebView {
    return WebView(context).apply {
        if (isPrivate && useMultiProfile) {
            runCatching {
                WebViewCompat.setProfile(this, PRIVATE_PROFILE_NAME)
                ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE_NAME)
                    .cookieManager.setAcceptThirdPartyCookies(this, true)
            }
        } else {
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        }

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (isPrivate) {
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            if (desktopMode) {
                userAgentString = DESKTOP_USER_AGENT
            }
        }

        setDownloadListener(
            DownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
                onDownloadDetected(url, userAgent, contentDisposition, mimeType, contentLength)
            }
        )

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                onProgressChanged(newProgress)
            }
        }

        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) onPageStarted(url)
                onHistoryChanged(view?.canGoBack() == true)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) onPageFinished(url, view?.title.orEmpty())
                onHistoryChanged(view?.canGoBack() == true)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                onHistoryChanged(view?.canGoBack() == true)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                val host = request.url.host?.lowercase().orEmpty()
                if (adBlockEnabled() && AD_HOST_BLOCKLIST.any { host == it || host.endsWith(".$it") }) {
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (sniffMedia() && HttpHeaderUtils.isLikelyDownloadUrl(url, request.requestHeaders["Accept"])) {
                    onMediaSniffed(url, currentPageUrl(), currentUserAgent())
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
    }
}
