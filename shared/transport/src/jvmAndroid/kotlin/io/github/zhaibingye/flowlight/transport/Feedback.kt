package io.github.zhaibingye.flowlight.transport

import com.google.gson.JsonObject
import java.io.IOException
import io.github.zhaibingye.flowlight.core.ControlError

class RemoteError(val code: ControlError, val retryable: Boolean) : IOException(code.name)

/** A read-only snapshot. No decoder, UI or media buffer is retained by the control worker. */
data class PlaybackCounters(val rendered: Long, val lateDrops: Long, val firstPtsUs: Long? = null)
interface PlaybackMonitor {
    fun playbackCounters(): PlaybackCounters?
}

data class PlaybackStats(val intervalMs: Long, val rendered: Long, val lateDrops: Long) {
    init {
        require(intervalMs in 1..Int.MAX_VALUE.toLong())
        require(rendered in 0..Int.MAX_VALUE.toLong() && lateDrops in 0..Int.MAX_VALUE.toLong())
    }
    val fps get() = rendered * 1000 / intervalMs
}

/** The decoder only sets its existing first-frame flag. The control loop samples on heartbeats. */
internal class PlaybackReporter(private val configId: Int, private val monitor: PlaybackMonitor?,
                                private var since: Long = System.nanoTime(),
                                private val requestKeyframes: Boolean = false) {
    private var nextRequest = since + 1_000_000_000L
    private var requests = 0
    private var reported = false
    private var rendered = 0L
    private var skipped = 0L

    fun beforePong(control: Channel, presented: Boolean, now: Long = System.nanoTime()) {
        if (!presented) {
            if (requestKeyframes && !reported && requests < 3 && now - nextRequest >= 0) {
                control.event("KEYFRAME", obj("configId" to configId, "reason" to "startup"))
                requests++
                nextRequest = now + 1_000_000_000L
            }
            return
        }
        val elapsedMs = (now - since) / 1_000_000
        if (reported && (elapsedMs < 1000 || monitor == null)) return
        val snapshot = monitor?.playbackCounters()
        if (!reported) {
            control.event("PRESENTED", obj("stream" to "VIDEO", "configId" to configId, "ptsUs" to snapshot?.firstPtsUs))
            reported = true
        }
        if (snapshot == null || elapsedMs < 1000) return
        control.event("STATS", obj("configId" to configId, "intervalMs" to elapsedMs,
            "rendered" to snapshot.rendered - rendered, "lateDrops" to snapshot.lateDrops - skipped,
            "decoded" to null, "decodeUs" to null, "queueMs" to null, "audioUnderruns" to null))
        rendered = snapshot.rendered
        skipped = snapshot.lateDrops
        since = now
    }
}

internal class PlaybackFeedback(private val configId: Int, private val allowKeyframes: Boolean = false) {
    var keyframe = false
        private set
    private var lastRequest: Long? = null
    private var requested = false
    private var attempts = 0
    var presented = false
        private set
    var firstPtsUs: Long? = null
        private set
    var stats: PlaybackStats? = null
        private set
    private var gotStats = false

    fun beginPing() {
        gotStats = false
        requested = false
        keyframe = false
    }

    fun accept(type: String, body: JsonObject) = acceptAt(type, body, System.nanoTime())

    internal fun acceptAt(type: String, body: JsonObject, now: Long) {
        require(body.int("configId") == configId)
        require(!requested)
        when (type) {
            "KEYFRAME" -> {
                require(allowKeyframes && !presented && body.str("reason") == "startup")
                requested = true
                if (attempts < 3 && lastRequest?.let { now - it < 500_000_000L } != true) {
                    keyframe = true
                    lastRequest = now
                    attempts++
                }
            }
            "PRESENTED" -> {
                require(!presented && body.str("stream") == "VIDEO")
                firstPtsUs = if (body.get("ptsUs").isJsonNull) null
                    else body.long("ptsUs").also { require(it >= 0) }
                presented = true
            }
            "STATS" -> {
                require(presented && !gotStats)
                stats = PlaybackStats(body.long("intervalMs"), body.long("rendered"), body.long("lateDrops"))
                gotStats = true
            }
            else -> throw IOException("Unexpected control event")
        }
    }
}
