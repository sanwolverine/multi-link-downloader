package com.mirrorpull.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.AppThemeMode
import com.mirrorpull.app.core.model.AutoMatchMode
import com.mirrorpull.app.core.model.ByteProbeMode
import com.mirrorpull.app.core.model.DuplicatePolicy
import com.mirrorpull.app.core.model.HashAlgorithm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "mirrorpull_settings")

class SettingsRepository(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    init {
        scope.launch {
            context.dataStore.data.map { prefs -> prefs.toAppSettings() }.collect {
                _settings.value = it
            }
        }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        context.dataStore.edit { prefs ->
            prefs[KEY_AUTO_MATCH_MODE] = next.autoMatchMode.name
            prefs[KEY_BYTE_PROBE_MODE] = next.byteProbeMode.name
            prefs[KEY_IGNORE_NAME_DIFF] = next.ignoreNameDiffOnFingerprint
            prefs[KEY_AUTO_QUARANTINE] = next.autoQuarantineBadMirror
            prefs[KEY_OVERLAP_CHECK] = next.boundaryOverlapCheckEnabled

            prefs[KEY_MAX_CONCURRENT] = next.maxConcurrentDownloads
            prefs[KEY_MAX_TOTAL_CONN] = next.maxTotalConnectionsPerFile
            prefs[KEY_MAX_CONN_MIRROR] = next.maxConnectionsPerMirror
            prefs[KEY_CHUNK_SIZE_MB] = next.chunkSizeMb
            prefs[KEY_WORK_STEALING] = next.dynamicWorkStealing
            prefs[KEY_STALL_TIMEOUT_SEC] = next.stallTimeoutSec
            prefs[KEY_SPEED_LIMIT_KBPS] = next.globalSpeedLimitKbps
            prefs[KEY_RETRY_COUNT] = next.retryCount
            prefs[KEY_CONNECT_TIMEOUT] = next.connectTimeoutSec
            prefs[KEY_READ_TIMEOUT] = next.readTimeoutSec

            prefs[KEY_WIFI_ONLY] = next.wifiOnly
            prefs[KEY_IDENTITY_ENCODING] = next.enforceIdentityEncoding
            prefs[KEY_UA_PRESET] = next.userAgentPreset
            prefs[KEY_CUSTOM_UA] = next.customUserAgent
            prefs[KEY_PROXY_HOST] = next.proxyHost
            prefs[KEY_PROXY_PORT] = next.proxyPort

            prefs[KEY_AUTO_CATEGORIZE] = next.autoCategorize
            prefs[KEY_PREALLOCATE] = next.preallocateSpace
            prefs[KEY_DUPLICATE_POLICY] = next.duplicatePolicy.name
            prefs[KEY_DELETE_TEMP] = next.deleteTempOnRemove
            prefs[KEY_MIN_FREE_MB] = next.minFreeSpaceMb
            prefs[KEY_CUSTOM_TREE_URI] = next.customDownloadTreeUri

            prefs[KEY_AUTO_VERIFY] = next.autoVerifyChecksum
            prefs[KEY_DEFAULT_HASH] = next.defaultHashAlgorithm.name
            prefs[KEY_SAVE_RECEIPT] = next.saveChecksumReceipt

            prefs[KEY_ADBLOCK] = next.browserAdBlockEnabled
            prefs[KEY_BLOCK_POPUPS] = next.browserBlockPopups
            prefs[KEY_BLOCK_REDIRECTS] = next.browserBlockRedirects
            prefs[KEY_CUSTOM_BLOCKED_DOMAINS] = next.browserCustomBlockedDomains
            prefs[KEY_DESKTOP_MODE] = next.browserDesktopMode
            prefs[KEY_SEARCH_ENGINE] = next.browserSearchEngine
            prefs[KEY_CLEAR_EXIT] = next.browserClearOnExit
            prefs[KEY_SNIFF_MEDIA] = next.browserSniffMedia

            prefs[KEY_CHARGING_ONLY] = next.chargingOnly
            prefs[KEY_LOW_BATTERY_PAUSE] = next.pauseOnLowBattery
            prefs[KEY_NOTIFY_COMPLETE] = next.notifyOnComplete
            prefs[KEY_VIBRATE_COMPLETE] = next.vibrateOnComplete

            prefs[KEY_THEME_MODE] = next.themeMode.name
            prefs[KEY_DYNAMIC_COLOR] = next.dynamicColor
            prefs[KEY_AUTO_CHECK_UPDATES] = next.autoCheckUpdates
        }
    }

    private fun Preferences.toAppSettings(): AppSettings = AppSettings(
        autoMatchMode = this[KEY_AUTO_MATCH_MODE]?.let { runCatching { AutoMatchMode.valueOf(it) }.getOrNull() }
            ?: AutoMatchMode.ASK,
        byteProbeMode = this[KEY_BYTE_PROBE_MODE]?.let { runCatching { ByteProbeMode.valueOf(it) }.getOrNull() }
            ?: ByteProbeMode.STANDARD,
        ignoreNameDiffOnFingerprint = this[KEY_IGNORE_NAME_DIFF] ?: true,
        autoQuarantineBadMirror = this[KEY_AUTO_QUARANTINE] ?: true,
        boundaryOverlapCheckEnabled = this[KEY_OVERLAP_CHECK] ?: true,
        maxConcurrentDownloads = (this[KEY_MAX_CONCURRENT] ?: 3).coerceIn(1, 10),
        maxTotalConnectionsPerFile = (this[KEY_MAX_TOTAL_CONN] ?: 16).coerceIn(1, 32),
        maxConnectionsPerMirror = (this[KEY_MAX_CONN_MIRROR] ?: 8).coerceIn(1, 16),
        chunkSizeMb = this[KEY_CHUNK_SIZE_MB] ?: 0,
        dynamicWorkStealing = this[KEY_WORK_STEALING] ?: true,
        stallTimeoutSec = (this[KEY_STALL_TIMEOUT_SEC] ?: 4).coerceIn(2, 30),
        globalSpeedLimitKbps = (this[KEY_SPEED_LIMIT_KBPS] ?: 0).coerceAtLeast(0),
        retryCount = (this[KEY_RETRY_COUNT] ?: 5).coerceIn(0, 20),
        connectTimeoutSec = (this[KEY_CONNECT_TIMEOUT] ?: 20).coerceIn(5, 120),
        readTimeoutSec = (this[KEY_READ_TIMEOUT] ?: 30).coerceIn(5, 180),
        wifiOnly = this[KEY_WIFI_ONLY] ?: false,
        enforceIdentityEncoding = this[KEY_IDENTITY_ENCODING] ?: true,
        userAgentPreset = this[KEY_UA_PRESET] ?: "MOBILE",
        customUserAgent = this[KEY_CUSTOM_UA] ?: "",
        proxyHost = this[KEY_PROXY_HOST] ?: "",
        proxyPort = this[KEY_PROXY_PORT] ?: 0,
        autoCategorize = this[KEY_AUTO_CATEGORIZE] ?: true,
        preallocateSpace = this[KEY_PREALLOCATE] ?: false,
        duplicatePolicy = this[KEY_DUPLICATE_POLICY]?.let { runCatching { DuplicatePolicy.valueOf(it) }.getOrNull() }
            ?: DuplicatePolicy.MERGE_AS_MIRROR,
        deleteTempOnRemove = this[KEY_DELETE_TEMP] ?: true,
        minFreeSpaceMb = (this[KEY_MIN_FREE_MB] ?: 200).coerceAtLeast(50),
        customDownloadTreeUri = this[KEY_CUSTOM_TREE_URI] ?: "",
        autoVerifyChecksum = this[KEY_AUTO_VERIFY] ?: true,
        defaultHashAlgorithm = this[KEY_DEFAULT_HASH]?.let { runCatching { HashAlgorithm.valueOf(it) }.getOrNull() }
            ?: HashAlgorithm.SHA256,
        saveChecksumReceipt = this[KEY_SAVE_RECEIPT] ?: false,
        browserAdBlockEnabled = this[KEY_ADBLOCK] ?: true,
        browserBlockPopups = this[KEY_BLOCK_POPUPS] ?: true,
        browserBlockRedirects = this[KEY_BLOCK_REDIRECTS] ?: true,
        browserCustomBlockedDomains = this[KEY_CUSTOM_BLOCKED_DOMAINS] ?: "",
        browserDesktopMode = this[KEY_DESKTOP_MODE] ?: false,
        browserSearchEngine = this[KEY_SEARCH_ENGINE] ?: "https://duckduckgo.com/?q=",
        browserClearOnExit = this[KEY_CLEAR_EXIT] ?: false,
        browserSniffMedia = this[KEY_SNIFF_MEDIA] ?: true,
        chargingOnly = this[KEY_CHARGING_ONLY] ?: false,
        pauseOnLowBattery = this[KEY_LOW_BATTERY_PAUSE] ?: true,
        notifyOnComplete = this[KEY_NOTIFY_COMPLETE] ?: true,
        vibrateOnComplete = this[KEY_VIBRATE_COMPLETE] ?: true,
        themeMode = this[KEY_THEME_MODE]?.let { runCatching { AppThemeMode.valueOf(it) }.getOrNull() }
            ?: AppThemeMode.SYSTEM,
        dynamicColor = this[KEY_DYNAMIC_COLOR] ?: true,
        autoCheckUpdates = this[KEY_AUTO_CHECK_UPDATES] ?: true
    )

    companion object {
        private val KEY_AUTO_MATCH_MODE = stringPreferencesKey("auto_match_mode")
        private val KEY_BYTE_PROBE_MODE = stringPreferencesKey("byte_probe_mode")
        private val KEY_IGNORE_NAME_DIFF = booleanPreferencesKey("ignore_name_diff")
        private val KEY_AUTO_QUARANTINE = booleanPreferencesKey("auto_quarantine")
        private val KEY_OVERLAP_CHECK = booleanPreferencesKey("overlap_check")
        private val KEY_MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        private val KEY_MAX_TOTAL_CONN = intPreferencesKey("max_total_conn")
        private val KEY_MAX_CONN_MIRROR = intPreferencesKey("max_conn_mirror")
        private val KEY_CHUNK_SIZE_MB = intPreferencesKey("chunk_size_mb")
        private val KEY_WORK_STEALING = booleanPreferencesKey("work_stealing")
        private val KEY_STALL_TIMEOUT_SEC = intPreferencesKey("stall_timeout_sec")
        private val KEY_SPEED_LIMIT_KBPS = intPreferencesKey("speed_limit_kbps")
        private val KEY_RETRY_COUNT = intPreferencesKey("retry_count")
        private val KEY_CONNECT_TIMEOUT = intPreferencesKey("connect_timeout")
        private val KEY_READ_TIMEOUT = intPreferencesKey("read_timeout")
        private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        private val KEY_IDENTITY_ENCODING = booleanPreferencesKey("identity_encoding")
        private val KEY_UA_PRESET = stringPreferencesKey("ua_preset")
        private val KEY_CUSTOM_UA = stringPreferencesKey("custom_ua")
        private val KEY_PROXY_HOST = stringPreferencesKey("proxy_host")
        private val KEY_PROXY_PORT = intPreferencesKey("proxy_port")
        private val KEY_AUTO_CATEGORIZE = booleanPreferencesKey("auto_categorize")
        private val KEY_PREALLOCATE = booleanPreferencesKey("preallocate")
        private val KEY_DUPLICATE_POLICY = stringPreferencesKey("duplicate_policy")
        private val KEY_DELETE_TEMP = booleanPreferencesKey("delete_temp")
        private val KEY_MIN_FREE_MB = intPreferencesKey("min_free_mb")
        private val KEY_CUSTOM_TREE_URI = stringPreferencesKey("custom_tree_uri")
        private val KEY_AUTO_VERIFY = booleanPreferencesKey("auto_verify")
        private val KEY_DEFAULT_HASH = stringPreferencesKey("default_hash")
        private val KEY_SAVE_RECEIPT = booleanPreferencesKey("save_receipt")
        private val KEY_ADBLOCK = booleanPreferencesKey("adblock")
        private val KEY_BLOCK_POPUPS = booleanPreferencesKey("block_popups")
        private val KEY_BLOCK_REDIRECTS = booleanPreferencesKey("block_redirects")
        private val KEY_CUSTOM_BLOCKED_DOMAINS = stringPreferencesKey("custom_blocked_domains")
        private val KEY_DESKTOP_MODE = booleanPreferencesKey("desktop_mode")
        private val KEY_SEARCH_ENGINE = stringPreferencesKey("search_engine")
        private val KEY_CLEAR_EXIT = booleanPreferencesKey("clear_exit")
        private val KEY_SNIFF_MEDIA = booleanPreferencesKey("sniff_media")
        private val KEY_CHARGING_ONLY = booleanPreferencesKey("charging_only")
        private val KEY_LOW_BATTERY_PAUSE = booleanPreferencesKey("low_battery_pause")
        private val KEY_NOTIFY_COMPLETE = booleanPreferencesKey("notify_complete")
        private val KEY_VIBRATE_COMPLETE = booleanPreferencesKey("vibrate_complete")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        private val KEY_AUTO_CHECK_UPDATES = booleanPreferencesKey("auto_check_updates")
    }
}
