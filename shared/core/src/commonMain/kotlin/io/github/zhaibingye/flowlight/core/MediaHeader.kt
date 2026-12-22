package io.github.zhaibingye.flowlight.core

/** FLP 1.0 section 4. Validate before allocating or reading a payload. */
enum class Stream(val wire: Int) { VIDEO(1), AUDIO(2) }

data class MediaHeader(
    val stream: Stream,
    val flags: Int,
    val configId: UInt,
    val sequence: UInt,
    val ptsUs: ULong,
    val payloadBytes: Int,
) {
    init {
        require(flags in 0..7 && flags and 3 != 3)
        require(stream == Stream.VIDEO || flags and KEYFRAME == 0)
        require(configId != 0u)
        val config = flags and CONFIG != 0
        require(!config || ptsUs == 0uL)
        val limit = if (config || stream == Stream.AUDIO) 65536 else 16 * 1024 * 1024
        require(payloadBytes in 1..limit)
    }

    fun writeTo(dst: ByteArray) {
        require(dst.size == BYTES)
        dst.put(0, MAGIC, 4)
        dst[4] = stream.wire.toByte()
        dst[5] = flags.toByte()
        dst.put(6, BYTES.toULong(), 2)
        dst.put(8, configId.toULong(), 4)
        dst.put(12, sequence.toULong(), 4)
        dst.put(16, ptsUs, 8)
        dst.put(24, payloadBytes.toULong(), 4)
        dst.put(28, 0uL, 4)
    }

    companion object {
        const val BYTES = 32
        const val CONFIG = 1
        const val KEYFRAME = 2
        const val DISCONTINUITY = 4
        private const val MAGIC = 0x464c5031uL

        fun parse(header: ByteArray, expected: Stream): MediaHeader {
            require(header.size == BYTES)
            require(header.read(0, 4) == MAGIC && header.read(6, 2) == BYTES.toULong())
            require(header[4].toInt() == expected.wire && header.read(28, 4) == 0uL)
            return MediaHeader(expected, header[5].toInt(), header.read(8, 4).toUInt(),
                header.read(12, 4).toUInt(), header.read(16, 8), header.read(24, 4).toInt())
        }
    }
}

private fun ByteArray.put(offset: Int, value: ULong, count: Int) {
    for (i in 0 until count) this[offset + i] = (value shr (8 * (count - i - 1))).toByte()
}

private fun ByteArray.read(offset: Int, count: Int): ULong {
    var result = 0uL
    for (i in offset until offset + count) result = (result shl 8) or this[i].toUByte().toULong()
    return result
}
