package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.Quality
import io.github.zhaibingye.flowlight.transport.*
import java.nio.file.Path

internal object WinNative {
    external fun dnsOpen(index: Int, service: String?): Long
    external fun dnsNext(pointer: Long): Array<String>?
    external fun dnsClose(pointer: Long)
    fun load(root: Path) = System.load(root.resolve("flowlight.dll").toAbsolutePath().toString())
    external fun supportsVideo(w: Int, h: Int, fps: Int, bitrate: Int, hevc: Boolean): Boolean
    external fun sources(windows: Boolean): Array<String>
    external fun preview(handle: Long, pid: Int, tid: Int): ByteArray?
    external fun video(handle: Long, pid: Int, tid: Int, width: Int, height: Int, fps: Int, bitrate: Int, test: Boolean, hardware: Boolean, hevc: Boolean): Long
    external fun hardware(pointer: Long): Boolean
    external fun gpuConversion(pointer: Long): Boolean
    external fun busyDrops(pointer: Long): Long
    external fun requestKeyframe(pointer: Long): Boolean
    external fun setBitrate(pointer: Long, bitrate: Int): Boolean
    external fun audio(test: Boolean): Long
    external fun poll(pointer: Long): ByteArray?
    external fun status(pointer: Long): Int
    external fun sourcePresent(handle: Long, pid: Int, tid: Int): Boolean
    external fun release(pointer: Long)
    external fun protect(data: ByteArray, seal: Boolean): ByteArray
    external fun hotkey(id: Int, key: Int): Boolean
    external fun command(): Int
}

internal data class Source(val handle: Long, val pid: Int, val tid: Int, val width: Int, val height: Int, val name: String, val hz: Int = 30) {
    val window get() = pid != 0
    fun modes(quality: Quality, display: DisplayCaps, high: Boolean = true, promote: Boolean = false, codec: String = "avc") =
        videoModes(width, height, hz, quality, display, codec = codec, allowHigh = high, promote = promote)

    companion object {
        fun list(windows: Boolean) = WinNative.sources(windows).mapIndexed { index, record ->
            val p = record.split('|', limit = 7)
            Source(p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toInt(),
                if (windows) p[6] else "显示器 ${index+1}" + if (index == 0) " · 主屏" else "", p[5].toInt())
        }
    }
}
