package io.github.zhaibingye.flowlight.media

import android.media.*
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import io.github.zhaibingye.flowlight.core.MediaHeader
import io.github.zhaibingye.flowlight.transport.MediaSource
import io.github.zhaibingye.flowlight.transport.VideoSpec
import io.github.zhaibingye.flowlight.transport.PlaybackClock
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Called on one reader per stream. Link closure interrupts the underlying blocking network read. */
private class DecoderUnavailable(cause: Exception) : Exception(cause)

class RemotePlayback(private val stop: (MediaSource?) -> Unit, private val forceSoftware: Boolean = false) {
    @Volatile var held = false
        private set
    @Volatile private var selectedAudio: MediaSource? = null
    fun accepts(source: MediaSource) = !held && source === selectedAudio
    private var activeAudio: AudioTrack? = null
    private val clock = PlaybackClock()
    @Volatile var firstPtsUs: Long? = null
        private set
    @Volatile var rendered = 0L
        private set
    @Volatile var skipped = 0L
        private set
    val skewMs get() = clock.offsetMs
    private fun nowUs() = System.nanoTime() / 1000L
    private fun schedule(pts: Long, maySkip: Boolean): Boolean {
        val wait = clock.video(pts, nowUs(), maySkip)
        if (wait < 0) { skipped++; return false }
        if (wait > 0) java.util.concurrent.TimeUnit.MICROSECONDS.sleep(wait)
        return !held
    }

    @Synchronized fun hold() {
        held = true
        selectAudio(null)
    }

    @Synchronized fun selectAudio(source: MediaSource?) {
        check(!held || source == null)
        selectedAudio = source
        clock.reset()
        activeAudio?.apply {
            setVolume(0f)
            pause()
            flush()
        }
        activeAudio = null
    }

