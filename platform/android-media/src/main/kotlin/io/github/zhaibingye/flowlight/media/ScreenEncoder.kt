package io.github.zhaibingye.flowlight.media

import androidx.annotation.RequiresApi
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.projection.MediaProjection
import android.os.Build
import android.view.Surface
import io.github.zhaibingye.flowlight.core.*
import io.github.zhaibingye.flowlight.transport.*
import java.io.Closeable
import java.nio.ByteBuffer

/** Prepared before CONFIG so that a rejected mode can fall back without reusing the projection token. */
class ScreenEncoder private constructor(
    val spec: VideoSpec, private val codec: MediaCodec, internal val surface: Surface,
) : Closeable {
    private val producer = MediaProducer {
        try { surface.release() } finally { codec.release() }
    }

    fun send(sink: MediaSink, originUs: Long, paused: () -> Boolean) = producer.write {
        drain(codec, sink, originUs, video = true, paused = paused)
    }

    fun requestKeyframe() = runCatching {
        codec.setParameters(android.os.Bundle().apply {
            putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
        })
    }.isSuccess

    fun setBitrate(value: Int) = runCatching {
        codec.setParameters(android.os.Bundle().apply {
            putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, value)
        })
    }.isSuccess

    override fun close() = producer.close()

    companion object {
        fun open(spec: VideoSpec): ScreenEncoder {
            val hevc = spec.codec == "hevc"
            val name = if (hevc || spec.extended) requireNotNull(hardwareCodec(spec, true)) else null
            val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val format = MediaFormat.createVideoFormat(mime, spec.width, spec.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, spec.bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, spec.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500_000L)
                if (Build.VERSION.SDK_INT >= 29) {
                    setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, spec.fps.toFloat())
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }
            val codec = if (name == null) MediaCodec.createEncoderByType(mime) else MediaCodec.createByCodecName(name)
            var input: Surface? = null
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                input = codec.createInputSurface()
                codec.start()
                return ScreenEncoder(spec, codec, input)
            } catch (failure: Exception) {
                input?.release()
                codec.release()
                throw failure
            }
        }
    }
}

/** Keep one display for the lifetime of a projection, even across rotations and transport loss. */
class ProjectionDisplay(private val projection: MediaProjection) : Closeable {
    private var display: VirtualDisplay? = null

    fun attach(encoder: ScreenEncoder, dpi: Int) {
        val spec = encoder.spec
        val current = display
        if (current == null) {
            display = checkNotNull(projection.createVirtualDisplay("FlowLight", spec.width, spec.height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, encoder.surface, null, null))
        } else {
            current.resize(spec.width, spec.height, dpi)
            current.surface = encoder.surface
        }
    }

    fun detach() { val _ = runCatching { display?.surface = null } }
    override fun close() { val _ = runCatching { display?.release() }; display = null }
}

private fun drain(
    codec: MediaCodec, sink: MediaSink, originUs: Long, video: Boolean, paused: () -> Boolean, feed: (() -> Unit)? = null,
) {
    val info = MediaCodec.BufferInfo()
    var configured = false
    var first = true
    while (!paused() && !Thread.currentThread().isInterrupted) {
        feed?.invoke()
        val index = codec.dequeueOutputBuffer(info, if (video) 30000 else 2000)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            check(!configured)
            val format = codec.outputFormat
            val csd = checkNotNull(format.getByteBuffer("csd-0"))
            val pps = format.getByteBuffer("csd-1")
            val config = if (pps == null) csd else ByteBuffer.allocate(csd.remaining() + pps.remaining()).apply {
                put(csd)
                put(pps)
                flip()
            }
            if (paused()) return
            sink.send(config, 0, MediaHeader.CONFIG)
            configured = true
        }
        if (index < 0) continue
        try {
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            if (info.size == 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) continue
            val key = video && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            if (!configured || (video && first && !key)) continue
            first = false
            val buffer = checkNotNull(codec.getOutputBuffer(index))
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            if (paused()) return
            sink.send(buffer, (info.presentationTimeUs - originUs).coerceAtLeast(0), if (key) MediaHeader.KEYFRAME else 0)
        } finally { codec.releaseOutputBuffer(index, false) }
    }
}

@RequiresApi(29)
class PlaybackEncoder private constructor(private val input: AudioRecord, private val codec: MediaCodec) : Closeable {
    private val producer = MediaProducer {
        try { input.release() } finally { codec.release() }
    }

    fun pause() { val _ = runCatching { input.stop() } }

    fun send(sink: MediaSink, originUs: Long, paused: () -> Boolean) = producer.write {
        var samples = 0L
        val timestamp = AudioTimestamp()
        var lastUs = 0L
        var anchor = 0L
        drain(codec, sink, originUs, video = false, paused = paused) {
            val index = codec.dequeueInputBuffer(5000)
            if (index >= 0) {
                val buffer = checkNotNull(codec.getInputBuffer(index))
                buffer.clear()
                val count = input.read(buffer, minOf(buffer.capacity(), 4096), AudioRecord.READ_BLOCKING)
                check(count > 0 && count % 4 == 0)
                val observed = System.nanoTime() / 1000L - (count / 4) * 1_000_000L / 48000
                val offset = samples * 1_000_000L / 48000
                if (samples == 0L || samples % 24000 < count / 4) {
                    val valid = runCatching {
                        input.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                    }.getOrDefault(false)
                    val recorded = if (valid)
                        timestamp.nanoTime / 1000L + (samples - timestamp.framePosition) * 1_000_000L / 48000
                    else observed
                    val estimate = if (recorded - observed in -150_000L..50_000L) recorded else observed
                    anchor = estimate - offset
                }
                val pts = maxOf(lastUs + 1, anchor + offset)
                codec.queueInputBuffer(index, 0, count, pts, 0)
                lastUs = pts
                samples += count / 4
            }
        }
    }

    override fun close() = producer.close()

    companion object {
        @android.annotation.SuppressLint("MissingPermission")
        fun open(projection: MediaProjection): PlaybackEncoder {
            // No microphone source or fallback. Caller checks RECORD_AUDIO before requesting this track.
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val pcm = AudioFormat.Builder().setSampleRate(48000)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            val min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val input = AudioRecord.Builder().setAudioFormat(pcm).setBufferSizeInBytes(maxOf(16384, min))
                .setAudioPlaybackCaptureConfig(config).build()
            try {
                val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                try {
                    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, 128000)
                    }
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    codec.start()
                    input.startRecording()
                    check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    return PlaybackEncoder(input, codec)
                } catch (failure: Throwable) { codec.release(); throw failure }
            } catch (failure: Throwable) { input.release(); throw failure }
        }
    }
}
