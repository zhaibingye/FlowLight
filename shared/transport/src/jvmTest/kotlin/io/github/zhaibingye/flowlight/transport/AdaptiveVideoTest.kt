package io.github.zhaibingye.flowlight.transport

import kotlin.test.*

class AdaptiveVideoTest {
    private val spec = VideoSpec(1280, 720, 30, 3000000)
    private val idle = LinkSample(1000, 2, 500, 1, 0, 12)
    private val good = LinkSample(1000, 25, 85000, 45, 0, 12)
    private val poor = good.copy(writingMs = 650)
    private val rate = AdaptiveVideo(spec)

    @Test fun sustainedPartialBackpressureAtHighUtilizationNeedsAnotherReduction() {
        val limited = good.copy(writingMs = 340, frames = 24, bytes = 300000)
        // A single slow write, lower capture cadence alone, and tiny static pictures must not qualify.
        repeat(4) { cycle ->
            val start = cycle * 4000L
            assertNull(rate.observe(limited, start))
            assertNull(rate.observe(limited.copy(writingMs = 18), start + 1000))
            assertNull(rate.observe(limited.copy(bytes = 2000), start + 2000))
            assertNull(rate.observe(limited.copy(frames = 30), start + 3000))
        }
        assertNull(rate.observe(limited, 16000))
        assertNull(rate.observe(limited, 17000))
        assertEquals(2_400_000, rate.observe(limited, 18000)?.bitrate)
    }

    @Test fun highRateFallbackReducesTheBitBudgetAlongWithCadence() {
        val original = VideoSpec(3840, 2160, 120, 80_000_000)
        val adaptive = AdaptiveVideo(original)
        val changes = (1..10).mapNotNull { adaptive.observe(poor, it * 1000L) }
        assertEquals(listOf(120, 120, 60, 30, 24), changes.map { it.fps })
        assertEquals(listOf(64_000_000, 48_000_000, 24_000_000, 12_000_000, 9_600_000),
            changes.map { it.bitrate })
        repeat(300) { assertNull(adaptive.observe(idle, 11_000 + it * 1000L)) }
        repeat(55) { adaptive.observe(good, 311_000 + it * 1000L) }
        assertEquals(original, adaptive.target)
    }

    @Test fun slidesAndIsolatedJitterDoNotTriggerChanges() {
        repeat(120) { assertNull(rate.observe(if (it % 2 == 0) idle else poor, it * 1000L)) }
        assertEquals(spec, rate.target)
    }
    @Test fun stuckWriteIsChargedOncePerWindow() {
        val meter = WriteMeter()
        meter.begin(100_000_000)
        val first = meter.take(1_000_000_000, 1000, 8)
        assertEquals(900L, first.stalledMs)
        assertNull(rate.observe(first, 1000))
        assertEquals(2400000, rate.observe(meter.take(2_000_000_000, 1000, 8), 2000)?.bitrate)
        meter.end(2_100_000_000, 8192)
        val last = meter.take(3_000_000_000, 1000, 8)
        assertEquals(100L, last.writingMs)
        assertEquals(8192L, last.bytes)
    }
    @Test fun recoveryNeedsMotionAndCooldown() {
        rate.observe(poor, 1000)
        rate.observe(poor, 2000)
        repeat(25) { assertNull(rate.observe(good, 3000 + it * 1000L)) }
        repeat(15) { assertNull(rate.observe(idle, 28000 + it * 1000L)) }
        repeat(9) { assertNull(rate.observe(good, 43000 + it * 1000L)) }
        assertEquals(spec, rate.observe(good, 52000))
    }
    @Test fun changesAreBoundedAndSurviveHandoffs() {
        val sizes = mutableListOf<VideoSpec>()
        repeat(36) { rate.observe(poor, it * 1000L)?.let { next -> sizes.add(next); rate.resetWindow() } }
        assertEquals(2400000, sizes[0].bitrate)
        assertEquals(1800000, sizes[1].bitrate)
        assertEquals(24, sizes[2].fps)
        assertEquals(360, rate.target.height)
        assertEquals(12, rate.target.fps)
        assertTrue(sizes.zipWithNext().all { (a,b) -> a.bitrate >= b.bitrate && a.fps >= b.fps && a.width >= b.width })
        repeat(140) { rate.observe(good, 90000 + it * 1000L) }
        assertEquals(spec, rate.target)
    }
    @Test fun slowRouteRemainsSlowAfterChangingEpochs() {
        rate.observe(good, 0)
        repeat(8) { index ->
            if (rate.observe(good.copy(rttMs = 220), 1000 + index * 1000L) != null) rate.resetWindow()
        }
        assertEquals(480, rate.target.height)
    }

    @Test fun aSecondCutBeforeStabilizingBacksOffTheNextProbe() {
        repeat(4) { rate.observe(poor, 1000L + it * 1000L) }
        assertEquals(1_800_000, rate.target.bitrate)
        rate.resetWindow()
        repeat(59) { assertNull(rate.observe(good, 5000L + it * 1000L)) }
        assertEquals(2_400_000, rate.observe(good, 64000)?.bitrate)
        repeat(9) { assertNull(rate.observe(good, 65000L + it * 1000L)) }
        assertEquals(spec, rate.observe(good, 74000))
    }

    @Test fun compressibleAnimationCanRecoverFrom480pWithoutPromotingIdleRefresh() {
        repeat(8) { rate.observe(poor, it * 1000L) }
        assertEquals(480, rate.target.height)
        repeat(300) { rate.observe(idle.copy(bytes = 10000), 8000 + it * 1000L) }
        assertEquals(480, rate.target.height)
        repeat(45) { rate.observe(good.copy(frames = 23, bytes = 1450), 308000 + it * 1000L) }
        assertEquals(spec, rate.target)
    }

    @Test fun portraitAndSmallSourcesAreNeverUpscaled() {
        for (v in listOf(spec.copy(width = 720, height = 1280), VideoSpec(384, 252, 15, 100000))) {
            val adaptive = AdaptiveVideo(v)
            repeat(20) {
                adaptive.observe(poor, it * 1000L)
                assertTrue(adaptive.target.height <= v.height && adaptive.target.width <= v.width &&
                    adaptive.target.fps <= v.fps && adaptive.target.bitrate <= v.bitrate)
            }
        }
    }
}
