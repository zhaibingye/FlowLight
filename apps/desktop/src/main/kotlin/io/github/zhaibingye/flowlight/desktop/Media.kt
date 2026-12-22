package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.MediaHeader
import io.github.zhaibingye.flowlight.transport.MediaSink
import io.github.zhaibingye.flowlight.transport.VideoSpec
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Normalize native encoder output into FLP Annex B configuration and access units. */
internal class VideoPackets(private val hevc: Boolean, private val send: (ByteArray, Int) -> Unit) {
    private var vps: ByteArray? = null
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var lengthSize = 0
    private var started = false
    private val startCode = byteArrayOf(0, 0, 0, 1)

    // Some hardware exposes an HEVCDecoderConfigurationRecord in MF_MT_MPEG_SEQUENCE_HEADER.
    private fun readHeader(data: ByteArray) {
        val input = ByteBuffer.wrap(data)
        fun u8() = input.get().toInt() and 255
        fun u16() = input.short.toInt() and 65535
        input.position(21)
        lengthSize = (u8() and 3) + 1
        repeat(u8()) {
            val type = u8() and 63
            repeat(u16()) {
                val size = u16()
                require(size in 2..input.remaining())
                val unit = ByteArray(size).also { input.get(it) }
                require((unit[0].toInt() shr 1 and 63) == type)
                when (type) {
                    32 -> vps = unit
                    33 -> sps = unit
                    34 -> pps = unit
                }
            }
        }
        require(!input.hasRemaining())
    }

    private fun units(data: ByteArray, consume: (Int, Int) -> Unit) {
        if (lengthSize != 0) {
            // A sequence header may accompany either length-prefixed or Annex B samples.
            var i = 0
            val ranges = mutableListOf<IntRange>()
            while (i + lengthSize <= data.size) {
                var length = 0
                repeat(lengthSize) { length = (length shl 8) or (data[i++].toInt() and 255) }
                if (length !in 2..(data.size - i)) break
                ranges += i until (i + length)
                i += length
            }
            if (ranges.isNotEmpty() && ranges.last().last == data.lastIndex) {
                ranges.forEach { consume(it.first, it.last + 1) }
                return
            }
        }
        var zeros = 0
        var begin = -1
        for (i in data.indices) {
            if (data[i].toInt() == 0) { zeros++; continue }
            if (zeros >= 2 && data[i].toInt() == 1) {
                if (begin >= 0 && begin < i - zeros) consume(begin, i - zeros)
                begin = i + 1
            }
            zeros = 0
        }
        require(begin in data.indices) { "Expected Annex B" }
        consume(begin, data.size)
    }

    fun accept(sample: ByteArray) {
        if (hevc && !started && lengthSize == 0 && sample.size >= 23 && sample[0].toInt() == 1) {
            readHeader(sample)
            return
        }
        val picture = ByteArrayOutputStream()
        var idr = false
        var slice = false
        units(sample) { begin, end ->
            val header = sample[begin].toInt()
            if (hevc) require(end - begin >= 2 && header >= 0 && (sample[begin + 1].toInt() and 7) != 0)
            val kind = if (hevc) header shr 1 and 63 else header and 31
            when {
                hevc && kind == 32 -> vps = sample.copyOfRange(begin, end)
                kind == (if (hevc) 33 else 7) -> sps = sample.copyOfRange(begin, end)
                kind == (if (hevc) 34 else 8) -> pps = sample.copyOfRange(begin, end)
                else -> {
                    val isIdr = if (hevc) kind == 19 || kind == 20 else kind == 5
                    val isSlice = if (hevc) kind <= 31 else kind == 1 || kind == 5
                    idr = idr || isIdr
                    slice = slice || isSlice
                    picture.write(startCode)
                    picture.write(sample, begin, end - begin)
                }
            }
        }
        if (!slice) return
        if (!started) {
            if (!idr) return
            val prefix = if (hevc) startCode + checkNotNull(vps) else byteArrayOf()
            send(prefix + startCode + checkNotNull(sps) + startCode + checkNotNull(pps), MediaHeader.CONFIG)
            started = true
        }
        send(picture.toByteArray(), if (idr) MediaHeader.KEYFRAME else 0)
    }
}

