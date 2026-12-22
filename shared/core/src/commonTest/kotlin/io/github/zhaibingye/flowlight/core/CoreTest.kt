package io.github.zhaibingye.flowlight.core

import kotlin.test.*

class CoreTest {
    private fun MediaHeader.bytes() = ByteArray(32).also(::writeTo)
    private val config = MediaHeader(Stream.VIDEO, 1, 1u, 0u, 0u, 24)

    @Test fun specificationVector() {
        val bytes = "464c503101010020000000010000000000000000000000000000001800000000"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertContentEquals(bytes, config.bytes())
        assertEquals(config, MediaHeader.parse(bytes, Stream.VIDEO))
    }

    @Test fun unsignedValuesAndBoundaries() {
        val h = MediaHeader(Stream.VIDEO, 6, UInt.MAX_VALUE, UInt.MAX_VALUE, ULong.MAX_VALUE, 16777216)
        assertEquals(h, MediaHeader.parse(h.bytes(), Stream.VIDEO))
        val audio = MediaHeader(Stream.AUDIO, 0, 2u, 0u, 64000uL, 65536)
        assertEquals(audio, MediaHeader.parse(audio.bytes(), Stream.AUDIO))
    }

    @Test fun rejectsMalformedHeadersBeforeAllocation() {
        for (i in 0..31) assertFailsWith<IllegalArgumentException> {
            MediaHeader.parse(config.bytes().copyOf(i), Stream.VIDEO)
        }
        for ((index, value) in listOf(0 to 0, 4 to 2, 5 to 3, 5 to 8, 6 to 3, 7 to 0,
            11 to 0, 16 to 1, 24 to 255, 25 to 1, 27 to 0, 31 to 1)) {
            assertFailsWith<IllegalArgumentException> {
                MediaHeader.parse(config.bytes().also { it[index] = value.toByte() }, Stream.VIDEO)
            }
        }
        assertFailsWith<IllegalArgumentException> { config.copy(flags = 0, payloadBytes = 16777217) }
        assertFailsWith<IllegalArgumentException> { config.copy(stream = Stream.AUDIO, flags = 2) }
    }

    @Test fun keepsAspectRatio() {
        assertEquals(Size(1024, 576), Size(1280, 720).fitInside(Size(1024, 768)))
        assertEquals(Size(405, 720), Size(1080, 1920).fitInside(Size(1280, 720)))
        assertFailsWith<IllegalArgumentException> { Size(0, 720) }
    }

    @Test fun limitsUtf8Name() {
        assertTrue(validDeviceName("坚果投影仪"))
        assertTrue(validDeviceName("流".repeat(32)))
        for (name in listOf("", "   ", "a\nb", "x\u202ey", "光".repeat(33))) {
            assertFalse(validDeviceName(name))
        }
    }

    @Test fun savedPreferencesKeepTheFiveChoicesAndTolerateOldKeys() {
        assertEquals(listOf("自动", "480p", "720p", "1080p", "原画"), Quality.entries.map { it.label })
        for (quality in Quality.entries) {
            assertEquals(SenderPreferences(quality, false), SenderPreferences.from(quality.name, false))
        }
        assertEquals(SenderPreferences(), SenderPreferences.from("unknown", true))
    }
}
