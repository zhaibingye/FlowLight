package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.MediaHeader
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.sender.ui.CastStage
import io.github.zhaibingye.flowlight.transport.*
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.*

/** Real Media Foundation encoders with generated NV12 and PCM only. No WGC or WASAPI access. */
class LiveMediaTest {
    @Test fun nativeRefreshRequestKeepsTheSoftwareEncoderRunning() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        WinNative.load(Path.of("../../build/windows"))
        val handle = WinNative.video(0, 0, 0, 640, 360, 30, 1_500_000, true, false, false)
        try {
            var pictures = 0
            val keys = mutableListOf<Int>()
            val packets = VideoPackets(false) { _, flags ->
                if (flags == MediaHeader.KEYFRAME) keys.add(pictures)
                if (flags != MediaHeader.CONFIG) pictures++
            }
            var accepted = false
            repeat(36) { i ->
                if (i == 12) accepted = WinNative.requestKeyframe(handle)
                WinNative.poll(handle)?.let(packets::accept)
            }
            assertTrue(pictures > 12)
            assertEquals(0, keys.first())
            // The native driver may decline a refresh. Verify that periodic encoding survives.
            println("Synthetic AVC request at input 12, accepted=$accepted, IDR indices=$keys")
        } finally { WinNative.release(handle) }
    }

    @Test fun muteAndProtectedResumeKeepOneAuthenticatedControlConnection() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        WinNative.load(Path.of("../../build/windows"))
        val local = InetAddress.getLoopbackAddress()
        val progress = LinkedBlockingQueue<Progress>()
        val pin = CompletableFuture<CharArray>()
        val pictures = LinkedBlockingQueue<Pair<MediaSource, () -> Unit>>()
        val tracks = LinkedBlockingQueue<MediaSource>()
        val muted = AtomicInteger()
        val authentications = AtomicInteger()
        val events = object : LiveReceiver {
            override val acceptsHold = true
            override fun pin(value: String) = pin.complete(value.toCharArray())
            override fun authenticated() { authentications.incrementAndGet() }
            override fun hold(hidden: Boolean) = true
            override fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit) {
                pictures.add(video to presented)
                if (audio != null) tracks.add(audio)
            }
            override fun changeAudio(source: MediaSource?): Boolean {
                if (source == null) muted.incrementAndGet() else tracks.add(source)
                return true
            }
            override fun ended(interrupted: Boolean) = Unit
        }
        val server = CastServer(createIdentity(), events, ServerSocket(0, 4, local)) { it == local }
        val listener = thread { server.listen() }
        val cast = DesktopSession(Source(0, 0, 0, 640, 360, "fixture"),
            SenderPreferences(audio = true, reconnect = false), null, null,
            fixturePort = server.port, update = progress::offer)
        val sender = thread { cast.run() }
        val readers = Executors.newCachedThreadPool()
        fun await(ready: (Progress) -> Boolean) {
            val until = System.nanoTime() + 10_000_000_000L
            while (System.nanoTime() < until) {
                val state = progress.poll(200, TimeUnit.MILLISECONDS) ?: continue
                check(state.stage != CastStage.Idle) { "Stopped during synthetic playback" }
                if (ready(state)) return
            }
            fail("No confirmation")
        }
        val readersList = mutableListOf<Future<*>>()
        fun readTrack(source: MediaSource, isVideo: Boolean, id: UInt) {
            val ready = CompletableFuture<Unit>()
            val first = readers.submit {
                val sample = ByteBuffer.allocate(if (isVideo) 1024 * 1024 else 65536)
                val config = source.read(sample)
                check(config.configId == id && config.flags == MediaHeader.CONFIG)
                val frame = source.read(sample.clear())
                check(frame.sequence == 1u && (!isVideo || frame.flags == MediaHeader.KEYFRAME))
                ready.complete(Unit)
                while (!Thread.currentThread().isInterrupted) {
                    try { source.read(sample.clear()) } catch (_: java.io.IOException) { break }
                }
            }
            readersList.add(first)
            ready.get(6, TimeUnit.SECONDS)
        }
        try {
            await { it.stage == CastStage.Pin }
            cast.submit(pin.get(3, TimeUnit.SECONDS), false)
            for (id in 1u..2u) {
                val (source, show) = checkNotNull(pictures.poll(8, TimeUnit.SECONDS))
                readTrack(source, true, id)
                readTrack(checkNotNull(tracks.poll(3, TimeUnit.SECONDS)), false, id)
                if (id == 1u) Thread.sleep(1400) // Let the receiver request a fresh IDR during startup.
                show()
                await { it.mode == Mode.LIVE && it.canMute && !it.muted }
                cast.mute()
                await { it.muted && it.canMute }
                assertEquals(id.toInt(), muted.get())
                val before = source.bytesRead
                cast.mute()
                await { it.canMute && !it.muted }
                readTrack(checkNotNull(tracks.poll(3, TimeUnit.SECONDS)), false, id)
                val end = System.nanoTime() + 2_000_000_000L
                while (source.bytesRead == before && System.nanoTime() < end) Thread.sleep(10)
                assertTrue(source.bytesRead > before)
                if (id == 1u) {
                    cast.toggle(Mode.FROZEN)
                    await { it.mode == Mode.FROZEN }
                    cast.toggle(Mode.HIDDEN)
                    await { it.mode == Mode.HIDDEN }
                    // A global sound shortcut during a hold must not change the resumed audio state.
                    cast.mute()
                    cast.toggle(Mode.HIDDEN)
                }
            }
            assertEquals(1, authentications.get())
            assertTrue(pictures.isEmpty())
            cast.cancel()
            sender.join(4000)
            assertFalse(sender.isAlive)
            readersList.forEach { it.get(3, TimeUnit.SECONDS) }
        } finally {
            cast.cancel()
            server.close()
            readers.shutdownNow()
            sender.join(4000)
            listener.join(4000)
        }
    }
}
