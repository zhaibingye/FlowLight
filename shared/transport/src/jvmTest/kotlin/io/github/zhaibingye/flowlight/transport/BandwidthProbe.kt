package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.MediaHeader
import io.github.zhaibingye.flowlight.core.Stream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Three minutes of loopback TCP with a paced reader. No desktop, codec, TLS or external route. */
object BandwidthProbe {
    @JvmStatic fun main(args: Array<String>) {
        val local = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, local).use { listener ->
            Socket(local, listener.localPort).use { writer ->
                listener.accept().use { reader ->
                    reader.soTimeout = 5000
                    reader.receiveBufferSize = 32768
                    writer.sendBufferSize = 32768
                    writer.tcpNoDelay = true
                    val start = System.nanoTime()
                    fun elapsed() = System.nanoTime() - start
                    fun capacity(ns: Long) = if (ns in 60_000_000_000L until 120_000_000_000L) 4 else 20
                    val drained = AtomicLong()
                    val receiver = CompletableFuture.runAsync {
                        reader.use {
                            val packet = ByteArray(8192)
                            val input = reader.getInputStream()
                            var due = 0L
                            while (true) {
                                val size = input.read(packet)
                                if (size < 0) break
                                val now = elapsed()
                                // Limit the debt after Windows timer jitter or an idle period.
                                due = maxOf(now - 16_000_000, due) + size * 8000L / capacity(now)
                                TimeUnit.NANOSECONDS.sleep(due - now)
                                drained.addAndGet(size.toLong())
                            }
                        }
                    }
                    val spec = VideoSpec(1920, 1080, 30, 6_220_800)
                    val rate = AdaptiveVideo(spec)
                    val sink = MediaSink(DataOutputStream(writer.getOutputStream()), Stream.VIDEO)
                    sink.send(ByteBuffer.allocate(4), 0, MediaHeader.CONFIG)
                    var written = MediaHeader.BYTES + 4L
                    var tick = 0L
                    var next = 0L
                    var frame = 0
                    var reduced = false
                    var peak = 0L
                    var settledPeak = 0L
                    var settledSamples = 0
                    val bytes = ByteBuffer.allocate(65536)
                    println("timeMs,capacityMbps,targetBps,fps,backlogBytes,windowMs,frames,writingMs,changed")
                    while (elapsed() < 180_000_000_000L) {
                        val now = elapsed()
                        if (now >= tick) {
                            val change = rate.update(sink, 10) // Control channel RTT held constant.
                            reduced = reduced || rate.reduced
                            val queued = written - drained.get()
                            peak = maxOf(peak, queued)
                            if (now in 90_000_000_000L until 120_000_000_000L) {
                                check(rate.target.bitrate < 4_000_000 && change == null)
                                settledPeak = maxOf(settledPeak, queued)
                                settledSamples++
                            }
                            val sample = rate.last
                            println("${now / 1_000_000},${capacity(now)},${rate.target.bitrate},${rate.target.fps},$queued," +
                                "${sample?.ms},${sample?.frames},${sample?.writingMs},${change != null}")
                            tick = now + 1_000_000_000
                        }
                        val mode = rate.target
                        val size = mode.bitrate / (8 * mode.fps)
                        bytes.clear().limit(size)
                        sink.send(bytes, now / 1000, if (frame++ == 0) MediaHeader.KEYFRAME else 0)
                        written += MediaHeader.BYTES + size
                        next = maxOf(next + 1_000_000_000 / mode.fps, elapsed())
                        TimeUnit.NANOSECONDS.sleep(next - elapsed())
                    }
                    writer.shutdownOutput()
                    receiver.get(5, TimeUnit.SECONDS)
                    check(written == drained.get())
                    println("frames=$frame peakSampledBytes=$peak reduced=$reduced restored=${rate.target == spec}")
                    println("settledSamples=$settledSamples settledPeakBytes=$settledPeak")
                    // Less than 100 ms of data at 4 Mbps throughout the settled phase.
                    check(settledSamples >= 25 && settledPeak < 50_000)
                    check(reduced && rate.target == spec)
                }
            }
        }
    }
}
