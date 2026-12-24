package com.mirrorpull.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.mirrorpull.app.ui.navigation.MirrorPullRoot
import com.mirrorpull.app.ui.theme.MirrorPullTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()

        val app = application as MirrorPullApp
        handleIncomingIntent(intent, app)

        setContent {
            val settings by app.settingsRepository.settings.collectAsState()
            MirrorPullTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor
            ) {
                MirrorPullRoot(coordinator = app.coordinator)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent, application as MirrorPullApp)
    }

    private fun handleIncomingIntent(intent: Intent?, app: MirrorPullApp) {
        if (intent == null) return
        val url = when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                Regex("""https?://\S+""").find(text)?.value
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data
                if (uri != null && (uri.scheme == "http" || uri.scheme == "https")) uri.toString() else null
            }
            else -> null
        } ?: return

        val (headers, fileName) = extractExternalBrowserExtras(intent)
        lifecycleScope.launch {
            app.coordinator.submitUrlWithMirrorCheck(
                url = url,
                headers = headers,
                preferredFileName = fileName
            )
        }
    }

    /**
     * Reads optional cookies, Referer, User-Agent, custom headers Bundle, and filename
     * passed by external Android browsers (Kiwi, Vivaldi, Firefox, ADM-compatible).
     */
    private fun extractExternalBrowserExtras(intent: Intent): Pair<Map<String, String>, String?> {
        val headers = linkedMapOf<String, String>()
        val extras = intent.extras

        fun putIfPresent(headerName: String, vararg keys: String) {
            for (k in keys) {
                val v = extras?.getString(k)?.trim()
                if (!v.isNullOrBlank()) {
                    headers[headerName] = v
                    return
                }
            }
        }

        putIfPresent("Cookie", "Cookie", "cookie", "cookies", "android.intent.extra.COOKIES")
        putIfPresent("Referer", "Referer", "referer", "referrer", "android.intent.extra.REFERRER_NAME")
        putIfPresent("User-Agent", "User-Agent", "user-agent", "user_agent", "useragent")

        if (!headers.containsKey("Referer")) {
            val refUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_REFERRER, android.net.Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_REFERRER)
            }
            refUri?.toString()?.takeIf { it.startsWith("http") }?.let { headers["Referer"] = it }
        }

        // Also support arbitrary header Bundle extras sent by some external download handoffs
        extras?.getBundle("headers")?.let { bundle ->
            bundle.keySet().forEach { key ->
                val valStr = bundle.getString(key)?.trim()
                if (!valStr.isNullOrBlank() && !headers.containsKey(key)) {
                    headers[key] = valStr
                }
            }
        }

        val fileName = listOf("extra_filename", "filename", "file_name", "title", Intent.EXTRA_SUBJECT)
            .firstNotNullOfOrNull { k -> extras?.getString(k)?.trim()?.takeIf { it.isNotBlank() } }

        return headers to fileName
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
