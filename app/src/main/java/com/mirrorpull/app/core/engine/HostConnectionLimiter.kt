package com.mirrorpull.app.core.engine

import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class HostConnectionRule(
    val host: String,
    val maxConnections: Int,
    val isAuto: Boolean
)

/**
 * Tracks both manual and automatically learned per-host connection caps.
 * When a host responds with HTTP 429/503 while running multiple parallel workers,
 * the engine automatically lowers that host's ceiling so future downloads stay polite.
 */
class HostConnectionLimiter(
    initialRules: Map<String, HostConnectionRule> = emptyMap(),
    private val onChanged: ((Map<String, HostConnectionRule>) -> Unit)? = null
) {
    private val rules = ConcurrentHashMap<String, HostConnectionRule>().apply {
        initialRules.forEach { (k, v) -> put(k.lowercase(Locale.ROOT), v) }
    }

    fun getMaxConnections(host: String, defaultMax: Int): Int {
        val norm = host.lowercase(Locale.ROOT)
        rules[norm]?.let { return it.maxConnections.coerceAtLeast(1) }
        // Simple wildcard support (e.g. *.example.com)
        rules.values.firstOrNull { rule ->
            rule.host.startsWith("*.") && norm.endsWith(rule.host.substring(1))
        }?.let { return it.maxConnections.coerceAtLeast(1) }
        return defaultMax.coerceAtLeast(1)
    }

    fun recordThrottle(host: String, currentActiveWorkers: Int) {
        val norm = host.lowercase(Locale.ROOT)
        val existing = rules[norm]
        // Never overwrite an explicit user rule
        if (existing != null && !existing.isAuto) return
        val newLimit = (currentActiveWorkers - 1).coerceAtLeast(1)
        if (existing == null || newLimit < existing.maxConnections) {
            rules[norm] = HostConnectionRule(norm, newLimit, isAuto = true)
            onChanged?.invoke(snapshot())
        }
    }

    fun setManualRule(host: String, maxConnections: Int) {
        val norm = host.trim().lowercase(Locale.ROOT)
        if (norm.isBlank()) return
        rules[norm] = HostConnectionRule(norm, maxConnections.coerceIn(1, 16), isAuto = false)
        onChanged?.invoke(snapshot())
    }

    fun removeRule(host: String) {
        rules.remove(host.trim().lowercase(Locale.ROOT))
        onChanged?.invoke(snapshot())
    }

    fun snapshot(): Map<String, HostConnectionRule> = rules.toMap()
}

enum class LatencyTier {
    LOCAL,
    NEAR,
    MEDIUM,
    FAR,
    UNKNOWN
}

object LatencyUtils {
    fun estimateRttMs(elapsedMs: Long, url: String): Long {
        val divisor = if (url.startsWith("https://", ignoreCase = true)) 2L else 1L
        return (elapsedMs / divisor).coerceAtLeast(1L)
    }

    fun classify(host: String, latencyMs: Long?): LatencyTier {
        if (isLocalHost(host)) return LatencyTier.LOCAL
        val ms = latencyMs ?: return LatencyTier.UNKNOWN
        return when {
            ms < 60L -> LatencyTier.NEAR
            ms <= 150L -> LatencyTier.MEDIUM
            else -> LatencyTier.FAR
        }
    }

    fun isLocalHost(host: String): Boolean {
        val clean = host.trim().lowercase(Locale.ROOT)
        if (clean == "localhost" || clean.endsWith(".local")) return true
        return runCatching {
            val addr = InetAddress.getByName(clean)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
        }.getOrDefault(
            clean.startsWith("127.") ||
                clean.startsWith("10.") ||
                clean.startsWith("192.168.")
        )
    }

    fun formatBadge(host: String, latencyMs: Long?): String? = when (classify(host, latencyMs)) {
        LatencyTier.LOCAL -> "LAN"
        LatencyTier.NEAR -> "~${latencyMs} ms • Near"
        LatencyTier.MEDIUM -> "~${latencyMs} ms • Medium"
        LatencyTier.FAR -> "~${latencyMs} ms • Far"
        LatencyTier.UNKNOWN -> null
    }
}
