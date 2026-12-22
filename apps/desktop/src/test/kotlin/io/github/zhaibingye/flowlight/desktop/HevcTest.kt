package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.core.MediaHeader
import io.github.zhaibingye.flowlight.transport.VideoSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class HevcTest {
    private val prefix = byteArrayOf(0, 0, 0, 1)
    private fun nal(type: Int) = byteArrayOf((type * 2).toByte(), 1, 3)
    private fun annex(type: Int) = prefix + nal(type)
    private val config = annex(32) + annex(33) + annex(34)

    @Test fun annexOrdersParametersAndWaitsForIdr() {
        val sent = mutableListOf<Pair<ByteArray, Int>>()
        val packets = VideoPackets(true) { data, flags -> sent += data to flags }
        packets.accept(annex(34) + annex(33) + annex(32) + annex(1))
        packets.accept(annex(21)) // CRA is not an IDR.
        assertTrue(sent.isEmpty())
        packets.accept(annex(39) + annex(19))
        packets.accept(annex(1))
        packets.accept(annex(20))
        assertContentEquals(config, sent.first().first)
        assertContentEquals(annex(39) + annex(19), sent[1].first)
        assertEquals(listOf(MediaHeader.CONFIG, MediaHeader.KEYFRAME, 0, MediaHeader.KEYFRAME), sent.map { it.second })
    }

    @Test fun lengthPrefixedDriverSamplesAndIncompleteConfiguration() {
        val sent = mutableListOf<ByteArray>()
        val header = ByteArray(23).also { it[0] = 1; it[21] = 3; it[22] = 3 }
        fun entry(type: Int) = byteArrayOf(type.toByte(), 0, 1, 0, 3) + nal(type)
        val packets = VideoPackets(true) { data, _ -> sent += data }
        packets.accept(header + entry(32) + entry(33) + entry(34))
        packets.accept(byteArrayOf(0, 0, 0, 3) + nal(20))
        packets.accept(annex(1))
        assertContentEquals(config, sent[0])
        assertContentEquals(annex(20), sent[1])
        assertContentEquals(annex(1), sent[2])
        val bad = VideoPackets(true) { _, _ -> fail("incomplete configuration sent") }
        assertFails { bad.accept(annex(33) + annex(34) + annex(19)) }
        assertFails { bad.accept(header + entry(32)) }
        assertFails { bad.accept(prefix + byteArrayOf(38)) }
    }

    @Test fun requiresBothHardwarePathsAndPreservesAvcFallback() {
        val avc = VideoSpec(1280, 720, 30, 2_000_000)
        val hevc = avc.copy(codec = "hevc")
        fun select(mode: Encoding, rx: Boolean, tx: Boolean) = chooseDesktopVideo(listOf(avc), mode,
            { it == avc || rx }, { tx })
        assertEquals(hevc, select(Encoding.HEVC, true, true))
        assertEquals(avc, select(Encoding.HEVC, false, true))
        assertEquals(avc, select(Encoding.HEVC, true, false))
        assertEquals(avc, select(Encoding.AUTO, true, true))
        assertEquals(avc, select(Encoding.AVC, true, true))
        assertNull(chooseDesktopVideo(listOf(avc.copy(fps = 60)), Encoding.HEVC, { true }, { false }))
    }

    @Test fun syntheticHardwareStreamWhenAvailable() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val root = Path.of("../../build/windows")
        WinNative.load(root)
        val path = root.resolve("synthetic-hevc.h265")
        Files.newOutputStream(path).use { output ->
            if (!WinNative.supportsVideo(1280, 720, 30, 3_000_000, true)) {
                println("HEVC hardware unavailable for this fixture")
                return
            }
            val video = WinNative.video(0, 0, 0, 1280, 720, 30, 3_000_000, true, true, true)
            try {
                assertTrue(WinNative.hardware(video))
                var frames = 0
                val packets = VideoPackets(true) { data, flags ->
                    output.write(data)
                    if (flags != MediaHeader.CONFIG) frames++
                }
                repeat(64) {
                    WinNative.poll(video)?.let(packets::accept)
                    Thread.sleep(16)
                }
                assertTrue(frames > 0)
                println("HEVC hardware fixture output $frames frames")
            } finally { WinNative.release(video) }
        }
    }
}
