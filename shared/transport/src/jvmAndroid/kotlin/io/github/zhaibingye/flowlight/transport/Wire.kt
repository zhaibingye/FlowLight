package io.github.zhaibingye.flowlight.transport

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.github.zhaibingye.flowlight.core.*
import java.io.*
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

const val CAST_PORT = 54682

fun localAddress(ip: String): InetAddress {
    val fields = ip.split('.')
    require(fields.size == 4)
    val bytes = ByteArray(4) { i ->
        val n = fields[i].toIntOrNull()
        require(n != null && n in 0..255 && fields[i] == n.toString())
        n.toByte()
    }
    return InetAddress.getByAddress(bytes).also {
        require(it.isSiteLocalAddress && bytes[3].toInt() !in listOf(0, -1))
    }
}

data class VideoSpec(val width: Int, val height: Int, val fps: Int, val bitrate: Int, val codec: String = "avc") {
    init {
        require(codec == "avc" || codec == "hevc")
        require(width in 64..3840 && height in 64..3840 && width % 2 == 0 && height % 2 == 0)
        require(minOf(width, height) <= 2160 && fps in 1..120 && bitrate in 100_000..80_000_000)
    }
    val extended get() = width * height > 1920 * 1080 || maxOf(width, height) > 1920 ||
        fps > 30 || bitrate > 10_000_000
}

internal fun obj(vararg entries: Pair<String, Any?>) = JsonObject().apply {
    entries.forEach { (k, v) ->
        when (v) {
            null -> add(k, JsonNull.INSTANCE)
            is Number -> addProperty(k, v)
            is Boolean -> addProperty(k, v)
            is String -> addProperty(k, v)
            is JsonObject -> add(k, v)
            else -> error("Invalid field")
        }
    }
}

internal fun JsonObject.str(key: String): String =
    getAsJsonPrimitive(key).also { require(it.isString) }.asString
internal fun JsonObject.int(key: String): Int =
    getAsJsonPrimitive(key).also { require(it.isNumber) }.asString.toInt()

internal fun JsonObject.long(key: String): Long =
    getAsJsonPrimitive(key).also { require(it.isNumber) }.asString.toLong()
internal fun JsonObject.bool(key: String): Boolean =
    getAsJsonPrimitive(key).also { require(it.isBoolean) }.asBoolean
internal fun JsonObject.flag(key: String): Boolean = has(key) && bool(key)

/** Only the object/scalar subset is negotiated for M2. Reject duplicates before constructing a tree. */
internal fun readObject(input: DataInputStream, digest: MessageDigest? = null): JsonObject {
    val size = input.readInt()
    require(size in 1..65536)
    val bytes = ByteArray(size).also(input::readFully)
    digest?.update(bytes)
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    val reader = JsonReader(StringReader(text)).apply { strictness = Strictness.STRICT }
    fun read(depth: Int): JsonObject {
        require(depth <= 16)
        reader.beginObject()
        val result = JsonObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(!result.has(key))
            when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> result.add(key, read(depth + 1))
                JsonToken.STRING -> result.addProperty(key, reader.nextString())
                JsonToken.NUMBER -> result.addProperty(key, reader.nextString().toLong())
                JsonToken.BOOLEAN -> result.addProperty(key, reader.nextBoolean())
                JsonToken.NULL -> { reader.nextNull(); result.add(key, JsonNull.INSTANCE) }
                else -> throw IOException("Unsupported FLP value")
            }
        }
        reader.endObject()
        return result
    }
    return read(1).also { require(reader.peek() == JsonToken.END_DOCUMENT) }
}

/** One authenticated control connection owns a single epoch. No media bytes enter this history. */
private class ReplyHistory {
    val digest = MessageDigest.getInstance("SHA-256")
    private val replies = LinkedHashMap<Int, Entry>()
    private var pending: ByteArray? = null
    class Entry(val fingerprint: ByteArray, val type: String, val body: JsonObject)

    fun match(id: Int, last: Int): Entry? {
        val fingerprint = digest.digest()
        if (id <= last) {
            val old = requireNotNull(replies[id])
            require(fingerprint.contentEquals(old.fingerprint))
            return old
        }
        pending = fingerprint
        return null
    }

    fun remember(id: Int, type: String, body: JsonObject) {
        val fingerprint = checkNotNull(pending)
        if (replies.size == 64) replies.remove(replies.keys.first())
        replies[id] = Entry(fingerprint, type, body.deepCopy())
        pending = null
    }
}