/** Measure capture and conversion separately from network writes and normal idle time. */
internal class CaptureLoad(private val fps: Int) {
    private var since: Long? = null
    private var polls = 0
    private var expensive = 0
    private var lastDropped = 0L
    private var strikes = 0

    fun sample(start: Long, end: Long, dropped: () -> Long): Boolean {
        val elapsed = end - (since ?: start.also { since = it })
        polls++
        if (end - start > 1_000_000_000L / fps) expensive++
        if (elapsed < 1_000_000_000L) return false
        val total = dropped()
        val busy = expensive >= 5 && expensive * 2 >= polls ||
            (total - lastDropped) * 5_000_000_000L >= fps * elapsed
        strikes = if (busy && elapsed <= 2_000_000_000L) strikes + 1 else 0
        since = end
        lastDropped = total
        expensive = 0
        polls = 0
        return strikes >= 3
    }
}

/** AAC-LC produces one access unit per 1024 PCM frames. MF may return several in a burst. */
internal class AudioPacketClock {
    private var baseUs = 0L
    private var packets = 0L
    private var lastUs = -1L

    fun restart() { packets = 0L }

    fun next(nowUs: Long): Long {
        // The poll time estimates the end of the first packet, not its start.
        val observed = (nowUs - 1_024_000_000L / 48_000).coerceAtLeast(0)
        val offset = packets * 1_024_000_000L / 48_000
        val error = observed - (baseUs + offset)
        if (packets == 0L || error > 100_000) {
            baseUs = maxOf(observed, lastUs + 1)
            packets = 0
        } else if (error < -40_000) {
            // Drain a lead after a long scheduler stall without reversing PTS.
            baseUs -= minOf(1_000, -error - 40_000)
        }
        lastUs = baseUs + packets * 1_024_000_000L / 48_000
        packets++
        return lastUs
    }
}

