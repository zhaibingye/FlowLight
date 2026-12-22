package io.github.zhaibingye.flowlight.transport

/** Counters for one video socket only. The encoder and control loop run on different threads. */
internal class WriteMeter {
    private var pending: Long? = null
    private var frames = 0
    private var bytes = 0L
    private var blocked = 0L

    @Synchronized fun begin(now: Long) { pending = now }
    @Synchronized fun end(now: Long, size: Int) {
        blocked += now - (pending ?: now)
        pending = null
        bytes += size
        frames++
    }

    @Synchronized fun take(now: Long, elapsedMs: Long, rttMs: Long): LinkSample {
        val stalled = pending?.let { now - it } ?: 0
        val result = LinkSample(elapsedMs, frames, bytes, (blocked + stalled) / 1_000_000,
            stalled / 1_000_000, rttMs)
        if (pending != null) pending = now
        blocked = 0
        frames = 0
        bytes = 0
        return result
    }
}

internal data class LinkSample(
    val ms: Long, val frames: Int, val bytes: Long, val writingMs: Long,
    val stalledMs: Long, val rttMs: Long,
)

/** An optional, verified upgrade can follow the conservative starting mode. Only this session keeps the resulting ladder position. */
class AdaptiveVideo(private val ceiling: VideoSpec, upgrade: VideoSpec? = null) {
    private val levels = buildList {
        if (upgrade != null && upgrade != ceiling) add(upgrade)
        add(ceiling)
        add(ceiling.copy(bitrate = maxOf(100_000, ceiling.bitrate * 4 / 5)))
        // Leave headroom to drain already buffered frames after the first cut fails.
        add(ceiling.copy(bitrate = maxOf(100_000, ceiling.bitrate * 3 / 5)))
        for (fps in listOf(60, 30, 24)) {
            val mode = last()
            // A lower frame rate alone won't reduce the requested CBR on a saturated link.
            if (mode.fps > fps) add(mode.copy(fps = fps,
                bitrate = maxOf(100_000, (mode.bitrate.toLong() * fps / mode.fps).toInt())))
        }
        for (edge in listOf(1440, 1080, 720, 480, 360)) {
            val ratio = minOf(edge.toDouble() / minOf(ceiling.width, ceiling.height),
                (edge * 16.0 / 9) / maxOf(ceiling.width, ceiling.height))
            if (ratio >= 1) continue
            fun even(n: Int) = ((n * ratio).toInt() / 2 * 2).coerceAtLeast(64)
            val w = even(ceiling.width)
            val h = even(ceiling.height)
            add(last().copy(width = w, height = h, bitrate = minOf(last().bitrate, maxOf(300_000, w*h*2))))
        }
        add(last().copy(fps = minOf(18, ceiling.fps), bitrate = minOf(last().bitrate, 360_000)))
        add(last().copy(fps = minOf(12, ceiling.fps), bitrate = minOf(last().bitrate, 240_000)))
    }.distinct()
    private val initial = levels.indexOf(ceiling)
    private var step = initial
    internal var last: LinkSample? = null
        private set
    fun statistics(): String = last?.let {
        val frames = it.frames * 1000L / it.ms
        val kbps = it.bytes * 8 / it.ms
        "发送 $frames 帧/秒 · $kbps kbps · 往返 ${it.rttMs} ms"
    }.orEmpty()
    private var previous = 0L
    private var bestRtt = Long.MAX_VALUE
    private var poor = 0
    private var constrainedMs = 0L
    private var stableMs = 0L
    private val retryAfter = LongArray(levels.size)
    private var lastReductionMs: Long? = null
    val target get() = levels[step]
    val reduced get() = step > initial

    /** Reset the sampling window, keeping the original RTT floor across changes on this route. */
    fun resetWindow() {
        previous = 0
        last = null
        poor = 0
        constrainedMs = 0
        stableMs = 0
    }

    fun update(video: MediaSink, rttMs: Long): VideoSpec? {
        val now = System.nanoTime()
        if (previous == 0L) {
            video.meter.take(now, 0, 0)
            previous = now
            return null
        }
        val elapsed = (now - previous) / 1_000_000
        if (elapsed < 950) return null
        previous = now
        return observe(video.meter.take(now, elapsed, rttMs), now / 1_000_000)
    }

    internal fun observe(sample: LinkSample, nowMs: Long): VideoSpec? {
        last = sample
        bestRtt = minOf(bestRtt, sample.rttMs)
        val busy = sample.writingMs * 100 / sample.ms
        // A low-resolution animation can take less than 6 KiB/s even at full cadence.
        // Discount the 2 fps idle refresh, then scale the activity floor to this level.
        val cadence = sample.frames * 1000L / sample.ms
        val bytesPerSecond = sample.bytes * 1000L / sample.ms
        val active = cadence >= 5 && (bytesPerSecond >= maxOf(512, target.bitrate / 1600) ||
            (cadence * 3 >= target.fps * 2 && sample.bytes >= sample.frames * 16L))
        val delayed = sample.rttMs >= maxOf(120, bestRtt + 80)
        val overloaded = sample.stalledMs >= 300 || busy >= 55 || (delayed && (busy >= 15 || active))
        poor = if (overloaded) poor + 1 else 0
        // TCP may accept batches and then block for part of each frame period.
        // A busy writer AND reduced cadence distinguish this from sparse slides.
        val constrained = active && busy >= 20 && cadence * 10 < target.fps * 9 &&
            bytesPerSecond >= target.bitrate / 16
        constrainedMs = if (constrained) constrainedMs + minOf(1500L, sample.ms) else 0
        stableMs = if (active && busy < 20 && !delayed) stableMs + minOf(2000L, sample.ms) else 0
        if ((poor >= 2 || constrainedMs >= 3000) && step < levels.lastIndex) {
            // A second cut before a stable window means the route is still saturated.
            val repeated = lastReductionMs?.let { nowMs - it in 0L..10_000L } == true
            retryAfter[step] = nowMs + if (repeated) 60_000 else 30_000
            lastReductionMs = nowMs
            step++
        } else if (stableMs >= 10_000 && step > 0 && nowMs >= retryAfter[step-1]) {
            step--
        } else return null
        poor = 0
        constrainedMs = 0
        stableMs = 0
        return target
    }
}
