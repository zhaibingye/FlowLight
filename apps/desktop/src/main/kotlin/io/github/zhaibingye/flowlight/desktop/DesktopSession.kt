package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.core.Quality
import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.sender.ui.CastStage
import io.github.zhaibingye.flowlight.sender.ui.controlErrorText
import io.github.zhaibingye.flowlight.sender.ui.playbackText
import io.github.zhaibingye.flowlight.transport.*
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal enum class Mode { LIVE, FROZEN, HIDDEN }
internal data class Progress(
    val stage: CastStage = CastStage.Idle, val text: String = "",
    val mode: Mode = Mode.LIVE, val controls: Boolean = false,
    val muted: Boolean = true, val canMute: Boolean = false,
)

private class SourceClosed : Exception()
private class CaptureUnavailable : Exception()
private class Unconfirmed : Exception()

internal fun chooseDesktopVideo(
    candidates: List<VideoSpec>, encoding: Encoding, receiver: (VideoSpec) -> Boolean,
    hardware: (VideoSpec) -> Boolean,
): VideoSpec? {
    // Probe the receiver first. Never use a software HEVC encoder or advertise an untested combination.
    if (encoding == Encoding.HEVC) {
        candidates.asSequence().map { it.copy(codec = "hevc") }
            .firstOrNull { receiver(it) && hardware(it) }?.let { return it }
    }
    return candidates.firstOrNull { receiver(it) && (!it.extended || hardware(it)) }
}

