package io.github.zhaibingye.flowlight.transport

import com.google.gson.JsonObject
import io.github.zhaibingye.flowlight.core.ControlError
import java.io.*
import java.net.Socket
import kotlin.test.*

class FeedbackTest {
    private class MemorySocket : Socket() {
        val bytes = ByteArrayOutputStream()
        override fun getOutputStream() = bytes
        override fun getInputStream() = bytes.toByteArray().inputStream()
        fun append(message: JsonObject) {
            val payload = message.toString().encodeToByteArray()
            DataOutputStream(bytes).apply { writeInt(payload.size); write(payload) }
        }
    }

    private val sid = "a".repeat(32)
    private fun message(id: Int, type: String = "PING", epoch: Int = 1, body: JsonObject = obj()) =
        obj("sid" to sid, "epoch" to epoch, "id" to id, "type" to type, "body" to body)

    private fun server(messages: List<JsonObject>): Pair<Channel, MemorySocket> {
        val wire = MemorySocket()
        messages.forEach(wire::append)
        val channel = Channel(wire, sid, serverControl = true)
        wire.bytes.reset()
        return channel to wire
    }

    @Test fun duplicateReturnsOriginalResultWithFreshReplyIdAndNoSecondHandlerCall() {
        val config = message(1, "CONFIG")
        val (channel, wire) = server(listOf(config, config, message(2, "HIDE"), config, message(3)))
        val result = obj("videoTicket" to "fixture")
        assertEquals("CONFIG", channel.receive().str("type"))
        channel.send("READY", result, true)
        result.addProperty("videoTicket", "changed")
        assertEquals("HIDE", channel.receive().str("type"))
        channel.send("ACK", reply = true)
        assertEquals(3, channel.receive().int("id"))
        val answers = DataInputStream(wire.getInputStream())
        for ((index, request) in listOf(1, 1, 2, 1).withIndex()) {
            val reply = readObject(answers)
            assertEquals(index + 1, reply.int("id"))
            assertEquals(request, reply.int("replyTo"))
            if (request == 1) assertEquals("fixture", reply.getAsJsonObject("body").str("videoTicket"))
        }
        assertEquals(-1, answers.read())
    }

    @Test fun sameIdCannotChangeActionBodyOrEpoch() {
        val original = message(1, "HIDE")
        for (changed in listOf(message(1, "FREEZE"), message(1, "HIDE", 2),
                message(1, "HIDE", body = obj("extra" to true)), message(3))) {
            val (channel, _) = server(listOf(original, changed))
            channel.receive()
            channel.send("ACK", reply = true)
            assertFailsWith<IllegalArgumentException> { channel.receive() }
        }
    }

    @Test fun historyRetainsExactlyLast64IncludingFirstStillInWindow() {
        val (channel, wire) = server((1..65).map { message(it) } + listOf(message(2), message(1)))
        repeat(65) {
            channel.receive()
            channel.send("PONG", reply = true)
        }
        assertFailsWith<IllegalArgumentException> { channel.receive() }
        val answers = DataInputStream(wire.getInputStream())
        repeat(65) { readObject(answers) }
        assertEquals(2, readObject(answers).int("replyTo"))
        assertEquals(-1, answers.read())
    }

    @Test fun firstFrameAndWindowDeltasAreDeliveredBeforePongWithoutExtraSampling() {
        val wire = MemorySocket()
        val writer = Channel(wire, sid)
        var calls = 0
        val reporter = PlaybackReporter(1, object : PlaybackMonitor {
            override fun playbackCounters(): PlaybackCounters {
                calls++
                return PlaybackCounters(30L * calls, calls.toLong(), 123L)
            }
        }, since = 0)
        fun heartbeat(ms: Long, shown: Boolean = true) {
            reporter.beforePong(writer, shown, ms * 1_000_000)
            writer.send("PONG")
        }
        heartbeat(200, false)
        heartbeat(400)
        heartbeat(900)
        heartbeat(1000)
        heartbeat(2000)
        assertEquals(3, calls)
        val replies = DataInputStream(wire.getInputStream())
        fun next(type: String) = readObject(replies).also { assertEquals(type, it.str("type")) }.getAsJsonObject("body")
        next("PONG")
        assertEquals(123L, next("PRESENTED").long("ptsUs"))
        next("PONG")
        next("PONG")
        assertEquals(60, next("STATS").int("rendered"))
        next("PONG")
        val stats = next("STATS")
        assertEquals(30, stats.int("rendered"))
        assertEquals(1, stats.int("lateDrops"))
        assertTrue(stats.get("queueMs").isJsonNull)
        next("PONG")
        assertEquals(-1, replies.read())
    }

