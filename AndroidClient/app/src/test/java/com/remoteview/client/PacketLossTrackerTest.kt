package com.remoteview.client

import org.junit.Assert.assertEquals
import org.junit.Test

class PacketLossTrackerTest {
    @Test
    fun reportsLossOverRecentProbes() {
        val tracker = PacketLossTracker(windowSize = 2)

        val oneLost = tracker.record(success = false)
        assertEquals(1, oneLost.lostProbes)
        assertEquals(1, oneLost.totalProbes)
        assertEquals(100f, oneLost.percentage, 0.001f)

        val halfLost = tracker.record(success = true)
        assertEquals(50f, halfLost.percentage, 0.001f)

        val expiredLoss = tracker.record(success = true)
        assertEquals(0, expiredLoss.lostProbes)
        assertEquals(2, expiredLoss.totalProbes)
        assertEquals(0f, expiredLoss.percentage, 0.001f)
    }
}