/** One control writer. No clipboard, window titles or desktop pixels are used for pairing. */
internal class DesktopSession(
    private val source: Source,
    private var prefs: SenderPreferences,
    private val vault: WindowsVault?,
    private val endpoint: Endpoint?,
    private val alternatives: List<Endpoint> = emptyList(),
    private val fixturePort: Int = CAST_PORT,
    private val update: (Progress) -> Unit,
) {
    val destination get() = endpoint?.address
    private val fixture = endpoint == null
    private var plan: AdaptiveVideo? = null
    private val probes = mutableMapOf<VideoSpec, Boolean>()
    private var changingRate = false
    private var preferHardware = true
    private var hevcFailed = false
    private var captureLimit = source.hz
    private val pins = ArrayBlockingQueue<CharArray>(1)
    private val requested = AtomicReference(Mode.LIVE)
    @Volatile private var remember = true
    @Volatile private var muted = source.window || !prefs.audio
    @Volatile private var stopped = false
    @Volatile private var connecting: CastClient? = null
    @Volatile private var live: CastClient? = null
    @Volatile private var media: MediaThreads? = null
    @Volatile private var available = false
    @Volatile private var held = Mode.LIVE

    fun submit(pin: CharArray, persist: Boolean) {
        remember = persist
        if (stopped || !pins.offer(pin)) pin.fill('\u0000')
    }

    fun toggle(mode: Mode) {
        if (!available || stopped || (mode == Mode.FROZEN && held == Mode.HIDDEN)) return
        val previous = requested.get()
        if (previous != held) return
        if (requested.compareAndSet(previous, if (previous == mode) Mode.LIVE else mode)) {
            if (requested.get() != Mode.LIVE) media?.paused = true
        }
    }

    fun mute() {
        if (source.window || !available || stopped || held != Mode.LIVE || requested.get() != Mode.LIVE) return
        muted = !muted
        if (muted) media?.muted = true
    }

    fun cancel() {
        if (stopped) return
        userCancelled = true
        stopped = true
        media?.paused = true
        pins.offer(charArrayOf())
        connecting?.close()
        // Bound a stalled control request without issuing a second concurrent request.
        live?.cancelPending()
    }

    private fun client() = CastClient(endpoint?.let { localAddress(it.host) } ?: InetAddress.getLoopbackAddress(),
        endpoint?.port ?: fixturePort,
        ClientOptions("Windows", vault, endpoint, { remember && !fixture }, prefs.reconnect, alternatives))

    fun run() {
        var reason = ""
        try {
            check(fixture == (vault == null))
            vault?.checkCurrent()
            val key = vault?.identity ?: createIdentity()
            var current = client()
            connecting = current
            if (stopped) return
            current.authenticate(key) {
                update(Progress(CastStage.Pin))
                val pin = pins.poll(60, TimeUnit.SECONDS) ?: throw PairFailed(IOException())
                if (stopped) { pin.fill('\u0000'); throw IOException() }
                update(Progress(CastStage.Verifying))
                pin
            }
            prefs = current.devicePreferences.resolve(prefs)
            muted = source.window || !prefs.audio
            live = current
            connecting = null
            while (!stopped) {
                var restart = false
                try {
                    restart = stream(current)
                } catch (error: IOException) {
                    if (error is RemoteError) throw error
                    // A transport failure after first presentation does not invalidate the negotiated codec.
                    if (!available && plan?.target?.codec == "hevc") {
                        hevcFailed = true
                        plan = null
                    } else if (!available && plan?.target?.extended == true) {
                        preferHardware = false
                        plan = null
                    }
                    if (!prefs.reconnect || !current.canResume || stopped) throw error
                } finally {
                    available = false
                    if (stopped) current.stop()
                    media?.close()
                    media = null
                }
                if (stopped) break
                if (restart) {
                    held = Mode.LIVE
                    if (!changingRate && current.liveControls) continue
                    if (changingRate) current.adapt() else current.handoff(resuming = true)
                }
                current.close()
                current = recover(current, key)
                live = current
            }
        } catch (error: Exception) {
            reason = when (error) {
                is PortableDataError -> error.hint
                is RemoteError -> controlErrorText(error.code)
                is PairFailed -> "配对失败或已超时，请检查投影上的配对码。"
                is Unreachable -> "无法连接。请让投影仪连入同一 Wi-Fi 或热点，确认设备可互访后刷新或手动输入 IP。"
                is Busy -> "接收端正在使用，请稍后再试。"
                is IdentityChanged -> "设备身份已变化，请核对设备并忘记旧记录后重新配对。"
                is SourceClosed -> "所选窗口已关闭或显示器已断开，投屏已结束。"
                is CaptureUnavailable -> "无法采集所选画面，请检查窗口、显卡和 Windows 媒体组件。"
                is SessionGone -> "接收端已结束会话。"
                is Unconfirmed -> "未收到投影仪的保护确认，已停止发送。"
                else -> "连接中断，请检查投影仪和网络后重试。"
            }
        } finally {
            stopped = true
            connecting?.close()
            connecting = null
            live?.stop()
            live = null
            pins.poll()?.fill('\u0000')
            update(Progress(text = if (userCancelled) "" else reason))
        }
    }

    @Volatile private var userCancelled = false

    private fun recover(previous: CastClient, key: KeyStore.PrivateKeyEntry): CastClient {
        update(Progress(CastStage.Reconnecting, when {
            requested.get() != Mode.LIVE -> "保持暂停，等待接收端重新确认。"
            changingRate -> "正在重新配置编码器…"
            else -> "正在恢复连接…"
        }))
        val start = System.nanoTime()
        for (second in listOf(0, 1, 3, 7, 12)) {
            while (!stopped && System.nanoTime() - start < second * 1_000_000_000L) Thread.sleep(50)
            if (stopped || System.nanoTime() - start > 15_000_000_000L) break
            vault?.checkCurrent()
            val candidate = client()
            connecting = candidate
            if (stopped) { candidate.close(); break }
            try {
                candidate.resume(key, previous, 15_000L - (System.nanoTime() - start) / 1_000_000L)
                connecting = null
                return candidate
            } catch (e: SessionGone) { candidate.close(); throw e }
            catch (e: RemoteError) { candidate.close(); throw e }
            catch (_: IOException) { candidate.close() }
            catch (e: Exception) { candidate.close(); throw e }
        }
        throw IOException()
    }

    private fun choose(peer: CastClient): AdaptiveVideo {
        val display = peer.display ?: DisplayCaps.legacy
        fun hardware(spec: VideoSpec) = preferHardware && probes.getOrPut(spec) {
            WinNative.supportsVideo(spec.width, spec.height, spec.fps, spec.bitrate, spec.codec == "hevc")
        }
        plan?.let {
            val spec = it.target
            if (peer.supports(spec) && ((spec.codec == "avc" && !spec.extended) || hardware(spec))) return it
        }
        val limited = source.copy(hz = captureLimit)
        val encoding = if (hevcFailed || !preferHardware) Encoding.AVC else prefs.encoding
        val selected = chooseDesktopVideo(limited.modes(prefs.quality, display, preferHardware),
            encoding, peer::supports, ::hardware) ?: throw CaptureUnavailable()
        if (encoding == Encoding.HEVC && selected.codec != "hevc") hevcFailed = true
        val upgrade = if (prefs.quality == Quality.AUTO && display.hardware && preferHardware) {
            limited.modes(prefs.quality, display, promote = true, codec = selected.codec).firstOrNull {
                it != selected && it.width >= selected.width && it.height >= selected.height &&
                    it.fps >= selected.fps && peer.supports(it) && hardware(it)
            }
        } else null
        return AdaptiveVideo(selected, upgrade).also { plan = it }
    }

    private fun stream(peer: CastClient): Boolean {
        val sound = !source.window
        changingRate = false
        val rate = choose(peer)
        val spec = rate.target
        rate.resetWindow()
        update(Progress(CastStage.Starting, "正在建立加密媒体连接…"))
        val protectedReconnect = requested.get() != Mode.LIVE
        val tracks = when {
            protectedReconnect && peer.liveControls -> null
            peer.readyToResume -> peer.resumeMedia(spec, sound && !muted, prefs.quality)
            else -> peer.start(spec, sound && !protectedReconnect && (!peer.liveControls || !muted), prefs.quality)
        }
        if (stopped) return false
        val pump = MediaThreads(source, spec, test = fixture && source.handle == 0L, preferHardware = preferHardware)
        media = pump
        pump.muted = muted
        pump.paused = protectedReconnect
        // A protected reconnect needs only control traffic. Do not reopen WGC or WASAPI.
        if (!protectedReconnect) pump.start(checkNotNull(tracks).first, tracks.second)
        var applied = Mode.LIVE
        var confirmed = false
        var nextPing = 0L
        var began = System.nanoTime()
        var last: Progress? = null
        while (!stopped) {
            pump.failure?.let {
                if (it is IOException) throw it
                if (!peer.canResume || !preferHardware) throw CaptureUnavailable()
                if (spec.codec == "hevc") hevcFailed = true
                else if (!pump.hardware && !spec.extended) throw CaptureUnavailable()
                else preferHardware = false
                plan = null
                changingRate = true
                return true
            }
            if (pump.status == 2) throw SourceClosed()
            val minimized = pump.status == 1
            val wanted = requested.get()
            if (wanted == Mode.LIVE && applied != Mode.LIVE) return true
            if (wanted != applied) {
                pump.paused = true
                if (!peer.canHold) throw Unconfirmed()
                update(Progress(CastStage.Live, "已暂停发送，等待投影仪确认…"))
                try { peer.hold(wanted == Mode.HIDDEN) } catch (_: IOException) { throw Unconfirmed() }
                if (peer.liveControls && applied == Mode.LIVE) pump.close()
                applied = wanted
                held = applied
                confirmed = true
            }
            if (sound && applied == Mode.LIVE && !pump.paused) {
                val silence = muted || pump.audioFailed
                if (peer.liveControls && (pump.audioTrack != null) == silence && confirmed) {
                    if (silence) {
                        pump.muted = true
                        pump.audioTrack = null
                    }
                    pump.audioTrack = peer.changeAudio(!silence)
                }
                pump.muted = silence || muted || pump.paused
            }
            val now = System.nanoTime()
            if (now >= nextPing) {
                if (applied != Mode.LIVE && !fixture && !WinNative.sourcePresent(source.handle, source.pid, source.tid)) {
                    throw SourceClosed()
                }
                val presented = peer.ping()
                if (peer.keyframeRequested && !minimized && !pump.paused) pump.requestKeyframe()
                confirmed = confirmed || presented
                if (presented && peer.canResume && !minimized && !pump.paused && requested.get() == Mode.LIVE) {
                    if (pump.overloaded) {
                        captureLimit = if (spec.fps > 60) 60 else 30
                        plan = null
                        changingRate = true
                        return true
                    }
                    val next = rate.update(checkNotNull(tracks).first, (System.nanoTime() - now) / 1_000_000)
                    if (pump.needsRestart || (next != null && next.copy(bitrate = spec.bitrate) != spec)) {
                        changingRate = true
                        return true
                    }
                    if (next != null) pump.bitrate = next.bitrate
                } else rate.resetWindow()
                nextPing = now + if (confirmed) 1_000_000_000L else 240_000_000L
            }
            if (minimized) began = now
            if (!confirmed && (spec.extended || spec.codec == "hevc") && peer.canResume && now - began > 8_000_000_000L) {
                if (spec.codec == "hevc") hevcFailed = true else preferHardware = false
                plan = null
                changingRate = true
                return true
            }
            if (!confirmed && now - began > 12_000_000_000L) throw CaptureUnavailable()
            available = confirmed
            val status = when {
                applied == Mode.HIDDEN -> "画面已隐藏 · 声音已暂停"
                applied == Mode.FROZEN -> "画面已冻结 · 声音已暂停"
                minimized -> "所选窗口已最小化，已暂停投屏"
                !confirmed -> "等待投影仪显示第一帧…"
                else -> "${spec.width} × ${spec.height} · " + (if (spec.codec == "hevc") "H.265 " else "H.264 ") +
                    (if (pump.hardware) "硬件编码" else "软件编码") +
                    " · ${spec.fps} 帧上限\n" +
                    (if (hevcFailed) "H.265 不可用，已切换到 H.264\n" else "") +
                    (if (prefs.stats && rate.statistics().isNotEmpty()) rate.statistics() +
                        when (pump.gpuConversion) {
                            true -> " · GPU 转换\n"
                            false -> " · CPU 转换\n"
                            null -> "\n"
                        } else "") +
                    (if (prefs.stats) peer.playbackStats?.let { playbackText(it.fps, it.lateDrops) + "\n" }.orEmpty() else "") +
                    (if (rate.reduced) "网络波动，已自动调低画质\n"
                     else if (captureLimit < source.hz) "采集或编码负载较高，已降低帧率上限\n" else "") + when {
                    source.window -> "单窗口投屏 · 仅画面"
                    pump.audioFailed -> "系统声音不可用 · 仅画面"
                    muted -> "系统声音已关闭"
                    pump.packets == 0 -> "等待系统声音"
                    else -> "正在传输系统声音"
                }
            }
            val progress = Progress(if (confirmed) CastStage.Live else CastStage.Starting, status, applied,
                confirmed && peer.canHold, muted, confirmed && sound && !pump.audioFailed && applied == Mode.LIVE)
            if (progress != last) { update(progress); last = progress }
            Thread.sleep(45)
        }
        return false
    }
}
