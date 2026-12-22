package io.github.zhaibingye.flowlight.transport

import kotlin.test.*

class PlaybackClockTest {
    private val clock = PlaybackClock()

    @Test fun queuedAudioAndMonotonicTimeDeterminePresentation() {
        clock.audio(1_100_000, 9600, 4800, 10000)
        assertEquals(20000L, clock.video(1_040_000, 30000, true))
        assertEquals(20, clock.offsetMs)
        assertEquals(45000L, clock.video(1_200_000, 31000, true))
        assertEquals(0L, clock.video(1_026_000, 34000, true))
    }

    @Test fun noAudioStallOrSeekMustNeverHoldTheImage() {
        assertEquals(0L, clock.video(2_000_000, 100, true))
        clock.audio(1_100_000, 9600, 4800, 10000)
        assertEquals(0L, clock.video(1_200_000, 230000, true))
        assertNull(clock.offsetMs)
        clock.audio(1_120_000, 10560, 5760, 240000)
        assertEquals(0L, clock.video(4_000_000, 250000, true))
        assertNull(clock.offsetMs)
    }

    @Test fun neverDiscardAnUnlimitedRunOfLateFrames() {
        clock.audio(1_100_000, 9600, 4800, 10000)
        assertEquals(0L, clock.video(750_000, 20000, true))
        repeat(4) { assertEquals(-1L, clock.video(770_000L + it * 20_000, 20000, true)) }
        assertEquals(0L, clock.video(850_000, 20000, true))
        assertEquals(0L, clock.video(870_000, 20000, false))
        clock.reset()
        assertEquals(0L, clock.video(850_000, 20000, true))
    }

    @Test fun sparseSlidesSurviveEvenWhenDecoderBuffersAnotherPicture() {
        repeat(6) { n ->
            val t = n * 500_000L
            clock.audio(1_100_000 + t, 9600L + n * 24000, 4800 + n * 24000, 10000 + t)
            assertEquals(0L, clock.video(600_000 + t, 20000 + t, true))
            assertEquals(-410, clock.offsetMs)
        }
    }

    @Test fun playbackHeadWrapIsUnsigned() {
        val wrap = 1L shl 32
        clock.audio(2_000_000, wrap + 3800, -1000, 10000)
        clock.audio(2_025_000, wrap + 5000, 200, 35000)
        assertEquals(25000L, clock.video(1_950_000, 35000, true))
    }

    @Test fun aNewTrackCanReuseTheSamePositionAfterSeveralWraps() {
        clock.audio(2_000_000, (2L shl 32) + 9600, 4800, 10_000)
        assertEquals(20_000L, clock.video(1_920_000, 10_000, true))
        clock.reset()
        clock.audio(3_000_000, 9600, 4800, 20_000)
        assertEquals(20_000L, clock.video(2_920_000, 20_000, true))
    }

    @Test fun staleOrRegressingHeadsCannotRefreshAnAnchor() {
        clock.audio(1_100_000, 9600, 4800, 10_000)
        clock.audio(1_120_000, 10560, 4800, 200_000)
        assertEquals(0L, clock.video(1_240_000, 200_000, true))
        clock.audio(1_140_000, 11520, 4799, 210_000)
        assertEquals(0L, clock.video(1_240_000, 210_000, true))
        assertNull(clock.offsetMs)
        clock.audio(1_160_000, 12480, 7680, 220_000)
        assertEquals(15_000L, clock.video(1_075_000, 220_000, true))
    }
}
