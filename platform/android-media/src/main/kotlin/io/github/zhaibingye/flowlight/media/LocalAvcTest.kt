package io.github.zhaibingye.flowlight.media

import android.content.res.Resources
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Debug
import android.view.Surface
import java.io.IOException
import java.util.concurrent.TimeUnit

data class DecoderReport(
    val name: String,
    val hardware: Boolean?,
    val frames: Int,
    val firstSubmitMs: Long,
    val elapsedMs: Long,
    val beforePssKb: Long,
    val playbackPssKb: Long,
    val releasedPssKb: Long,
)

/** Owns all media objects for one run. Only call on a dedicated worker thread. */
class LocalAvcTest(private val resources: Resources, private val sample: Int) {
    fun play(surface: Surface): DecoderReport {
        val before = Debug.getPss()
        val started = System.nanoTime()
        val extractor = MediaExtractor()
        val result = try {
            resources.openRawResourceFd(sample).use { fd ->
                extractor.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
            }
            val video = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC
            }
            extractor.selectTrack(video)
            runDecoder(extractor, surface, before, started)
        } finally {
            extractor.release()
        }
        return result.copy(releasedPssKb = Debug.getPss())
    }

    private fun runDecoder(extractor: MediaExtractor, surface: Surface, before: Long, started: Long): DecoderReport {
        val format = extractor.getTrackFormat(extractor.sampleTrackIndex)
        val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
            !it.isEncoder && it.supportedTypes.contains(MediaFormat.MIMETYPE_VIDEO_AVC)
        }.sortedBy { hardware(it) == false }
        var lastFailure: Exception? = null
        for (info in decoders) {
            ensureActive(surface)
            val codec = try {
                open(info, format, surface)
            } catch (failure: Exception) {
                lastFailure = failure
                continue
            }
            try {
                return decode(codec, extractor, surface, info, before, started)
            } finally {
                try { codec.stop() } finally { codec.release() }
            }
        }
        throw IOException("AVC decoder unavailable", lastFailure)
    }

    private fun open(info: MediaCodecInfo, format: MediaFormat, surface: Surface): MediaCodec {
        val codec = MediaCodec.createByCodecName(info.name)
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
            return codec
        } catch (failure: Throwable) {
            codec.release()
            throw failure
        }
    }

    private fun ensureActive(surface: Surface) {
        if (Thread.currentThread().isInterrupted || !surface.isValid) throw InterruptedException()
    }

    private fun decode(
        codec: MediaCodec, extractor: MediaExtractor, surface: Surface, info: MediaCodecInfo,
        before: Long, started: Long,
    ): DecoderReport {
        val buffer = MediaCodec.BufferInfo()
        var eof = false
        var frames = 0
        var first = 0L
        var origin = 0L
        var playing = 0L
        var progress = System.nanoTime()
        while (true) {
            ensureActive(surface)
            if (System.nanoTime() - progress > 5_000_000_000L) throw IOException("AVC timeout")
            if (!eof) {
                val index = codec.dequeueInputBuffer(2_000L)
                if (index >= 0) {
                    val input = checkNotNull(codec.getInputBuffer(index))
                    input.clear()
                    val bytes = extractor.readSampleData(input, 0)
                    if (bytes < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eof = true
                    } else {
                        codec.queueInputBuffer(index, 0, bytes, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(buffer, 5_000L)
            if (index < 0) continue
            val render = buffer.size > 0 && buffer.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            if (render) {
                val pts = buffer.presentationTimeUs * 1_000L
                if (frames == 0) origin = System.nanoTime() - pts
                val delay = origin + pts - System.nanoTime()
                if (delay > 0) TimeUnit.NANOSECONDS.sleep(delay)
                ensureActive(surface)
            }
            codec.releaseOutputBuffer(index, render)
            progress = System.nanoTime()
            if (render) {
                if (frames == 0) first = progress
                frames++
                if (frames == 120) playing = Debug.getPss()
            }
            if (buffer.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        check(frames > 0)
        return DecoderReport(info.name, hardware(info), frames, (first - started) / 1_000_000,
            (System.nanoTime() - started) / 1_000_000, before, playing, 0)
    }

    private fun hardware(info: MediaCodecInfo): Boolean? = when {
        Build.VERSION.SDK_INT >= 29 -> info.isHardwareAccelerated
        info.name.startsWith("OMX.google.") || info.name.startsWith("c2.android.") -> false
        else -> null // Older platforms don't expose a reliable hardware classification.
    }
}
