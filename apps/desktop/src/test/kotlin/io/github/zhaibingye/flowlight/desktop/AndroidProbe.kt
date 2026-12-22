package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.sender.ui.CastStage
import io.github.zhaibingye.flowlight.transport.CastClient
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Test classes only. Requires a local adb forward to the isolated benchmark receiver. */
fun main(args: Array<String>) {
    WinNative.load(Path.of(args.first()))
    val hevc = args.getOrNull(1) == "--soak-hevc"
    val soakSeconds = if (hevc || args.getOrNull(1) == "--soak") {
        require(args.size == 3)
        args[2].toLong().also { require(it in 15..86400) }
    } else null
    val delayed = if (args.getOrNull(1) == "--delay") DelayedReceiver() else null
    val target = if (args.size == 2 && delayed == null) {
        val (window, pid, tid) = args[1].split(' ')
        Source(window.toLong(), pid.toInt(), tid.toInt(), 640, 360, "fixture")
    } else Source(0,0,0,1280,720,"fixture")
    val events = LinkedBlockingQueue<Progress>()
    val prefs = SenderPreferences(encoding = if (hevc) Encoding.HEVC else Encoding.AUTO)
    val session = DesktopSession(target, prefs, null, null, update = events::offer)
    val worker = thread { session.run() }
    fun await(label: String, matches: (Progress) -> Boolean) {
        val end = System.nanoTime() + if (label == "RECOVERED") 135_000_000_000L else 24_000_000_000L
        while (System.nanoTime() < end) {
            val event = events.poll(1, TimeUnit.SECONDS) ?: continue
            if (matches(event)) {
                val encoder = when {
                    "硬件编码" in event.text -> " HW"
                    "软件编码" in event.text -> " SW"
                    else -> ""
                }
                if (hevc && label in setOf("LIVE_AV", "RESUMED_AV")) {
                    when {
                        "· H.265 硬件编码" in event.text -> println("HEVC_HW")
                        "已切换到 H.264" in event.text -> println("AVC_FALLBACK")
                        else -> error("Unexpected video mode")
                    }
                }
                println(label + encoder)
                return
            }
            check(event.stage != CastStage.Idle) { "session ended during $label: ${event.text}" }
        }
        error("timeout: $label")
    }
    try {
        await("PIN") { it.stage == CastStage.Pin }
        session.submit(checkNotNull(readlnOrNull()).toCharArray(), false)
        if (target.window) {
            await("WINDOW_LIVE") { it.controls && !it.canMute && "单窗口" in it.text }
            await("WINDOW_MINIMIZED") { it.controls && "最小化" in it.text }
            await("WINDOW_RESTORED") { it.controls && "单窗口" in it.text }
            await("WINDOW_CLOSED") { it.stage == CastStage.Idle && "已关闭" in it.text }
            return
        }
        await("LIVE_AV") { it.controls && it.canMute && "正在传输" in it.text }
        if (delayed != null) {
            Thread.sleep(3400)
            delayed.delay = true
            println("DELAY_ON")
            await("RATE_LOWER") { it.controls && "网络波动" in it.text }
            await("FPS_LOWER") { it.controls && "24 帧上限" in it.text }
            await("SIZE_LOWER") { it.controls && "852 × 480" in it.text }
            delayed.delay = false
            println("DELAY_OFF")
            await("RECOVERED") { it.controls && "1280 × 720" in it.text && "30 帧上限" in it.text && "网络波动" !in it.text }
            return
        }
        if (soakSeconds == null) Thread.sleep(4400) else {
            val start = System.nanoTime()
            var nextSample = 0L
            while (true) {
                val elapsed = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)
                if (elapsed >= nextSample || elapsed >= soakSeconds) {
                    println("SAMPLE $elapsed")
                    if (elapsed >= soakSeconds) break
                    nextSample += 30
                }
                val event = events.poll(500, TimeUnit.MILLISECONDS)
                check(worker.isAlive && (event == null || event.stage == CastStage.Live)) {
                    "unexpected session change after $elapsed s"
                }
            }
        }
        session.mute()
        await("MUTE") { it.muted && it.controls }
        session.mute()
        await("UNMUTE") { it.canMute && !it.muted }
        session.toggle(Mode.FROZEN)
        await("FREEZE") { it.mode == Mode.FROZEN }
        Thread.sleep(1400)
        session.toggle(Mode.HIDDEN)
        await("HIDE") { it.mode == Mode.HIDDEN }
        Thread.sleep(800)
        // Drop all sockets, without changing any app state or the machine's network.
        val field = DesktopSession::class.java.getDeclaredField("live").apply { isAccessible = true }
        (field.get(session) as CastClient).close()
        await("RECONNECTING") { it.stage == CastStage.Reconnecting }
        await("HIDDEN_AGAIN") {
            check(it.stage != CastStage.Live || !it.controls || it.mode == Mode.HIDDEN)
            it.mode == Mode.HIDDEN && it.controls
        }
        Thread.sleep(1200)
        session.toggle(Mode.HIDDEN)
        await("RESUMED_AV") { it.controls && it.mode == Mode.LIVE && "正在传输" in it.text }
        Thread.sleep(2200)
        session.cancel()
        await("STOP") { it.stage == CastStage.Idle && it.text.isEmpty() }
    } finally {
        session.cancel()
        worker.join(4000)
        delayed?.close()
        check(!worker.isAlive)
    }
}
