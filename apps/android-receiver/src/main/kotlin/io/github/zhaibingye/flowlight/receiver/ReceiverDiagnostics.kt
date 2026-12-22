package io.github.zhaibingye.flowlight.receiver

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Debug
import android.view.Display
import kotlin.math.roundToInt

/** One foreground request only. Never start a codec or collect network identifiers. */
internal class ReceiverDiagnostics(private val context: Context) {
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    fun device(width: Int, height: Int, port: Int?): String {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        val display = runCatching {
            val mode = context.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY).mode
            text(R.string.display_mode, mode.physicalWidth, mode.physicalHeight, mode.refreshRate.roundToInt())
        }.getOrElse { text(R.string.display_unknown) }
        val pss = runCatching { Debug.getPss() }.getOrDefault(0L)
        return text(R.string.device_details, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
            Build.SUPPORTED_ABIS.joinToString(), width, height, display,
            memory.availMem / 1048576, memory.totalMem / 1048576,
            when {
                memory.lowMemory -> text(R.string.low_memory)
                manager.isLowRamDevice -> text(R.string.low_ram)
                else -> ""
            },
            if (pss > 0) text(R.string.pss_value, pss / 1024) else text(R.string.unreported),
            BuildConfig.VERSION_NAME, port?.let { text(R.string.local_listening, it) } ?: text(R.string.no_listener))
    }

    fun codecs(variant: Int): String {
        val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
            !it.isEncoder && (Build.VERSION.SDK_INT < 29 || it.isHardwareAccelerated)
        }
        fun reported(mime: String): String {
            val capabilities = decoders.mapNotNull {
                runCatching {
                    if (mime in it.supportedTypes) it.getCapabilitiesForType(mime).videoCapabilities else null
                }.getOrNull()
            }
            return listOf(1280 to 720, 1920 to 1080, 2560 to 1440, 3840 to 2160).mapNotNull { (w, h) ->
                val fps = listOf(120, 60, 30).firstOrNull { rate ->
                    capabilities.any { video ->
                        runCatching { video.areSizeAndRateSupported(w, h, rate.toDouble()) }.getOrDefault(false)
                    }
                }
                fps?.let { "${h}p@$it" }
            }.joinToString("  ").ifEmpty { text(R.string.unreported) }
        }
        return text(R.string.codec_details, reported(MediaFormat.MIMETYPE_VIDEO_AVC),
            reported(MediaFormat.MIMETYPE_VIDEO_HEVC),
            text(if (Build.VERSION.SDK_INT < 29) R.string.codec_legacy else R.string.codec_hw),
            text(variant), text(R.string.codec_caveat))
    }
}
