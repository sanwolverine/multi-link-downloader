package com.mirrorpull.app.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostConnectionLimiterTest {

    @Test
    fun `auto-learns lower connection limit on throttle and respects manual overrides`() {
        val limiter = HostConnectionLimiter()
        assertEquals(4, limiter.getMaxConnections("slow.example.com", 4))

        limiter.recordThrottle("slow.example.com", 3)
        assertEquals(2, limiter.getMaxConnections("slow.example.com", 4))

        limiter.recordThrottle("slow.example.com", 2)
        assertEquals(1, limiter.getMaxConnections("slow.example.com", 4))

        // Manual rule should never be overwritten by auto-learning
        limiter.setManualRule("*.cdn.example.net", 3)
        assertEquals(3, limiter.getMaxConnections("edge1.cdn.example.net", 6))

        limiter.setManualRule("pinned.example.com", 4)
        limiter.recordThrottle("pinned.example.com", 2)
        assertEquals(4, limiter.getMaxConnections("pinned.example.com", 6))

        limiter.removeRule("slow.example.com")
        assertEquals(4, limiter.getMaxConnections("slow.example.com", 4))
    }

    @Test
    fun `LatencyUtils classifies LOCAL, NEAR, MEDIUM, and FAR tiers`() {
        assertTrue(LatencyUtils.isLocalHost("127.0.0.1"))
        assertTrue(LatencyUtils.isLocalHost("localhost"))
        assertEquals(LatencyTier.LOCAL, LatencyUtils.classify("127.0.0.1", 5))
        assertEquals(LatencyTier.NEAR, LatencyUtils.classify("mirror.example.com", 28))
        assertEquals(LatencyTier.MEDIUM, LatencyUtils.classify("mirror.example.com", 95))
        assertEquals(LatencyTier.FAR, LatencyUtils.classify("mirror.example.com", 220))
        assertEquals(25L, LatencyUtils.estimateRttMs(50L, "https://example.com/file"))
        assertEquals(50L, LatencyUtils.estimateRttMs(50L, "http://example.com/file"))
    }
}