internal class Channel(val socket: Socket, var sid: String? = null, var epoch: Int = 1,
                       serverControl: Boolean = false) {
    val input = DataInputStream(socket.getInputStream())
    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 16384))
    private var sent = 0
    private var received = 0
    private var history = if (serverControl) ReplyHistory() else null
    fun disableHistory() { history = null }

    private fun write(type: String, body: JsonObject, replyTo: Int?, flush: Boolean) {
        sent = Math.addExact(sent, 1)
        val message = obj("id" to sent, "type" to type, "body" to body)
        if (replyTo != null) message.addProperty("replyTo", replyTo)
        sid?.let { message.addProperty("sid", it); message.addProperty("epoch", epoch) }
        val bytes = message.toString().encodeToByteArray()
        require(bytes.size in 1..65536)
        output.writeInt(bytes.size)
        output.write(bytes)
        if (flush) output.flush()
    }

    fun send(type: String, body: JsonObject = obj(), reply: Boolean = false) {
        write(type, body, if (reply) received else null, true)
        if (reply) history?.remember(received, type, body)
    }

    // Only the control worker writes. An event and the following PONG share a flush.
    fun event(type: String, body: JsonObject) = write(type, body, null, false)

    fun receive(replyTo: Int? = null, onEvent: ((String, JsonObject) -> Unit)? = null): JsonObject {
        var extras = 0
        while (true) {
            val m = readObject(input, history?.digest)
            val id = m.int("id")
            val old = history?.match(id, received)
            if (old != null) {
                // The digest covers the exact original envelope, including sid and epoch when present.
                require(++extras <= 64)
                write(old.type, old.body, id, true)
                continue
            }
            require(id == Math.addExact(received, 1))
            sid?.let { require(m.str("sid") == it && m.int("epoch") == epoch) }
            require(m.get("body")?.isJsonObject == true)
            if (replyTo != null && !m.has("replyTo") && onEvent != null) {
                require(++extras <= 2)
                onEvent(m.str("type"), m.getAsJsonObject("body"))
                received = id
                continue
            }
            if (replyTo == null) require(!m.has("replyTo")) else require(m.int("replyTo") == replyTo)
            received = id
            return m
        }
    }

    fun request(type: String, body: JsonObject = obj(), expect: String = "ACK",
                onEvent: ((String, JsonObject) -> Unit)? = null): JsonObject {
        send(type, body)
        val answer = receive(sent, onEvent)
        val result = answer.getAsJsonObject("body")
        if (answer.str("type") == "ERROR") throw RemoteError(ControlError.valueOf(result.str("code")), result.bool("retryable"))
        require(answer.str("type") == expect)
        if (expect == "WELCOME") {
            require(answer.str("sid") == result.str("sid") && answer.int("epoch") == result.int("epoch"))
        }
        return result
    }
}

class MediaSink internal constructor(private val output: DataOutputStream, private val stream: Stream,
    private val configId: UInt = 1u) {
    private val header = ByteArray(MediaHeader.BYTES)
    private val chunk = ByteArray(16384)
    private var next = 0u
    internal val meter = WriteMeter()

    fun send(buffer: ByteBuffer, ptsUs: Long, flags: Int) {
        require(ptsUs >= 0)
        val frame = MediaHeader(stream, flags, configId, next++, ptsUs.toULong(), buffer.remaining())
        frame.writeTo(header)
        if (stream == Stream.VIDEO) meter.begin(System.nanoTime())
        output.write(header)
        while (buffer.hasRemaining()) {
            val count = minOf(chunk.size, buffer.remaining())
            buffer.get(chunk, 0, count)
            output.write(chunk, 0, count)
        }
        output.flush()
        if (stream == Stream.VIDEO) meter.end(System.nanoTime(), frame.payloadBytes)
    }
}

class MediaSource internal constructor(private val input: DataInputStream, private val stream: Stream,
    private val configId: UInt = 1u) {
    private val header = ByteArray(MediaHeader.BYTES)
    private val chunk = ByteArray(16384)
    private var next = 0u
    private var previous = 0uL
    @Volatile var bytesRead = 0L
        private set

    /** Read into the codec-owned buffer. Only the small initial codec configuration is copied. */
    fun read(target: ByteBuffer): MediaHeader {
        input.readFully(header)
        val h = MediaHeader.parse(header, stream)
        require(h.sequence == next && h.configId == configId && h.payloadBytes <= target.remaining())
        require(h.ptsUs <= Long.MAX_VALUE.toULong() && h.ptsUs >= previous)
        if (next == 0u) require(h.flags == MediaHeader.CONFIG) else {
            require(h.flags and MediaHeader.CONFIG == 0)
            if (stream == Stream.VIDEO && next == 1u) require(h.flags and MediaHeader.KEYFRAME != 0)
        }
        next++
        previous = h.ptsUs
        var left = h.payloadBytes
        while (left > 0) {
            val count = minOf(chunk.size, left)
            input.readFully(chunk, 0, count)
            target.put(chunk, 0, count)
            left -= count
        }
        bytesRead += h.payloadBytes
        return h
    }
}

internal class Ticket(private val stream: Stream, private val created: Long = System.nanoTime()) {
    val value = org.bouncycastle.util.encoders.Base64.toBase64String(secret(32))
        .replace('+', '-').replace('/', '_').trimEnd('=')
    private val used = AtomicBoolean()
    fun claim(token: String, purpose: String, now: Long = System.nanoTime()) {
        require(purpose == stream.name && now - created in 0..5_000_000_000L)
        require(token == value && used.compareAndSet(false, true))
    }
}
