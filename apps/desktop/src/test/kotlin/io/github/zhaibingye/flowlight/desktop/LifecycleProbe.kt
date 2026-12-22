package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.MediaHeader
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.sender.ui.CastStage
import io.github.zhaibingye.flowlight.transport.*
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlin.concurrent.thread

/** Windows test entry point only. Both endpoints stay on loopback and use ephemeral identities. */
object LifecycleProbe {
    private val beginning = System.nanoTime()
    private fun mediaWorkers() = Thread.getAllStackTraces().keys.count {
        it.isAlive && it.name in setOf("FlowLight video", "FlowLight AAC")
    }

    private fun until(block: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!block()) {
            check(System.nanoTime() < end) { "Resource or stream did not reach the expected state" }
            Thread.sleep(25)
        }
    }

    private class Sink : LiveReceiver, AutoCloseable {
        val pins = LinkedBlockingQueue<CharArray>()
        val stopped = LinkedBlockingQueue<Boolean>()
        val active = AtomicInteger()
        val streams = AtomicInteger()
        val restored = AtomicInteger()
        val frames = AtomicLong()
        val samples = AtomicLong()
        val failed = AtomicBoolean()
        private val readers = Executors.newFixedThreadPool(2)
        override fun pin(value: String) = pins.offer(value.toCharArray())
        override val acceptsHold = true
        override fun authenticated() = Unit
        override fun hold(hidden: Boolean) = true
        override fun recovering(rotation: Boolean) { check(!rotation); restored.incrementAndGet() }
        override fun ended(interrupted: Boolean) { stopped.offer(interrupted) }
        override fun changeAudio(source: MediaSource?): Boolean {
            if (source != null) consume(source, null)
            return true
        }
        override fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit) {
            streams.incrementAndGet()
            consume(video, presented)
            if (audio != null) consume(audio, null)
        }
        private fun consume(source: MediaSource, show: (() -> Unit)?) {
            active.incrementAndGet()
            readers.execute {
                try {
                    val buffer = ByteBuffer.allocate(if (show == null) 65536 else 1024 * 1024)
                    check(source.read(buffer).flags == MediaHeader.CONFIG)
                    while (true) {
                        val frame = source.read(buffer.clear())
                        if (show == null) samples.incrementAndGet()
                        else {
                            if (frame.sequence == 1u) {
                                check(frame.flags == MediaHeader.KEYFRAME)
                                show()
                            }
                            frames.incrementAndGet()
                        }
                    }
                } catch (_: IOException) {
                    // Closing a stream intentionally interrupts the blocked TLS read.
                } catch (_: Exception) { failed.set(true) }
                finally { active.decrementAndGet() }
            }
        }
        fun drained() = until { active.get() == 0 && mediaWorkers() == 0 }
        override fun close() {
            readers.shutdownNow()
            check(readers.awaitTermination(5, TimeUnit.SECONDS))
            check(!failed.get())
        }
    }

    private fun report(step: String, round: Int, sink: Sink) {
        val jvm = Runtime.getRuntime()
        val heapKiB = (jvm.totalMemory() - jvm.freeMemory()) / 1024
        val elapsed = (System.nanoTime() - beginning) / 1_000_000
        val workers = mediaWorkers()
        println("CHECK ${ProcessHandle.current().pid()} $step $round $elapsed $heapKiB " +
            "$workers ${sink.active} ${sink.frames} ${sink.samples} ${sink.streams} ${sink.restored}")
    }

    private fun cycle(round: Int, server: CastServer, sink: Sink, playSeconds: Int, holdSeconds: Int) {
        val states = LinkedBlockingQueue<Progress>()
        val cast = DesktopSession(Source(0, 0, 0, 640, 360, "synthetic"),
            SenderPreferences(audio = true, reconnect = true), null, null,
            fixturePort = server.port, update = states::offer)
        val sender = thread(name = "Probe control", isDaemon = true) { cast.run() }
        fun await(predicate: (Progress) -> Boolean) {
            val end = System.nanoTime() + 22_000_000_000L
            while (System.nanoTime() < end) {
                val state = states.poll(200, TimeUnit.MILLISECONDS) ?: continue
                check(state.stage != CastStage.Idle) { "Unexpected stop in cycle $round" }
                if (predicate(state)) return
            }
            error("No confirmation in cycle $round")
        }
        fun live() {
            await { it.controls && it.mode == Mode.LIVE && it.canMute && !it.muted }
            val n = sink.samples.get()
            until { sink.samples.get() > n }
        }
        try {
            await { it.stage == CastStage.Pin }
            cast.submit(checkNotNull(sink.pins.poll(3, TimeUnit.SECONDS)), false)
            live()
            cast.mute()
            await { it.canMute && it.muted }
            until { sink.active.get() == 1 }
            cast.mute()
            live()
            if (round % 3 == 0) {
                server.mediaLost()
                await { it.stage == CastStage.Reconnecting }
                live()
            }
            var remaining = playSeconds
            while (remaining > 0) {
                val window = minOf(15, remaining)
                val frames = sink.frames.get()
                val samples = sink.samples.get()
                Thread.sleep(window * 1000L)
                check(sender.isAlive && sink.frames.get() > frames && sink.samples.get() > samples)
                check(states.none { it.stage != CastStage.Live })
                states.clear()
                report("play", round, sink)
                remaining -= window
            }
            cast.toggle(Mode.FROZEN)
            await { it.mode == Mode.FROZEN }
            cast.toggle(Mode.HIDDEN)
            await { it.mode == Mode.HIDDEN }
            sink.drained()
            val streams = sink.streams.get()
            if (round % 3 == 1) {
                server.mediaLost()
                await { it.stage == CastStage.Reconnecting }
                await { it.controls && it.mode == Mode.HIDDEN }
            }
            if (holdSeconds > 0) {
                Thread.sleep(holdSeconds * 1000L)
                check(sender.isAlive && states.none { it.stage != CastStage.Live })
                report("held", round, sink)
            }
            check(streams == sink.streams.get() && sink.active.get() == 0 && mediaWorkers() == 0)
            if (round % 3 != 2 || holdSeconds > 0) {
                cast.toggle(Mode.HIDDEN)
                live()
                check(sink.streams.get() == streams + 1)
            }
            repeat(3) { cast.cancel() }
            sender.join(5000)
            check(!sender.isAlive && sink.stopped.poll(3, TimeUnit.SECONDS) == false)
            sink.drained()
            check(!sink.failed.get() && sink.pins.isEmpty() && sink.stopped.isEmpty())
        } finally {
            cast.cancel()
            sender.join(4000)
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        WinNative.load(Path.of(args[0]))
        val rounds = args[1].toInt().also { require(it in 1..500) }
        val play = args[2].toInt().also { require(it in 0..86400) }
        val hold = args[3].toInt().also { require(it in 0..3600) }
        val local = InetAddress.getLoopbackAddress()
        Sink().use { sink ->
            val server = CastServer(createIdentity(), sink, ServerSocket(0, 4, local)) { it == local }
            val listener = thread(name = "Probe listener", isDaemon = true) { server.listen() }
            try {
                for (i in 1..rounds) {
                    cycle(i, server, sink, if (i == rounds) play else 0, if (i == rounds) hold else 0)
                    System.gc() // Only sample reachable heap between sessions, never during playback.
                    report("idle", i, sink)
                    if (i < rounds) Thread.sleep(1100) // Receiver admission interval.
                }
            } finally {
                server.close()
                listener.join(4000)
            }
            until { !listener.isAlive && Thread.getAllStackTraces().keys.none { it.isAlive && it.name == "FLP session" } }
            check(sink.restored.get() == (1..rounds).count { it % 3 != 2 })
            report("closed", rounds, sink)
        }
        println("PASS lifecycle")
    }
}
