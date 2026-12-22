package io.github.zhaibingye.flowlight.sender

import android.Manifest
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.os.*
import androidx.compose.runtime.*
import io.github.zhaibingye.flowlight.core.*
import io.github.zhaibingye.flowlight.media.*
import io.github.zhaibingye.flowlight.sender.ui.CastStage
import io.github.zhaibingye.flowlight.sender.ui.controlErrorText
import io.github.zhaibingye.flowlight.sender.ui.playbackText
import io.github.zhaibingye.flowlight.sender.ui.Protection
import io.github.zhaibingye.flowlight.transport.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal object Sender {
    var active: Attempt? = null
    var stage by mutableStateOf(CastStage.Idle)
    var detail by mutableStateOf("")
    var confirmed by mutableStateOf<Protection?>(null)
    var soundOn by mutableStateOf<Boolean?>(null)
    val main = Handler(Looper.getMainLooper())

    fun begin(target: Endpoint, prefs: SenderPreferences, trust: DeviceTrust, alternatives: List<Endpoint>, systemPicker: Boolean) {
        if (active != null) return
        val attempt = Attempt(target, prefs, trust, alternatives, systemPicker)
        active = attempt
        stage = CastStage.Connecting
        detail = "正在连接投影仪…"
        thread(name = "FLP sender") { attempt.run() }
    }
}

