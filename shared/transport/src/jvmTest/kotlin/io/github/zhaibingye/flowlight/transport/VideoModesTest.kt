package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.Quality
import kotlin.test.*

class VideoModesTest {
    private val panel = DisplayCaps(3840, 2160, 120, true)

    @Test fun resolutionAndRateAreNotIndependentMaxima() {
        val modes = videoModes(3840, 2160, 144, Quality.SOURCE, panel)
        val supported = modes.filter { it.fps <= 60 || it.height <= 1080 }
        assertEquals(60, supported.first().fps)
        assertEquals(3840, supported.first().width)
        assertTrue(supported.any { it.width == 1920 && it.fps == 120 })
        assertFalse(supported.any { it.width == 3840 && it.fps == 120 })
        assertTrue(modes.any { it.width == 2560 && it.height == 1440 && it.fps == 60 })
        assertTrue(modes.all { it.fps <= 120 && it.bitrate <= 80_000_000 })
    }

    @Test fun legacyAndSoftwarePathsStayConservative() {
        for (output in listOf(panel.copy(hardware = false), DisplayCaps.legacy)) {
            val modes = videoModes(2160, 3840, 120, Quality.SOURCE, output)
            assertTrue(modes.all { !it.extended && it.height > it.width })
            assertEquals(1080, modes.first().width)
        }
        val manual = videoModes(3840, 2160, 120, Quality.P720, panel.copy(hz = 60))
        assertTrue(manual.all { it.height <= 720 && it.fps <= 60 })
        assertEquals(60, manual.first().fps)
    }

    @Test fun automaticStartsLowAndOnlyPromotesAfterStability() {
        val initial = videoModes(3840, 2160, 120, Quality.AUTO, panel).first()
        val upper = videoModes(3840, 2160, 120, Quality.AUTO, panel, promote = true).first()
        assertEquals(720, initial.height)
        assertEquals(30, initial.fps)
        assertEquals(1080, upper.height)
        assertEquals(60, upper.fps)
        val rate = AdaptiveVideo(initial, upper)
        val sample = LinkSample(1000, 26, 160000, 45, 0, 12)
        repeat(9) { assertNull(rate.observe(sample, 1000L * it)) }
        assertEquals(upper, rate.observe(sample, 10000))
        repeat(2) { rate.observe(sample.copy(stalledMs = 450), 11000L + it * 1000L) }
        assertEquals(initial, rate.target)
        assertFalse(rate.reduced)
    }

    @Test fun boundsProtectSmallAndRotatedSources() {
        val small = videoModes(603, 803, 24, Quality.SOURCE, panel)
        assertTrue(small.all { it.width <= 603 && it.height <= 803 && it.fps <= 24 })
        assertEquals(3840, videoModes(2160, 3840, 60, Quality.SOURCE, panel).first().height)
        assertFails { VideoSpec(3842, 2160, 60, 20_000_000) }
        assertFails { VideoSpec(2500, 2500, 60, 20_000_000) }
        assertFails { VideoSpec(1920, 1080, 121, 20_000_000) }
        assertFails { VideoSpec(3840, 2160, 120, 80_000_001) }
    }
}
