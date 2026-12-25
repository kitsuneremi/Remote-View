package com.remoteview.client

import java.util.ArrayDeque

data class PacketLossSnapshot(
    val lostProbes: Int,
    val totalProbes: Int
) {
    val percentage: Float
        get() = lostProbes * 100f / totalProbes
}

internal class PacketLossTracker(private val windowSize: Int = DEFAULT_WINDOW_SIZE) {
    private val recentProbes = ArrayDeque<Boolean>(windowSize)
    private var lostProbes = 0

    init {
        require(windowSize > 0)
    }

    fun record(success: Boolean): PacketLossSnapshot {
        if (recentProbes.size == windowSize && !recentProbes.removeFirst()) {
            lostProbes--
        }
        recentProbes.addLast(success)
        if (!success) {
            lostProbes++
        }
        return PacketLossSnapshot(lostProbes, recentProbes.size)
    }

    private companion object {
        const val DEFAULT_WINDOW_SIZE = 60
    }
}
