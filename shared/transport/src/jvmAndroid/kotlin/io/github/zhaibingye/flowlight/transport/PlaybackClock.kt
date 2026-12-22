package io.github.zhaibingye.flowlight.transport

/**
 * Map sender PTS onto this receiver's monotonic clock. One instance per media epoch.
 * Negative results request skipping presentation only, never skipping decoder input.
 */
class PlaybackClock {
    private var audioUs = 0L
    private var anchorUs = Long.MIN_VALUE
    private var previousHead = 0L
    private var untilUs = 0L
    private var consecutiveDrops = 0
    private var previousVideoUs = -1L

    @Volatile var offsetMs: Int? = null
        private set

    @Synchronized fun audio(endPtsUs: Long, writtenFrames: Long, headPosition: Int, nowUs: Long) {
        // Written is an absolute count. The queue is bounded well below one
        // 32-bit cycle, so the modular difference survives missed rollovers.
        val queued = (writtenFrames - headPosition.toLong()) and 0xffffffffL
        val head = writtenFrames - queued
        if (queued > 48_000 || head < previousHead) { clearAnchor(); return }
        if (head == previousHead) return
        previousHead = head
        audioUs = endPtsUs - queued * 1_000_000L / 48_000
        anchorUs = nowUs
        untilUs = endPtsUs
    }

    @Synchronized fun reset() {
        previousHead = 0L
        clearAnchor()
    }

    private fun clearAnchor() {
        anchorUs = Long.MIN_VALUE
        consecutiveDrops = 0
        previousVideoUs = -1
        offsetMs = null
    }

    @Synchronized fun video(ptsUs: Long, nowUs: Long, allowDrop: Boolean): Long {
        if (anchorUs == Long.MIN_VALUE || nowUs - anchorUs !in 0L..180_000L) {
            clearAnchor()
            return 0
        }
        val delta = ptsUs - minOf(untilUs, audioUs + (nowUs - anchorUs))
        if (delta !in -500_000L..500_000L) { clearAnchor(); return 0 }
        offsetMs = (delta / 1000).toInt()
        // A decoder may hold one picture until the next (500 ms idle refresh)
        // arrives. Preserve the first slide after a gap even with queued input.
        val continuous = previousVideoUs >= 0 && ptsUs - previousVideoUs in 1..100_000L
        previousVideoUs = ptsUs
        if (allowDrop && continuous && delta < -100_000 && consecutiveDrops < 4) {
            consecutiveDrops++
            return -1
        }
        consecutiveDrops = 0
        return if (delta > 8_000) minOf(delta, 45_000) else 0
    }
}