    fun video(source: MediaSource, spec: VideoSpec, surface: Surface, onFirstFrame: () -> Unit) {
        val csd = config(source)
        if (spec.codec == "hevc") {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, spec.width, spec.height)
            format.setByteBuffer("csd-0", csd)
            return decode(source, format, surface, null, onFirstFrame, requireNotNull(hardwareHevc(spec, false)))
        }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, spec.width, spec.height)
        require(csd.remaining() >= 10 && csd.getInt(0) == 1 && (csd.get(4).toInt() and 31) == 7)
        val pps = (4 until csd.limit() - 4).first {
            csd.getInt(it) == 1 && (csd.get(it + 4).toInt() and 31) == 8
        }
        // Some API 24 codecs ignore heap buffer arrayOffset when importing csd-1.
        format.setByteBuffer("csd-0", ByteBuffer.wrap(csd.array().copyOfRange(0, pps)))
        format.setByteBuffer("csd-1", ByteBuffer.wrap(csd.array().copyOfRange(pps, csd.limit())))
        if (spec.extended) {
            check(!forceSoftware)
            return decode(source, format, surface, null, onFirstFrame, requireNotNull(hardwareCodec(spec, false)))
        }
        if (!forceSoftware) {
            try {
                return decode(source, format, surface, null, onFirstFrame)
            } catch (_: DecoderUnavailable) {
                // No coded picture consumed yet. The optional AVC decoder can still start on this IDR.
            }
        }
        NativeAvc.play(source, spec, surface, csd, onFirstFrame, { held },
            { pts -> if (!held) schedule(pts, false) }, { count -> rendered += count })
    }

    fun audio(source: MediaSource) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2)
        format.setByteBuffer("csd-0", config(source))
        val pcm = AudioFormat.Builder().setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).build()
        val min = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder().setAudioFormat(pcm)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setBufferSizeInBytes(maxOf(8192, min)).build()
        try {
            synchronized(this) {
                if (!accepts(source)) return
                activeAudio = track
                track.play()
            }
            decode(source, format, null, track, {})
        } finally {
            synchronized(this) {
                if (activeAudio === track) {
                    activeAudio = null
                    clock.reset()
                }
            }
            track.release()
        }
    }

    private fun config(source: MediaSource) = ByteBuffer.allocate(65536).apply {
        require(source.read(this).flags == MediaHeader.CONFIG)
        flip()
    }

    private fun decode(
        source: MediaSource, format: MediaFormat, surface: Surface?, audio: AudioTrack?, onFirstFrame: () -> Unit, codecName: String? = null,
    ) {
        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        val codec = try {
            if (codecName == null) MediaCodec.createDecoderByType(mime) else MediaCodec.createByCodecName(codecName)
        } catch (error: Exception) { throw DecoderUnavailable(error) }
        val handler = HandlerThread("FLP output").apply { start() }
        val indices = ArrayBlockingQueue<Int>(64)
        val closing = AtomicBoolean()
        val newestInputUs = AtomicLong()
        var first = true
        var written = 0L
        fun retired() = closing.get() || held || (audio != null && !accepts(source))
        fun failed() { if (!retired()) stop(if (audio == null) null else source) }
        val callbacks = object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                if (!indices.offer(index)) failed()
            }
            override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) = failed()
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (closing.get()) return
                try {
                    // Never throw away the latest slide just because the audio clock
                    // advanced while a static image was being repeated by the encoder.
                    val newerQueued = newestInputUs.get() > info.presentationTimeUs
                    val render = !held && info.size > 0 && surface?.isValid == true &&
                        (first || schedule(info.presentationTimeUs, newerQueued))
                    if (!retired() && audio != null && info.size > 0) {
                        val buffer = checkNotNull(codec.getOutputBuffer(index))
                        while (!retired() && buffer.hasRemaining()) {
                            val n = synchronized(this@RemotePlayback) {
                                if (retired()) 0
                                else audio.write(buffer, buffer.remaining(), AudioTrack.WRITE_NON_BLOCKING)
                            }
                            check(n >= 0)
                            if (n == 0) Thread.sleep(3) else written += n / 4
                        }
                        synchronized(this@RemotePlayback) {
                            if (!retired()) {
                                val endUs = info.presentationTimeUs + (info.size / 4) * 1_000_000L / 48_000
                                clock.audio(endUs, written, audio.playbackHeadPosition, nowUs())
                            }
                        }
                    }
                    val show = render && !held && !closing.get()
                    codec.releaseOutputBuffer(index, show)
                    if (show) {
                        rendered++
                        if (first) {
                            first = false
                            firstPtsUs = info.presentationTimeUs.takeIf { it >= 0 }
                            onFirstFrame()
                        }
                    }
                } catch (_: Exception) { failed() }
            }
        }
        try {
            codec.setCallback(callbacks, Handler(handler.looper))
            try {
                codec.configure(format, surface, null, 0)
                codec.start()
            } catch (error: Exception) { throw DecoderUnavailable(error) }
            while (!retired() && !Thread.currentThread().isInterrupted) {
                val index = indices.take()
                val buffer = checkNotNull(codec.getInputBuffer(index))
                buffer.clear()
                val frame = source.read(buffer)
                if (surface != null) newestInputUs.set(frame.ptsUs.toLong())
                codec.queueInputBuffer(index, 0, frame.payloadBytes, frame.ptsUs.toLong(), 0)
            }
        } finally {
            // The callback borrows a direct codec buffer until AudioTrack.write returns.
            // A cancelled reader can already be interrupted here. Never let that release
            // the buffer underneath the native writer, even during rapid epoch changes.
            closing.set(true)
            handler.quit()
            var interrupted = Thread.interrupted()
            try {
                while (handler.isAlive) {
                    try { handler.join() } catch (_: InterruptedException) { interrupted = true }
                }
                synchronized(this) {
                    val _ = runCatching { audio?.pause() }
                    val _ = runCatching { audio?.flush() }
                }
                codec.release()
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }
}
