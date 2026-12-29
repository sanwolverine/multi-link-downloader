package com.mirrorpull.app.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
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
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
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
import com.mirrorpull.app.core.browser.BrowserBlocker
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

private data class BlockedNavEvent(
    val url: String,
    val host: String,
    val reason: String,
    val timestamp: Long = System.currentTimeMillis()
)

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
    var blockedCount by mutableIntStateOf(0)
    var lastActiveMs: Long = System.currentTimeMillis()
    var savedBundle: Bundle? = null
    @Volatile var cachedUrl: String = initialUrl
    @Volatile var cachedUserAgent: String = ""
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    isVisible: Boolean,
    settings: AppSettings,
    bookmarks: List<BrowserBookmarkEntity>,
    history: List<BrowserHistoryEntity>,
    refreshRequest: RefreshMirrorRequest?,
    onCancelRefresh: () -> Unit,
    onRefreshCaptured: (url: String, headers: Map<String, String>) -> Unit,
    onGrabLink: (url: String, headers: Map<String, String>, fileName: String?) -> Unit,
    onAddBookmark: (title: String, url: String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onAddHistory: (title: String, url: String) -> Unit,
    onClearHistory: () -> Unit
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
    var adBlockOn by remember(settings.browserAdBlockEnabled) { mutableStateOf(settings.browserAdBlockEnabled) }
    var blockPopupsOn by remember(settings.browserBlockPopups) { mutableStateOf(settings.browserBlockPopups) }
    var blockRedirectsOn by remember(settings.browserBlockRedirects) { mutableStateOf(settings.browserBlockRedirects) }
    val allowlistedHosts = remember { mutableStateListOf<String>() }
    val blockedEvents = remember { mutableStateListOf<BlockedNavEvent>() }
    var showBlockedSheet by remember { mutableStateOf(false) }

    val customBlockedDomains = remember(settings.browserCustomBlockedDomains) {
        BrowserBlocker.parseDomainList(settings.browserCustomBlockedDomains)
    }

    val sniffedLinks = remember { mutableStateListOf<SniffedLink>() }
    var showSniffedSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }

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
            blockPopupsEnabled = { blockPopupsOn },
            blockRedirectsEnabled = { blockRedirectsOn },
            customBlockedDomains = { customBlockedDomains },
            allowlistedHosts = { allowlistedHosts.toSet() },
            sniffMedia = { settings.browserSniffMedia },
            currentPageUrl = { tab.cachedUrl },
            currentUserAgent = { tab.cachedUserAgent.ifBlank { null } },
            onBlockedEvent = { url, host, reason ->
                scope.launch {
                    tab.blockedCount++
                    if (blockedEvents.none { it.url == url && it.reason == reason }) {
                        blockedEvents.add(0, BlockedNavEvent(url = url, host = host, reason = reason))
                        if (blockedEvents.size > 40) blockedEvents.removeAt(blockedEvents.lastIndex)
                    }
                }
            },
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

    BackHandler(enabled = isVisible && activeTab.canGoBack) {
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

            // Tab strip with Private Tab support
            LazyRow(
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(tabs, key = { it.id }) { tab ->
                    FilterChip(
                        selected = tab.id == activeTabId,
                        onClick = { switchTab(tab) },
                        colors = if (tab.isPrivate) {
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF7C3AED).copy(alpha = 0.2f)
                            )
                        } else FilterChipDefaults.filterChipColors(),
                        leadingIcon = if (tab.isPrivate) {
                            {
                                Icon(
                                    Icons.Rounded.PrivacyTip,
                                    contentDescription = "Private tab",
                                    modifier = Modifier.size(15.dp),
                                    tint = Color(0xFF7C3AED)
                                )
                            }
                        } else null,
                        label = {
                            Text(tab.title.take(16), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        trailingIcon = if (tabs.size > 1) {
                            {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "Close tab",
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable {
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
                                        }
                                )
                            }
                        } else null
                    )
                }
                item {
                    IconButton(
                        onClick = {
                            val newTab = BrowserTab(id = nextTabId++).apply {
                                desktopMode = settings.browserDesktopMode
                            }
                            tabs.add(newTab)
                            switchTab(newTab)
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "New tab")
                    }
                }
                item {
                    IconButton(
                        onClick = {
                            val privTab = BrowserTab(id = nextTabId++, isPrivate = true).apply {
                                desktopMode = settings.browserDesktopMode
                            }
                            tabs.add(privTab)
                            switchTab(privTab)
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.PrivacyTip, contentDescription = "New private tab", tint = Color(0xFF7C3AED))
                    }
                }
            }

            // Address bar + controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { webViews[activeTab.id]?.goBack() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                OutlinedTextField(
                    value = addressInput,
                    onValueChange = { addressInput = it },
                    singleLine = true,
                    placeholder = { Text(if (activeTab.isPrivate) "Private URL or search" else "Enter URL or search") },
                    trailingIcon = if (addressInput.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { addressInput = "" },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                            }
                        }
                    } else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { navigateTo(addressInput) }),
                    shape = RoundedCornerShape(99.dp),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { if (activeTab.url.isNotBlank()) webViews[activeTab.id]?.reload() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Reload")
                }
            }

            // Quick utility row
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    FilterChip(
                        selected = adBlockOn,
                        onClick = { adBlockOn = !adBlockOn },
                        label = { Text("AdBlock") },
                        leadingIcon = { Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp)) }
                    )
                }
                item {
                    FilterChip(
                        selected = blockPopupsOn,
                        onClick = { blockPopupsOn = !blockPopupsOn },
                        label = { Text("Popups") },
                        leadingIcon = { Icon(Icons.Rounded.Block, null, Modifier.size(16.dp)) }
                    )
                }
                item {
                    FilterChip(
                        selected = blockRedirectsOn,
                        onClick = { blockRedirectsOn = !blockRedirectsOn },
                        label = { Text("Redirects") },
                        leadingIcon = { Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp)) }
                    )
                }
                if (blockedEvents.isNotEmpty()) {
                    item {
                        FilterChip(
                            selected = true,
                            onClick = { showBlockedSheet = true },
                            label = { Text("Blocked: ${activeTab.blockedCount.coerceAtLeast(blockedEvents.size)}") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
                                selectedLeadingIconColor = MaterialTheme.colorScheme.onErrorContainer
                            ),
                            leadingIcon = { Icon(Icons.Rounded.Block, null, Modifier.size(16.dp)) }
                        )
                    }
                }
                item {
                    FilterChip(
                        selected = activeTab.desktopMode,
                        onClick = {
                            val nextDesktop = !activeTab.desktopMode
                            activeTab.desktopMode = nextDesktop
                            webViews[activeTab.id]?.let { wv ->
                                wv.settings.userAgentString = if (nextDesktop) DESKTOP_USER_AGENT else null
                                activeTab.cachedUserAgent = runCatching { wv.settings.userAgentString.orEmpty() }.getOrDefault("")
                                if (activeTab.url.isNotBlank()) wv.reload()
                            }
                        },
                        label = { Text("Desktop") },
                        leadingIcon = { Icon(Icons.Rounded.DesktopWindows, null, Modifier.size(16.dp)) }
                    )
                }
                item {
                    IconButton(
                        onClick = {
                            val curUrl = activeTab.url.ifBlank { addressInput.trim() }
                            if (curUrl.isBlank()) return@IconButton
                            val existing = bookmarks.firstOrNull { it.url == curUrl }
                            if (existing != null) onDeleteBookmark(existing.id)
                            else onAddBookmark(activeTab.title, curUrl)
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        val curUrl = activeTab.url.ifBlank { addressInput.trim() }
                        val isBookmarked = curUrl.isNotBlank() && bookmarks.any { it.url == curUrl }
                        Icon(
                            if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            contentDescription = "Bookmark"
                        )
                    }
                }
                item {
                    IconButton(onClick = { showBookmarksSheet = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.History, contentDescription = "Bookmarks & History")
                    }
                }
                item {
                    IconButton(onClick = { webViews[activeTab.id]?.goForward() }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward")
                    }
                }
            }

            if (activeTab.isLoading && activeTab.progress in 1..99) {
                LinearProgressIndicator(
                    progress = { activeTab.progress / 100f },
                    modifier = Modifier.fillMaxWidth()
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
            }
        }
    }

    if (isVisible && showSniffedSheet) {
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
                    Text("Grabbed Links (${sniffedLinks.size})", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { sniffedLinks.clear() }) { Text("Clear") }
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
                    items(sniffedLinks, key = { it.url }) { link ->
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
                                    Text(
                                        "${if (link.contentLength > 0) Formatters.bytes(link.contentLength) + " • " else ""}${link.url}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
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
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Bookmark, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(bm.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(bm.url, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

    if (isVisible && showBlockedSheet) {
        ModalBottomSheet(onDismissRequest = { showBlockedSheet = false }) {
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
                    Text("Blocked Popups & Redirects (${blockedEvents.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = {
                        blockedEvents.clear()
                        activeTab.blockedCount = 0
                        showBlockedSheet = false
                    }) { Text("Clear") }
                }
                Text(
                    "Unnecessary redirects, popunders, and ad domains stopped on this session. Tap Allow Once if a legitimate download host was blocked.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(
                    modifier = Modifier.height(300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(blockedEvents, key = { "${it.timestamp}-${it.url}-${it.reason}" }) { ev ->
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
                                        ev.host.ifBlank { "Blocked navigation" },
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        ev.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (ev.url.isNotBlank()) {
                                        Text(
                                            ev.url,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (ev.url.startsWith("http://") || ev.url.startsWith("https://")) {
                                    Spacer(Modifier.width(8.dp))
                                    TextButton(onClick = {
                                        val hostToAllow = BrowserBlocker.normalizeHost(ev.host)
                                        if (hostToAllow.isNotBlank() && hostToAllow !in allowlistedHosts) {
                                            allowlistedHosts.add(hostToAllow)
                                        }
                                        showBlockedSheet = false
                                        navigateTo(ev.url, activeTab)
                                    }) {
                                        Text("Allow Once")
                                    }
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
    blockPopupsEnabled: () -> Boolean,
    blockRedirectsEnabled: () -> Boolean,
    customBlockedDomains: () -> Set<String>,
    allowlistedHosts: () -> Set<String>,
    sniffMedia: () -> Boolean,
    currentPageUrl: () -> String,
    currentUserAgent: () -> String?,
    onBlockedEvent: (url: String, host: String, reason: String) -> Unit,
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
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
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

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val popupUrl = runCatching { view?.hitTestResult?.extra }.getOrNull().orEmpty()
                val popupHost = BrowserBlocker.extractHost(popupUrl).ifBlank { "popup window" }
                if (blockPopupsEnabled()) {
                    onBlockedEvent(
                        popupUrl.ifBlank { currentPageUrl() },
                        popupHost,
                        if (isDialog) "Blocked popup dialog" else "Blocked popup tab"
                    )
                    return false
                }
                // Even when popup blocking is toggled off, reject unrequested popunders
                if (!isUserGesture) {
                    onBlockedEvent(
                        popupUrl.ifBlank { currentPageUrl() },
                        popupHost,
                        "Blocked background popunder"
                    )
                    return false
                }
                return false
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val targetUrl = request?.url?.toString() ?: return false
                val decision = BrowserBlocker.evaluateNavigation(
                    targetUrl = targetUrl,
                    currentPageUrl = currentPageUrl(),
                    hasUserGesture = request.hasGesture(),
                    adBlockEnabled = adBlockEnabled(),
                    blockRedirects = blockRedirectsEnabled(),
                    customBlockedDomains = customBlockedDomains(),
                    allowlistedHosts = allowlistedHosts()
                )
                if (decision.isBlocked) {
                    onBlockedEvent(targetUrl, decision.targetHost.ifBlank { targetUrl }, decision.reason)
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) onPageStarted(url)
                if (blockPopupsEnabled()) {
                    view?.evaluateJavascript(BrowserBlocker.ANTI_POPUP_JS, null)
                }
                onHistoryChanged(view?.canGoBack() == true)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) onPageFinished(url, view?.title.orEmpty())
                if (blockPopupsEnabled()) {
                    view?.evaluateJavascript(BrowserBlocker.ANTI_POPUP_JS, null)
                }
                onHistoryChanged(view?.canGoBack() == true)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                onHistoryChanged(view?.canGoBack() == true)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                val host = request.url.host?.lowercase().orEmpty()
                if (adBlockEnabled() && BrowserBlocker.isBlockedHost(host, customBlockedDomains(), allowlistedHosts())) {
                    if (request.isForMainFrame) {
                        onBlockedEvent(url, host, "Blocked ad/popup domain: $host")
                    }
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