internal class Attempt(
    private val target: Endpoint, defaults: SenderPreferences, private val trust: DeviceTrust,
    private val alternatives: List<Endpoint>, val systemPicker: Boolean,
) {
    val destination get() = target.address
    @Volatile var prefs = defaults
        private set
    @Volatile private var remember = true
    @Volatile private var client = newClient()
    @Volatile private var capturedSize: Size? = null
    @Volatile private var contentVisible = true
    @Volatile private var wantsAudio = false
    private var hasPresented = false
    private var retriedStartup = false
    private val desired = AtomicReference(Protection.LIVE)
    private var adaptive: AdaptiveVideo? = null
    private var adaptiveSource: Size? = null
    private var conservative = false
    private var lastSpec: VideoSpec? = null
    private var transition = "正在适配屏幕方向…"
    private fun paused() = desired.get() != Protection.LIVE || stopping

    fun visibilityChanged(visible: Boolean) {
        if (systemPicker && !stopping) contentVisible = visible
    }

    fun resize(width: Int, height: Int) {
        if (systemPicker && !stopping && width > 0 && height > 0) capturedSize = Size(width, height)
    }

    fun changeSound(enabled: Boolean) {
        if (systemPicker || stopping || Sender.active !== this || Sender.stage != CastStage.Live ||
            Sender.soundOn == null || Sender.soundOn == enabled || paused()) return
        wantsAudio = enabled
        Sender.soundOn = null
        Sender.detail = if (enabled) "正在开启系统声音…" else "正在关闭系统声音…"
    }

    fun request(next: Protection) {
        val from = Sender.confirmed ?: return
        if (from == next || stopping || (from == Protection.HIDDEN && next != Protection.LIVE)) return
        if (!desired.compareAndSet(from, next)) return
        Sender.confirmed = null
        Sender.soundOn = null
        Sender.detail = if (next == Protection.LIVE) "正在重新建立画面…" else "已暂停发送，等待投影仪确认…"
    }

    /** Modern receivers keep only the control socket until the user explicitly resumes. */
    private fun protect(current: CastClient, confirmed: Protection? = null): Boolean {
        var applied: Protection? = null
        var nextPing = 0L
        while (!stopping) {
            val wanted = desired.get()
            if (wanted == Protection.LIVE) {
                transition = "正在恢复投屏…"
                if (!current.liveControls) current.handoff(resuming = true)
                return true
            }
            if (wanted != applied) {
                if (!current.canHold) {
                    cancel("接收端无法确认保护，已停止发送。")
                    return false
                }
                if (applied != null || confirmed != wanted) current.hold(wanted == Protection.HIDDEN)
                applied = wanted
                val message = if (wanted == Protection.HIDDEN) "画面已隐藏 · 声音已暂停" else "画面已冻结 · 声音已暂停"
                status(CastStage.Live, message, wanted)
            }
            val now = SystemClock.elapsedRealtime()
            if (now >= nextPing) {
                current.ping()
                nextPing = now + 1000
            }
            Thread.sleep(60)
        }
        current.stop()
        return false
    }
    val id = System.nanoTime()
    private val code = ArrayBlockingQueue<CharArray>(1)
    private val reason = AtomicReference<String?>()
    private val ready = CountDownLatch(1)
    private var service: ProjectionService? = null
    private var projection: MediaProjection? = null
    val stopping get() = reason.get() != null

    fun submit(value: CharArray, persist: Boolean) {
        remember = persist
        if (stopping || !code.offer(value)) value.fill('\u0000')
    }

    fun granted(host: ProjectionService, capture: MediaProjection) {
        service = host
        projection = capture
        ready.countDown()
    }

    fun cancel(message: String) {
        if (reason.compareAndSet(null, message)) {
            code.offer(charArrayOf())
            ready.countDown()
            client.cancelPending()
            Sender.main.post { service?.releaseCapture(this) }
        }
    }

    private fun status(stage: CastStage, message: String, confirmed: Protection? = null, sound: Boolean? = null) = Sender.main.post {
        if (Sender.active === this && !stopping) {
            if (confirmed != null && confirmed != desired.get()) return@post
            if (sound != null && (sound != wantsAudio || paused())) return@post
            Sender.soundOn = sound
            Sender.confirmed = confirmed
            Sender.detail = message
            Sender.stage = stage
        }
    }

    private fun size(host: ProjectionService): Size {
        capturedSize?.let { return it }
        val point = android.graphics.Point()
        @Suppress("DEPRECATION")
        host.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealSize(point)
        return Size(point.x, point.y)
    }

    private fun newClient() = CastClient(localAddress(target.host), target.port,
        ClientOptions(Build.MODEL.takeIf(::validDeviceName) ?: "Android", trust, target, { remember }, prefs.reconnect, alternatives))

    private fun reconnect(previous: CastClient, rotation: Boolean): Boolean {
        if (!previous.canResume || (!rotation && !prefs.reconnect)) return false
        status(CastStage.Reconnecting, if (rotation) transition else if (paused()) "保持暂停，正在重新连接…" else "连接中断，正在尝试重新连接…")
        val start = SystemClock.elapsedRealtime()
        for (delay in listOf(0, 1000, 3000, 7000, 12000)) {
            while (!stopping && SystemClock.elapsedRealtime() - start < delay) Thread.sleep(100)
            if (stopping || SystemClock.elapsedRealtime() - start >= 15000) return false
            val fresh = newClient()
            client = fresh
            if (stopping) { fresh.close(); return false }
            try {
                fresh.resume(androidIdentity(), previous, start + 15000 - SystemClock.elapsedRealtime())
                return true
            } catch (failure: RemoteError) {
                fresh.close()
                throw failure
            } catch (_: SessionGone) {
                fresh.close()
                return false
            } catch (_: java.io.IOException) {
                fresh.close()
            }
        }
        return false
    }

    private fun chooseEncoder(
        source: Size, host: ProjectionService, current: CastClient, hevc: Boolean,
    ): ScreenEncoder {
        val hz = host.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 30f
        val display = current.display ?: DisplayCaps.legacy
        val codec = if (hevc) "hevc" else "avc"
        fun modes(promote: Boolean) = videoModes(source.width, source.height, (hz + .5f).toInt(),
            prefs.quality, display, codec, !conservative && Build.VERSION.SDK_INT >= 29, promote)
        fun supported(spec: VideoSpec): Boolean =
            ((!hevc && !spec.extended) || hardwareCodec(spec, true) != null) && current.supports(spec)
        fun tryOpen(spec: VideoSpec): ScreenEncoder? {
            if (!supported(spec)) return null
            return try { ScreenEncoder.open(spec) } catch (_: Exception) { null }
        }
        adaptive?.target?.let { requested ->
            tryOpen(requested)?.let { return it }
            adaptive = null
            conservative = true
        }
        for (candidate in modes(false)) {
            val encoder = tryOpen(candidate) ?: continue
            try {
                val upgrade = if (prefs.quality == Quality.AUTO && display.hardware && !conservative)
                    modes(true).firstOrNull { it.width >= candidate.width && it.height >= candidate.height &&
                        it.fps >= candidate.fps && it != candidate && hardwareCodec(it, true) != null && current.supports(it) }
                    else null
                adaptive = AdaptiveVideo(candidate, upgrade)
                return encoder
            } catch (failure: Exception) { encoder.close(); throw failure }
        }
        throw UnsupportedCodec()
    }

    private fun stream(
        current: CastClient, display: ProjectionDisplay, host: ProjectionService, capture: MediaProjection,
        origin: Long,
    ): Boolean {
        if (stopping) return false
        if (paused()) {
            if (!current.liveControls) current.start(checkNotNull(lastSpec), false, prefs.quality)
            return protect(current)
        }
        val source = size(host)
        if (source != adaptiveSource) {
            adaptiveSource = source
            adaptive = null
            conservative = false
        }
        status(CastStage.Starting, "正在准备屏幕编码和加密传输…")
        val hevc = prefs.encoding == Encoding.HEVC
        val held = chooseEncoder(source, host, current, hevc).use { encoder ->
            lastSpec = encoder.spec
            val rate = checkNotNull(adaptive)
            rate.resetWindow()
            // A system picker grant does not identify an app UID for isolating playback audio.
            fun openAudio() = if (!systemPicker && Build.VERSION.SDK_INT >= 29 && wantsAudio &&
                host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                runCatching { PlaybackEncoder.open(capture) }.getOrNull()
            } else null
            var audio = openAudio()
            var unavailable = wantsAudio && audio == null
            if (audio == null) wantsAudio = false
            try {
                val (picture, initialSound) = if (current.readyToResume)
                    current.resumeMedia(encoder.spec, audio != null, prefs.quality)
                else current.start(encoder.spec, audio != null, prefs.quality)
                var sound = initialSound
                if (stopping) return false
                var started = SystemClock.elapsedRealtime()
                display.attach(encoder, host.resources.displayMetrics.densityDpi)
                val producers = Executors.newFixedThreadPool(if (systemPicker || Build.VERSION.SDK_INT < 29) 1 else 2)
                val retired = java.util.concurrent.atomic.AtomicBoolean()
                fun blocked() = retired.get() || paused()
                fun send(audioTrack: Boolean = false, task: () -> Unit) = producers.submit {
                    try { task() } catch (_: Exception) {
                        if (!blocked() && (!audioTrack || wantsAudio) && !Thread.currentThread().isInterrupted) current.close()
                    }
                }
                try {
                    send { encoder.send(picture, origin, ::blocked) }
                    fun transmit(input: PlaybackEncoder, sink: MediaSink) = send(audioTrack = true) {
                        if (Build.VERSION.SDK_INT >= 29) input.send(sink, origin) { blocked() || !wantsAudio }
                    }
                    var audioJob = initialSound?.let { transmit(checkNotNull(audio), it) }
                    var live = false
                    var waitingForApp = false
                    var nextPing = 0L
                    var nextSize = 0L
                    fun report() {
                        val target = rate.target
                        val audioText = when {
                            sound != null -> "已开启系统声音，仅传输允许采集的内容"
                            systemPicker -> "系统选择共享范围 · 仅画面"
                            unavailable -> "系统声音不可用，仅传输画面"
                            else -> "系统声音已关闭"
                        }
                        val codec = if (hevc) "H.265" else "H.264"
                        val note = when {
                            conservative -> "设备未接受目标参数，已降低规格"
                            rate.reduced -> "网络波动，已自动调低画质"
                            else -> ""
                        }
                        status(CastStage.Live, listOf("${target.width} × ${target.height} · $codec · ${target.fps} 帧上限",
                            audioText, note, if (prefs.stats) rate.statistics() else "",
                            if (prefs.stats) current.playbackStats?.let { playbackText(it.fps, it.lateDrops) }.orEmpty() else "").filter { it.isNotEmpty() }.joinToString("\n"),
                            if (current.canHold) Protection.LIVE else null,
                            (sound != null).takeIf { !systemPicker && Build.VERSION.SDK_INT >= 29 && current.canResume })
                    }
                    while (!stopping) {
                        if (paused()) {
                            retired.set(true)
                            display.detach()
                            if (Build.VERSION.SDK_INT >= 29) audio?.pause()
                            if (!current.liveControls || stopping) return protect(current)
                            // Commit protection before retiring the encoder. Keep just the authorized
                            // VirtualDisplay with no attached surface until the user resumes.
                            val hold = desired.get()
                            check(hold != Protection.LIVE)
                            current.hold(hold == Protection.HIDDEN)
                            return@use hold
                        }
                        if (live && current.canResume && (sound != null) != wantsAudio) {
                            if (Build.VERSION.SDK_INT >= 29) audio?.pause()
                            if (!current.liveControls) {
                                transition = if (wantsAudio) "正在开启系统声音…" else "正在关闭系统声音…"
                                current.adapt()
                                return true
                            }
                            if (sound != null) {
                                sound = current.changeAudio(false)
                                try { audioJob?.get(2, TimeUnit.SECONDS) } catch (_: TimeoutException) {
                                    cancel("系统声音未能及时停止，已结束投屏。")
                                    return false
                                }
                                audioJob = null
                                if (Build.VERSION.SDK_INT >= 29) audio?.close()
                                audio = null
                            } else {
                                val input = openAudio()
                                audio = input
                                unavailable = input == null
                                if (input == null) wantsAudio = false
                                else if (!blocked()) {
                                    val sink = checkNotNull(current.changeAudio(true))
                                    sound = sink
                                    audioJob = transmit(input, sink)
                                }
                            }
                            report()
                        }
                        val now = SystemClock.elapsedRealtime()
                        // A background task may stop producing buffers entirely. Retain this projection,
                        // wait for its return before resizing, and keep the control heartbeat alive.
                        if (!contentVisible) {
                            if (!waitingForApp) {
                                waitingForApp = true
                                status(if (live) CastStage.Live else CastStage.Starting,
                                    "所选应用当前不可见，返回该应用后继续 · 仅画面",
                                    if (live && current.canHold) Protection.LIVE else null)
                            }
                            if (now >= nextPing) {
                                current.ping()
                                nextPing = now + 1000
                            }
                            Thread.sleep(100)
                            continue
                        }
                        if (waitingForApp) {
                            waitingForApp = false
                            started = now
                            nextPing = 0L
                            nextSize = 0L
                            rate.resetWindow()
                            if (live) report() else status(CastStage.Starting, "正在恢复所选应用…")
                        }
                        if (now >= nextPing) {
                            if (current.ping() && !live) {
                                live = true
                                hasPresented = true
                                report()
                            }
                            if (current.keyframeRequested && !paused()) encoder.requestKeyframe()
                            if (!live && now - started > 8000 && encoder.spec.extended && current.canResume) {
                                conservative = true
                                adaptive = null
                                transition = "未收到首帧，正在降低规格…"
                                current.adapt()
                                return true
                            }
                            // A live control channel can outlast a stalled first encoder or surface.
                            // Reuse this projection's virtual display and replace both media tracks once.
                            if (!live && !hasPresented && !retriedStartup && !encoder.spec.extended &&
                                !paused() && current.canResume && now - started >= 5000) {
                                retriedStartup = true
                                transition = "尚未显示首帧，正在重新准备画面…"
                                current.adapt()
                                return true
                            }
                            val timeout = if (!hasPresented && retriedStartup) 7000 else 12000
                            if (!live && now - started > timeout) {
                                val _ = runCatching { current.stop() }
                                throw TimeoutException()
                            }
                            if (live && !paused() && current.canResume) {
                                val next = rate.update(picture, SystemClock.elapsedRealtime() - now)
                                if (next != null) {
                                    val sameSizeAndFps = next.copy(bitrate = encoder.spec.bitrate) == encoder.spec
                                    if (!sameSizeAndFps || !encoder.setBitrate(next.bitrate)) {
                                        transition = "正在适配网络…"
                                        current.adapt()
                                        return true
                                    }
                                }
                                if (next != null || prefs.stats) report()
                            }
                            nextPing = now + if (live) 1000 else 300
                        }
                        if (now >= nextSize && current.canResume) {
                            nextSize = now + 400
                            if (!paused() && size(host) != source) {
                                transition = "正在适配屏幕方向…"
                                current.handoff()
                                return true
                            }
                        }
                        Thread.sleep(100)
                    }
                    current.stop()
                    return false
                } finally {
                    retired.set(true)
                    display.detach()
                    if (Build.VERSION.SDK_INT >= 29) audio?.pause()
                    if (!current.readyToResume) current.close()
                    producers.shutdownNow()
                    if (!producers.awaitTermination(2, TimeUnit.SECONDS)) {
                        // MediaProducer defers native release until the last borrowed buffer is returned.
                        current.close()
                        cancel("编码器未能及时退出，已结束投屏。")
                    }
                }
            } finally {
                if (Build.VERSION.SDK_INT >= 29) audio?.close()
            }
        }
        return protect(current, held)
    }

    fun run() {
        var failure = "连接失败，请检查 IP 地址和局域网。"
        try {
            client.authenticate(androidIdentity()) {
                status(CastStage.Pin, "")
                val value = code.poll(60, TimeUnit.SECONDS) ?: run {
                    failure = "配对码已过期，请重新连接。"
                    throw TimeoutException()
                }
                failure = "未能建立受信任的加密连接，请重新配对。"
                status(CastStage.Verifying, "正在验证配对码并建立加密连接…")
                value
            }
            prefs = client.devicePreferences.resolve(prefs)
            wantsAudio = !systemPicker && prefs.audio && Build.VERSION.SDK_INT >= 29
            failure = "授权超时或连接中断，请重试。"
            status(CastStage.Consent, if (systemPicker) "请选择要共享的内容，本次仅传画面。" else "确认共享整个屏幕。拒绝声音权限后仍可投送画面。")
            while (!ready.await(1200, TimeUnit.MILLISECONDS) && !stopping) client.ping()
            if (stopping) return
            val host = checkNotNull(service)
            val capture = checkNotNull(projection)
            failure = "无法开始投屏，请尝试较低画质并确认接收端仍在运行。"
            val origin = System.nanoTime() / 1000L
            ProjectionDisplay(capture).use { display ->
                while (!stopping) {
                    val current = client
                    val rotate = try {
                        var restart: Boolean
                        do {
                            restart = stream(current, display, host, capture, origin)
                        } while (restart && !stopping && current.readyToResume)
                        restart
                    } catch (error: java.io.IOException) {
                        if (error is UnsupportedCodec || error is RemoteError) throw error
                        if (lastSpec?.extended == true && !paused()) {
                            conservative = true
                            adaptive = null
                        } else if (!hasPresented) throw error
                        false
                    } finally { current.close() }
                    if (stopping) return
                    failure = "连接已结束，屏幕共享已停止。"
                    if (!reconnect(current, rotate)) return
                }
            }
        } catch (_: TimeoutException) {
            if (lastSpec != null) {
                failure = "接收端未及时显示第一帧，请检查网络或降低画质后重试。"
            }
        } catch (error: RemoteError) {
            failure = controlErrorText(error.code)
        } catch (_: UnsupportedCodec) {
            failure = "当前设备组合不支持所选编码，请改用自动或 H.264。"
        } catch (_: IdentityChanged) {
            failure = "设备身份已变化或信任已撤销。请忘记原设备，再用投影上的新配对码连接。"
        } catch (_: PairFailed) {
            failure = "配对码不正确或已过期，请重新连接。"
        } catch (_: Unreachable) {
            failure = "无法连接。请让投影仪连入同一 Wi-Fi 或热点，确认设备可互访后刷新或手动输入 IP。"
        } catch (_: Busy) {
            failure = "投影仪正在使用，请稍后重试。"
        } catch (problem: Exception) {
            if (!stopping) android.util.Log.w("FlowLight", "Session: ${problem.javaClass.simpleName}")
            // UI exposes only the failed stage. No raw media, PIN, address or grant goes into logs.
        } finally {
            client.close()
            code.poll()?.fill('\u0000')
            Sender.main.post {
                if (Sender.active === this) {
                    Sender.active = null
                    Sender.soundOn = null
                    Sender.confirmed = null
                    Sender.stage = CastStage.Idle
                    Sender.detail = reason.get() ?: failure
                }
                service?.finish(this)
                projection = null
                service = null
            }
        }
    }
}
