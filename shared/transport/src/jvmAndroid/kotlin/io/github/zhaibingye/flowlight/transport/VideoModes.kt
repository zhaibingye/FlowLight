package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.Quality

/** Active output mode, never a cross product of the display's advertised maxima. */
data class DisplayCaps(val width: Int, val height: Int, val hz: Int, val hardware: Boolean) {
    init { require(width in 64..16384 && height in 64..16384 && hz in 1..1000) }

    fun fits(spec: VideoSpec): Boolean =
        maxOf(spec.width, spec.height) <= maxOf(width, height) &&
            minOf(spec.width, spec.height) <= minOf(width, height) &&
            spec.fps <= hz && (!spec.extended || hardware)

    companion object { val legacy = DisplayCaps(1920, 1080, 30, false) }
}

/** Ordered by resolution first. Each candidate must still pass both exact codec queries. */
fun videoModes(
    width: Int, height: Int, refresh: Int, quality: Quality, display: DisplayCaps,
    codec: String = "avc", allowHigh: Boolean = true, promote: Boolean = false,
): List<VideoSpec> {
    require(width > 0 && height > 0)
    val high = allowHigh && display.hardware
    val auto = quality == Quality.AUTO
    val limit = quality.shortEdge ?: if (!auto) 2160 else if (promote && high) 1080 else 720
    val maxRate = minOf(refresh.coerceAtLeast(1), display.hz, when {
        !high || (auto && !promote) -> 30
        auto -> 60
        else -> 120
    })
    val long = maxOf(width, height)
    val short = minOf(width, height)
    return buildList {
        for (edge in listOf(2160, 1440, 1080, 720, 480, 360)) {
            if (edge > limit || (!high && edge > 1080)) continue
            val scale = minOf(1.0, minOf(edge, minOf(display.width, display.height)).toDouble() / short,
                minOf(edge * 16.0 / 9, maxOf(display.width, display.height).toDouble()) / long)
            fun even(n: Int) = ((n * scale + 0.00001).toInt() / 2 * 2).coerceAtLeast(64)
            val w = even(width)
            val h = even(height)
            val rates = listOf(120, 60, 30, 24).filter { it <= maxRate }.ifEmpty { listOf(maxRate) }
            for (fps in rates) {
                val bitrate = (w.toLong() * h * fps / 10).coerceIn(500_000, 80_000_000).toInt()
                val candidate = VideoSpec(w, h, fps, bitrate, codec)
                if (display.fits(candidate) && candidate !in this) add(candidate)
            }
        }
    }
}