    @Test fun clientAcceptsOnlyCurrentOrderedFeedbackAndMatchingResponse() {
        val wire = MemorySocket()
        wire.append(message(1, "PRESENTED", body = obj("configId" to 1, "stream" to "VIDEO", "ptsUs" to null)))
        val sample = obj("configId" to 1, "intervalMs" to 1500, "rendered" to 45, "lateDrops" to 2)
        wire.append(message(2, "STATS", body = sample))
        wire.append(message(3, "PONG").apply { addProperty("replyTo", 1) })
        val feedback = PlaybackFeedback(1)
        Channel(wire, sid).request("PING", expect = "PONG", onEvent = feedback::accept)
        assertTrue(feedback.presented)
        assertNull(feedback.firstPtsUs)
        assertEquals(30L, feedback.stats?.fps)
        assertFails { feedback.accept("STATS", sample) }
        assertFails { feedback.accept("PRESENTED", obj("configId" to 1, "stream" to "VIDEO", "ptsUs" to 0)) }
        assertFails { PlaybackFeedback(1).accept("STATS", sample) }
        assertFails { PlaybackFeedback(2).accept("STATS", sample) }
        feedback.beginPing()
        assertFails { feedback.accept("STATS", sample.apply { addProperty("lateDrops", -1) }) }
    }

    @Test fun startupRefreshIsNegotiatedBoundedAndStopsAfterFirstFrame() {
        val wire = MemorySocket()
        val writer = Channel(wire, sid)
        val report = PlaybackReporter(4, null, since = 0, requestKeyframes = true)
        for (ms in listOf(0, 990, 1000, 1490, 1999, 2000, 3000, 4000, 5000)) {
            report.beforePong(writer, false, ms * 1_000_000L)
        }
        report.beforePong(writer, true, 6_000_000_000)
        report.beforePong(writer, false, 7_000_000_000)
        writer.send("PONG")
        val input = DataInputStream(wire.getInputStream())
        repeat(3) {
            val request = readObject(input)
            assertEquals("KEYFRAME", request.str("type"))
            assertEquals(4, request.getAsJsonObject("body").int("configId"))
        }
        assertEquals("PRESENTED", readObject(input).str("type"))
        assertEquals("PONG", readObject(input).str("type"))
        assertEquals(0, input.available())
    }

    @Test fun rapidRefreshRequestsAreCoalescedAndCannotCrossConfigurations() {
        val body = obj("configId" to 3, "reason" to "startup")
        assertFails { PlaybackFeedback(3).accept("KEYFRAME", body) }
        assertFails { PlaybackFeedback(4, true).accept("KEYFRAME", body) }
        val feedback = PlaybackFeedback(3, true)
        fun request(ms: Long): Boolean {
            feedback.beginPing()
            feedback.acceptAt("KEYFRAME", body, ms * 1_000_000L)
            return feedback.keyframe
        }
        assertTrue(request(0))
        assertFails { feedback.accept("KEYFRAME", body) }
        assertFalse(request(499))
        assertTrue(request(500))
        assertTrue(request(1000))
        assertFalse(request(2000))
        feedback.beginPing()
        feedback.accept("PRESENTED", obj("configId" to 3, "stream" to "VIDEO", "ptsUs" to null))
        assertFails { request(3000) }
    }

    @Test fun errorsHaveTypedPublicReasonsAndCannotBorrowAnotherRequestId() {
        fun request(reply: Int) {
            val wire = MemorySocket()
            wire.append(message(1, "ERROR", body = obj("code" to "CODEC", "retryable" to false))
                .apply { addProperty("replyTo", reply) })
            Channel(wire, sid).request("CONFIG", expect = "READY")
        }
        val error = assertFailsWith<RemoteError> { request(1) }
        assertEquals(ControlError.CODEC, error.code)
        assertFalse(error.retryable)
        assertFailsWith<IllegalArgumentException> { request(2) }
    }
}
