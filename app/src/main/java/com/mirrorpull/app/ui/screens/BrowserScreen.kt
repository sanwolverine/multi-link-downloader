package com.mirrorpull.app.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mirrorpull.app.core.engine.HttpHeaderUtils
import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.SniffedLink
import com.mirrorpull.app.core.service.RefreshMirrorRequest
import com.mirrorpull.app.core.storage.BrowserBookmarkEntity
import com.mirrorpull.app.core.storage.BrowserHistoryEntity
import com.mirrorpull.app.ui.components.Formatters
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream

private data class BrowserTab(
    val id: Int,
    var url: String = "https://duckduckgo.com",
    var title: String = "New Tab"
)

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
    val scope = rememberCoroutineScope()
    val tabs = remember { mutableStateListOf(BrowserTab(id = 1)) }
    var activeTabId by remember { mutableIntStateOf(1) }
    var nextTabId by remember { mutableIntStateOf(2) }
    val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    var addressInput by remember(activeTabId) { mutableStateOf(activeTab.url) }
    var pageTitle by remember { mutableStateOf(activeTab.title) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(settings.browserDesktopMode) }
    var adBlockOn by remember { mutableStateOf(settings.browserAdBlockEnabled) }
    var incognitoMode by remember { mutableStateOf(false) }

    val sniffedLinks = remember { mutableStateListOf<SniffedLink>() }
    var showSniffedSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // If user clicked "Refresh in Browser" on an expired mirror, navigate to its host/url
    LaunchedEffect(refreshRequest) {
        if (refreshRequest != null) {
            val target = refreshRequest.oldUrl
            addressInput = target
            webViewRef?.loadUrl(target)
        }
    }

    fun navigateTo(raw: String) {
        val trimmed = raw.trim()
        val dest = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> settings.browserSearchEngine + Uri.encode(trimmed)
        }
        addressInput = dest
        activeTab.url = dest
        webViewRef?.loadUrl(dest)
    }

    fun captureHeaders(url: String, pageUrl: String, userAgent: String?): Map<String, String> = buildMap {
        if (!incognitoMode) {
            runCatching { CookieManager.getInstance().getCookie(url) }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        }
        if (pageUrl.startsWith("http")) put("Referer", pageUrl)
        if (!userAgent.isNullOrBlank()) put("User-Agent", userAgent)
    }

    fun handleDetectedDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?, contentLength: Long) {
        val pageUrl = webViewRef?.url.orEmpty()
        val headers = captureHeaders(url, pageUrl, userAgent)
        if (refreshRequest != null) {
            onRefreshCaptured(url, headers)
            return
        }
        val fileName = HttpHeaderUtils.extractFileName(contentDisposition, url)
        val link = SniffedLink(url, fileName, mimeType, contentLength, headers, pageUrl)
        if (sniffedLinks.none { it.url == url }) {
            sniffedLinks.add(0, link)
        }
        showSniffedSheet = true
    }

    Scaffold(
        floatingActionButton = {
            if (sniffedLinks.isNotEmpty()) {
                FloatingActionButton(
                    onClick = { showSniffedSheet = true },
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    BadgedBox(
                        badge = {
                            Badge { Text("${sniffedLinks.size}") }
                        }
                    ) {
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
            // Refresh-expired-mirror banner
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

            // Tab strip
            LazyRow(
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(tabs, key = { it.id }) { tab ->
                    FilterChip(
                        selected = tab.id == activeTabId,
                        onClick = {
                            activeTabId = tab.id
                            addressInput = tab.url
                            webViewRef?.loadUrl(tab.url)
                        },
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
                                            tabs.removeAt(idx)
                                            if (activeTabId == tab.id) {
                                                val fallback = tabs.first()
                                                activeTabId = fallback.id
                                                addressInput = fallback.url
                                                webViewRef?.loadUrl(fallback.url)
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
                            val newTab = BrowserTab(id = nextTabId++)
                            tabs.add(newTab)
                            activeTabId = newTab.id
                            addressInput = newTab.url
                            webViewRef?.loadUrl(newTab.url)
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "New tab")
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
                IconButton(onClick = { webViewRef?.goBack() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                OutlinedTextField(
                    value = addressInput,
                    onValueChange = { addressInput = it },
                    singleLine = true,
                    placeholder = { Text("Search or enter mirror URL") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { navigateTo(addressInput) }),
                    shape = RoundedCornerShape(99.dp),
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { webViewRef?.reload() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Reload")
                }
            }

            // Quick utility row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = adBlockOn,
                    onClick = { adBlockOn = !adBlockOn },
                    label = { Text("AdBlock") },
                    leadingIcon = { Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp)) }
                )
                FilterChip(
                    selected = desktopMode,
                    onClick = {
                        desktopMode = !desktopMode
                        webViewRef?.let { wv ->
                            wv.settings.userAgentString = if (desktopMode) {
                                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                            } else null
                            wv.reload()
                        }
                    },
                    label = { Text("Desktop") },
                    leadingIcon = { Icon(Icons.Rounded.DesktopWindows, null, Modifier.size(16.dp)) }
                )
                IconButton(
                    onClick = {
                        val curUrl = webViewRef?.url ?: addressInput
                        val existing = bookmarks.firstOrNull { it.url == curUrl }
                        if (existing != null) onDeleteBookmark(existing.id)
                        else onAddBookmark(pageTitle, curUrl)
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    val isBookmarked = bookmarks.any { it.url == (webViewRef?.url ?: addressInput) }
                    Icon(
                        if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        contentDescription = "Bookmark"
                    )
                }
                IconButton(onClick = { showBookmarksSheet = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.History, contentDescription = "Bookmarks & History")
                }
                IconButton(onClick = { webViewRef?.goForward() }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward")
                }
            }

            if (isLoading && loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // WebView container
            Box(modifier = Modifier.weight(1f)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        createBrowserWebView(
                            context = ctx,
                            desktopMode = desktopMode,
                            adBlockEnabled = { adBlockOn },
                            sniffMedia = { settings.browserSniffMedia },
                            onPageStarted = { url ->
                                isLoading = true
                                addressInput = url
                                activeTab.url = url
                            },
                            onPageFinished = { url, title ->
                                isLoading = false
                                pageTitle = title.ifBlank { url }
                                activeTab.title = pageTitle
                                activeTab.url = url
                                if (!incognitoMode) onAddHistory(pageTitle, url)
                            },
                            onProgressChanged = { loadProgress = it },
                            onDownloadDetected = { url, ua, cd, mime, len ->
                                handleDetectedDownload(url, ua, cd, mime, len)
                            },
                            onMediaSniffed = { url, pageUrl, ua ->
                                val headers = captureHeaders(url, pageUrl, ua)
                                val name = HttpHeaderUtils.extractFileName(null, url)
                                if (sniffedLinks.none { it.url == url }) {
                                    scope.launch {
                                        sniffedLinks.add(0, SniffedLink(url, name, null, -1L, headers, pageUrl))
                                    }
                                }
                            }
                        ).also {
                            webViewRef = it
                            it.loadUrl(activeTab.url)
                        }
                    },
                    update = { }
                )
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (settings.browserClearOnExit) {
                runCatching {
                    webViewRef?.clearCache(true)
                    CookieManager.getInstance().removeAllCookies(null)
                }
            }
            webViewRef?.destroy()
        }
    }

    // Grabbed links sheet
    if (showSniffedSheet) {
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

    // Bookmarks & history sheet
    if (showBookmarksSheet) {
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
                                        navigateTo(bm.url)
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
                                        navigateTo(h.url)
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

@SuppressLint("SetJavaScriptEnabled")
private fun createBrowserWebView(
    context: android.content.Context,
    desktopMode: Boolean,
    adBlockEnabled: () -> Boolean,
    sniffMedia: () -> Boolean,
    onPageStarted: (String) -> Unit,
    onPageFinished: (String, String) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onDownloadDetected: (url: String, ua: String?, cd: String?, mime: String?, len: Long) -> Unit,
    onMediaSniffed: (url: String, pageUrl: String, ua: String?) -> Unit
): WebView {
    return WebView(context).apply {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (desktopMode) {
                userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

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
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) onPageFinished(url, view?.title.orEmpty())
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                val host = request.url.host?.lowercase().orEmpty()
                if (adBlockEnabled() && AD_HOST_BLOCKLIST.any { host == it || host.endsWith(".$it") }) {
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (sniffMedia() && HttpHeaderUtils.isLikelyDownloadUrl(url, request.requestHeaders["Accept"])) {
                    val pageUrl = runCatching { view?.url.orEmpty() }.getOrDefault("")
                    val ua = runCatching { view?.settings?.userAgentString }.getOrNull()
                    onMediaSniffed(url, pageUrl, ua)
                }
                return super.shouldInterceptRequest(view, request)
            }
        }
    }
}
