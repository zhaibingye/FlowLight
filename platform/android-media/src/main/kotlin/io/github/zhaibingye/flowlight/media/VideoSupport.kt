package io.github.zhaibingye.flowlight.media

import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import io.github.zhaibingye.flowlight.transport.MediaSource
import io.github.zhaibingye.flowlight.transport.VideoSpec
import java.nio.ByteBuffer

fun hardwareHevc(spec: VideoSpec, encoder: Boolean): String? =
    if (spec.codec == "hevc") hardwareCodec(spec, encoder) else null

fun hardwareCodec(spec: VideoSpec, encoder: Boolean): String? {
    if (Build.VERSION.SDK_INT < 29) return null
    val mime = if (spec.codec == "hevc") MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
    return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
        info.isEncoder == encoder && info.isHardwareAccelerated &&
            info.supportedTypes.contains(mime) && runCatching {
                val caps = info.getCapabilitiesForType(mime)
                val video = requireNotNull(caps.videoCapabilities)
                video.areSizeAndRateSupported(spec.width, spec.height, spec.fps.toDouble()) &&
                    (!encoder || video.bitrateRange.contains(spec.bitrate))
            }.getOrDefault(false)
    }?.name
}

internal object NativeAvc {
    private val available by lazy { runCatching { System.loadLibrary("flowavc") }.isSuccess }
    private external fun open(surface: Surface, width: Int, height: Int, config: ByteArray): Long
    private external fun decode(handle: Long, input: ByteBuffer, size: Int): Int
    private external fun close(handle: Long)

    fun play(source: MediaSource, spec: VideoSpec, surface: Surface, config: ByteBuffer, presented: () -> Unit, held: () -> Boolean, before: (Long) -> Unit, after: (Int) -> Unit) {
        check(available && spec.codec == "avc")
        val handle = open(surface, spec.width, spec.height, config.array().copyOf(config.limit()))
        check(handle != 0L)
        try {
            val packet = ByteBuffer.allocateDirect(maxOf(512 * 1024, spec.width * spec.height * 2))
            var first = true
            while (!Thread.currentThread().isInterrupted && surface.isValid) {
                packet.clear()
                val frame = source.read(packet)
                before(frame.ptsUs.toLong())
                if (held()) continue
                val count = decode(handle, packet, frame.payloadBytes)
                check(count >= 0)
                after(count)
                if (first && count > 0) { first = false; presented() }
            }
        } finally { close(handle) }
    }
}
