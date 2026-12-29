package com.mirrorpull.app.core.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.mirrorpull.app.core.engine.DualNetworkStatus
import com.mirrorpull.app.core.engine.NetworkLane
import com.mirrorpull.app.core.engine.NetworkLaneProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages simultaneous Wi-Fi + Cellular (Mobile Data) socket-bound OkHttpClients on Android
 * WITHOUT root, VPN, or proxy servers, using ConnectivityManager.requestNetwork() +
 * Network.socketFactory + Network.getAllByName().
 *
 * Requires only the normal CHANGE_NETWORK_STATE permission (auto-granted at install).
 */
class DualNetworkBondManager(
    context: Context,
    private val connectTimeoutSec: () -> Int,
    private val readTimeoutSec: () -> Int,
    private val proxyConfig: () -> Pair<String, Int>
) : NetworkLaneProvider {

    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val active = AtomicBoolean(false)
    @Volatile private var wifiNetwork: Network? = null
    @Volatile private var cellularNetwork: Network? = null
    @Volatile private var wifiClient: OkHttpClient? = null
    @Volatile private var cellularClient: OkHttpClient? = null
    @Volatile private var lastConfigKey: String = ""

    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null
    private var meterJob: Job? = null

    private val wifiBytesTotal = AtomicLong(0L)
    private val cellBytesTotal = AtomicLong(0L)
    private val wifiWindowBytes = AtomicLong(0L)
    private val cellWindowBytes = AtomicLong(0L)
    private val pinnedHosts = ConcurrentHashMap.newKeySet<String>()

    private val _status = MutableStateFlow(DualNetworkStatus())
    val status: StateFlow<DualNetworkStatus> = _status.asStateFlow()

    fun startBonding() {
        if (active.getAndSet(true)) {
            refreshClientsIfConfigChanged()
            return
        }
        wifiBytesTotal.set(0L)
        cellBytesTotal.set(0L)
        wifiWindowBytes.set(0L)
        cellWindowBytes.set(0L)
        pinnedHosts.clear()

        val wifiReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cellReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val wCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetwork = network
                wifiClient = buildBoundClient(network)
                emitStatus()
            }

            override fun onLost(network: Network) {
                if (wifiNetwork == network) {
                    wifiNetwork = null
                    wifiClient = null
                    emitStatus()
                }
            }
        }

        val cCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cellularNetwork = network
                cellularClient = buildBoundClient(network)
                emitStatus()
            }

            override fun onLost(network: Network) {
                if (cellularNetwork == network) {
                    cellularNetwork = null
                    cellularClient = null
                    emitStatus()
                }
            }
        }

        wifiCallback = wCb
        cellularCallback = cCb

        runCatching { cm.requestNetwork(wifiReq, wCb) }
        runCatching { cm.requestNetwork(cellReq, cCb) }

        meterJob?.cancel()
        meterJob = scope.launch {
            var lastMs = System.currentTimeMillis()
            var wifiEma = 0L
            var cellEma = 0L
            while (isActive && active.get()) {
                delay(500L)
                val now = System.currentTimeMillis()
                val dt = ((now - lastMs).coerceAtLeast(1L)) / 1000.0
                lastMs = now
                val wInst = (wifiWindowBytes.getAndSet(0L) / dt).toLong()
                val cInst = (cellWindowBytes.getAndSet(0L) / dt).toLong()
                wifiEma = if (wifiEma == 0L) wInst else ((wifiEma * 0.55) + (wInst * 0.45)).toLong()
                cellEma = if (cellEma == 0L) cInst else ((cellEma * 0.55) + (cInst * 0.45)).toLong()
                emitStatus(wifiEma, cellEma)
            }
        }
        emitStatus()
    }

    fun stopBonding() {
        if (!active.getAndSet(false)) return
        meterJob?.cancel()
        meterJob = null
        wifiCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        cellularCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        wifiCallback = null
        cellularCallback = null
        wifiNetwork = null
        cellularNetwork = null
        wifiClient = null
        cellularClient = null
        _status.value = DualNetworkStatus()
    }

    override fun availableLanes(): List<NetworkLane> {
        if (!active.get()) return listOf(NetworkLane.DEFAULT)
        val lanes = mutableListOf<NetworkLane>()
        if (wifiNetwork != null && wifiClient != null) lanes += NetworkLane.WIFI
        if (cellularNetwork != null && cellularClient != null) lanes += NetworkLane.CELLULAR
        return if (lanes.isEmpty()) listOf(NetworkLane.DEFAULT) else lanes
    }

    override fun clientForLane(lane: NetworkLane, fallbackClient: OkHttpClient): OkHttpClient {
        refreshClientsIfConfigChanged()
        return when (lane) {
            NetworkLane.WIFI -> wifiClient ?: fallbackClient
            NetworkLane.CELLULAR -> cellularClient ?: fallbackClient
            NetworkLane.DEFAULT -> fallbackClient
        }
    }

    override fun recordLaneBytes(lane: NetworkLane, bytes: Long) {
        if (bytes <= 0L) return
        when (lane) {
            NetworkLane.WIFI -> {
                wifiBytesTotal.addAndGet(bytes)
                wifiWindowBytes.addAndGet(bytes)
            }
            NetworkLane.CELLULAR -> {
                cellBytesTotal.addAndGet(bytes)
                cellWindowBytes.addAndGet(bytes)
            }
            NetworkLane.DEFAULT -> Unit
        }
    }

    override fun recordLaneAuthRejection(lane: NetworkLane, host: String) {
        // Some servers lock signed URLs to the requesting IP address.
        // If the secondary lane gets HTTP 401/403 while the other lane is up, pin this host to default.
        if (lane == NetworkLane.CELLULAR && wifiNetwork != null && host.isNotBlank()) {
            pinnedHosts.add(host.lowercase())
            emitStatus(note = "Pinned $host to single network (server IP-locked link)")
        }
    }

    override fun isHostPinnedToDefault(host: String): Boolean =
        pinnedHosts.contains(host.lowercase())

    private fun refreshClientsIfConfigChanged() {
        val (pHost, pPort) = proxyConfig()
        val key = "${connectTimeoutSec()}|${readTimeoutSec()}|$pHost|$pPort"
        if (key == lastConfigKey) return
        lastConfigKey = key
        wifiNetwork?.let { wifiClient = buildBoundClient(it) }
        cellularNetwork?.let { cellularClient = buildBoundClient(it) }
    }

    private fun buildBoundClient(network: Network): OkHttpClient {
        val (pHost, pPort) = proxyConfig()
        val networkDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                runCatching { network.getAllByName(hostname).toList() }
                    .getOrElse { Dns.SYSTEM.lookup(hostname) }
        }
        val builder = OkHttpClient.Builder()
            .socketFactory(network.socketFactory)
            .dns(networkDns)
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 24
                }
            )
            .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
            .connectTimeout(connectTimeoutSec().toLong(), TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec().toLong(), TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
        if (pHost.isNotBlank() && pPort in 1..65535) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(pHost.trim(), pPort)))
        }
        return builder.build()
    }

    private fun emitStatus(wifiSpeed: Long = _status.value.wifiSpeedBps, cellSpeed: Long = _status.value.cellularSpeedBps, note: String? = null) {
        val wOk = wifiNetwork != null
        val cOk = cellularNetwork != null
        val statusNote = note ?: when {
            active.get() && wOk && cOk -> "Bonded: Wi-Fi + Mobile Data active simultaneously"
            active.get() && wOk && !cOk -> "Wi-Fi active • waiting for Mobile Data (enable Mobile data in Quick Settings)"
            active.get() && !wOk && cOk -> "Mobile Data active • waiting for Wi-Fi"
            active.get() -> "Waiting for Wi-Fi & Mobile Data…"
            else -> null
        }
        _status.value = DualNetworkStatus(
            bondingRequested = active.get(),
            wifiAvailable = wOk,
            cellularAvailable = cOk,
            wifiSpeedBps = wifiSpeed,
            cellularSpeedBps = cellSpeed,
            wifiBytes = wifiBytesTotal.get(),
            cellularBytes = cellBytesTotal.get(),
            note = statusNote
        )
    }
}
