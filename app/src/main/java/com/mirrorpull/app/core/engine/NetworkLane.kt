package com.mirrorpull.app.core.engine

import okhttp3.OkHttpClient

enum class NetworkLane(val label: String) {
    DEFAULT("Default"),
    WIFI("Wi-Fi"),
    CELLULAR("Mobile")
}

data class DualNetworkStatus(
    val bondingRequested: Boolean = false,
    val wifiAvailable: Boolean = false,
    val cellularAvailable: Boolean = false,
    val wifiSpeedBps: Long = 0L,
    val cellularSpeedBps: Long = 0L,
    val wifiBytes: Long = 0L,
    val cellularBytes: Long = 0L,
    val note: String? = null
) {
    val isBonded: Boolean get() = bondingRequested && wifiAvailable && cellularAvailable
}

/**
 * Pure-JVM abstraction for routing parallel HTTP Range workers over multiple physical
 * network interfaces (e.g., Wi-Fi + Cellular simultaneously on Android without root).
 */
interface NetworkLaneProvider {
    fun availableLanes(): List<NetworkLane>
    fun clientForLane(lane: NetworkLane, fallbackClient: OkHttpClient): OkHttpClient
    fun recordLaneBytes(lane: NetworkLane, bytes: Long) {}
    fun recordLaneAuthRejection(lane: NetworkLane, host: String) {}
    fun isHostPinnedToDefault(host: String): Boolean = false
}

object DefaultLaneProvider : NetworkLaneProvider {
    override fun availableLanes(): List<NetworkLane> = listOf(NetworkLane.DEFAULT)
    override fun clientForLane(lane: NetworkLane, fallbackClient: OkHttpClient): OkHttpClient = fallbackClient
}

/**
 * Deterministic lane assignment helper for parallel workers.
 * Distributes worker indices evenly across available lanes (e.g. Wi-Fi, Mobile, Wi-Fi, Mobile...).
 */
object LaneScheduler {
    fun assignLane(workerIndex: Int, availableLanes: List<NetworkLane>, hostPinnedToDefault: Boolean): NetworkLane {
        if (hostPinnedToDefault || availableLanes.size <= 1) {
            return availableLanes.firstOrNull() ?: NetworkLane.DEFAULT
        }
        val safeIdx = workerIndex.coerceAtLeast(0)
        return availableLanes[safeIdx % availableLanes.size]
    }
}