internal class MediaThreads(
    private val source: Source, private val spec: VideoSpec,
    private val test: Boolean = false, private val preferHardware: Boolean = true,
) : Closeable {
    @Volatile private var done = false
    @Volatile var paused = false
    @Volatile var muted = false
    @Volatile var audioTrack: MediaSink? = null
    private val refresh = java.util.concurrent.atomic.AtomicBoolean()
    fun requestKeyframe() { refresh.set(true) }
    @Volatile var status = 0
        private set
    @Volatile var failure: Throwable? = null
        private set
    @Volatile var hardware = false
        private set
    @Volatile var gpuConversion: Boolean? = null
        private set
    @Volatile var bitrate = spec.bitrate
    @Volatile var needsRestart = false
        private set
    @Volatile var overloaded = false
        private set
    @Volatile var audioFailed = false
        private set
    @Volatile var frames = 0
        private set
    @Volatile var packets = 0
        private set
    private val workers = mutableListOf<Thread>()
    private val initialized = CountDownLatch(1)

    fun start(video: MediaSink, audio: MediaSink?) {
        val origin = System.nanoTime()
        fun elapsedUs() = (System.nanoTime() - origin) / 1000
        workers += thread(name = "FlowLight video", isDaemon = true) {
            try {
                val handle = WinNative.video(source.handle, source.pid, source.tid, spec.width,
                    spec.height, spec.fps, spec.bitrate, test, preferHardware, spec.codec == "hevc")
                try {
                    hardware = WinNative.hardware(handle)
                    val load = if (spec.fps > 30) CaptureLoad(spec.fps) else null
                    var lastPicture = System.nanoTime()
                    var lastCheck = lastPicture
                    var applied = spec.bitrate
                    val packets = VideoPackets(spec.codec == "hevc") { bytes, flag ->
                        if (!paused && !done) {
                            video.send(ByteBuffer.wrap(bytes), if (flag == MediaHeader.CONFIG) 0L else elapsedUs(), flag)
                            if (flag != MediaHeader.CONFIG) {
                                frames++
                                lastPicture = System.nanoTime()
                            }
                            initialized.countDown()
                        }
                    }
                    while (!done) {
                        status = WinNative.status(handle)
                        if (status == 2) break
                        if (paused || status != 0) { lastPicture = System.nanoTime(); Thread.sleep(60); continue }
                        // Media Foundation transforms belong to this worker. Unsupported requests
                        // retain the periodic IDR and the existing first-presentation timeout.
                        if (refresh.getAndSet(false)) WinNative.requestKeyframe(handle)
                        val target = bitrate
                        if (applied != target) {
                            if (!WinNative.setBitrate(handle, target)) needsRestart = true
                            applied = target
                        }
                        val start = System.nanoTime()
                        val until = start + 1_000_000_000L / spec.fps
                        val data = WinNative.poll(handle)
                        if (!test && data != null && (gpuConversion == null || start - lastCheck >= 1_000_000_000L)) {
                            gpuConversion = WinNative.gpuConversion(handle)
                            lastCheck = start
                        }
                        if (load != null && !overloaded) {
                            overloaded = load.sample(start, System.nanoTime()) { WinNative.busyDrops(handle) }
                        }
                        if (data != null && !paused && !done) packets.accept(data)
                        if (hardware && System.nanoTime() - lastPicture > 2_500_000_000L) {
                            error("Hardware encoder stalled")
                        }
                        val wait = until - System.nanoTime()
                        if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait)
                    }
                } finally { WinNative.release(handle) }
            } catch (error: Throwable) {
                if (!done && !paused) failure = error
            } finally { initialized.countDown() }
        }
        if (source.window) return
        audioTrack = audio
        workers += thread(name = "FlowLight AAC", isDaemon = true) {
            try {
                initialized.await()
                if (done || failure != null) return@thread
                val clock = AudioPacketClock()
                var configured: MediaSink? = null
                while (!done) {
                    val sink = audioTrack
                    if (paused || muted || sink == null) { Thread.sleep(40); continue }
                    fun active() = !done && !paused && !muted && sink === audioTrack
                    try {
                        if (configured !== sink) {
                            sink.send(ByteBuffer.wrap(byteArrayOf(0x11, 0x90.toByte())), 0, MediaHeader.CONFIG)
                            configured = sink
                        }
                        if (!active()) continue
                        val handle = WinNative.audio(test)
                        clock.restart()
                        try {
                            while (active()) {
                                val data = WinNative.poll(handle)
                                if (data != null && active()) {
                                    sink.send(ByteBuffer.wrap(data), clock.next(elapsedUs()), 0)
                                    packets++
                                }
                                if (test) Thread.sleep(21) else if (data == null) Thread.sleep(4)
                            }
                        } finally { WinNative.release(handle) }
                    } catch (e: java.io.IOException) {
                        if (active()) throw e
                    }
                }
            } catch (error: Throwable) {
                if (!done) {
                    if (error is java.io.IOException) failure = error else audioFailed = true
                }
            }
        }
    }

    override fun close() {
        done = true
        audioTrack = null
        workers.forEach { it.interrupt() }
        workers.forEach { it.join(500) }
    }
}

/** Only synthetic gradients and PCM are passed to the encoders. No screen or sound device is opened. */
internal fun checkEncoders() {
    for (preferHardware in listOf(true, false)) {
        var frames = 0
        val avc = VideoPackets(false) { _, flags -> if (flags != MediaHeader.CONFIG) frames++ }
        val video = WinNative.video(0, 0, 0, 640, 360, 30, 1_500_000, true, preferHardware, false)
        try {
            if (!preferHardware) check(!WinNative.hardware(video))
            repeat(36) {
                if (it == 18) WinNative.setBitrate(video, 1_000_000)
                WinNative.poll(video)?.let(avc::accept)
                if (WinNative.hardware(video)) Thread.sleep(16)
            }
            check(frames > 0) { "AVC unavailable" }
            check(!WinNative.gpuConversion(video)) // Fixture frames are already NV12.
            check(WinNative.busyDrops(video) in 0..36L)
        } finally { WinNative.release(video) }
    }
    var audio = 0
    val sound = WinNative.audio(true)
    try { repeat(24) { if (WinNative.poll(sound) != null) audio++ } } finally { WinNative.release(sound) }
    check(audio > 0) { "AAC unavailable" }
    val probe = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
    check(probe.contentEquals(WinNative.protect(WinNative.protect(probe, true), false)))
    check(createIdentity().certificate.publicKey.algorithm == "EC")
}
