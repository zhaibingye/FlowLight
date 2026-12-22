package io.github.zhaibingye.flowlight.transport

import com.google.gson.JsonObject
import io.github.zhaibingye.flowlight.core.*
import java.io.*
import java.net.*
import java.security.KeyStore
import java.util.concurrent.*
import java.util.concurrent.atomic.*

private const val PAIR_SECONDS = 60L
private const val FLP_MAJOR = 1
private const val FLP_MINOR = 1
private val timer = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "FLP deadlines").apply { isDaemon = true } }
    .apply { removeOnCancelPolicy = true }

internal val pendingDeadlines get() = timer.queue.size

class Link : Closeable {
    // Register the raw transport before its TLS wrapper. Drain ownership under one
    // lock, then close outside it so a blocking write can be interrupted safely.
    private val sockets = linkedSetOf<Socket>()
    private val tracks = mutableMapOf<Stream, Pair<Socket, Socket>>()
    private var abort: ScheduledFuture<*>? = null
    @Volatile var closed = false
        private set
    internal val socketCount get() = synchronized(this) { sockets.size }
    internal val trackCount get() = synchronized(this) { tracks.size }

    private fun discard(socket: Socket) {
        try { socket.close() } catch (_: IOException) {}
    }

    internal fun own(socket: Socket, timeout: Int = 5000): Socket {
        try {
            if (closed) throw EOFException()
            socket.tcpNoDelay = true
            socket.soTimeout = timeout
            synchronized(this) {
                if (closed) throw EOFException()
                sockets.add(socket)
            }
            return socket
        } catch (failure: Exception) {
            discard(socket)
            throw failure
        }
    }

    @Synchronized internal fun track(stream: Stream, raw: Socket, tls: Socket) {
        if (closed) throw EOFException()
        check(stream !in tracks && raw in sockets && tls in sockets)
        tracks[stream] = raw to tls
    }

    internal fun retire(stream: Stream) {
        val (raw, tls) = synchronized(this) {
            val pair = tracks.remove(stream) ?: return
            sockets.remove(pair.first)
            sockets.remove(pair.second)
            pair
        }
        discard(raw)
        discard(tls)
    }

    internal fun deadline(seconds: Long) = timer.schedule({ close() }, seconds, TimeUnit.SECONDS)

    @Synchronized internal fun closeAfter(graceMs: Long) {
        if (!closed && abort == null) abort = timer.schedule({ close() }, graceMs, TimeUnit.MILLISECONDS)
    }

    override fun close() {
        val owned = synchronized(this) {
            if (closed) return
            closed = true
            abort?.cancel(false)
            abort = null
            tracks.clear()
            sockets.toList().also { sockets.clear() }
        }
        owned.forEach(::discard)
    }
}

private fun VideoSpec.body() = obj("codec" to codec, "width" to width, "height" to height,
    "fpsNum" to fps, "fpsDen" to 1, "bitrateBps" to bitrate, "rotation" to 0)

private fun parseVideo(v: JsonObject): VideoSpec {
    require(v.int("fpsDen") == 1 && v.int("rotation") == 0)
    return VideoSpec(v.int("width"), v.int("height"), v.int("fpsNum"), v.int("bitrateBps"), v.str("codec"))
}

private fun audioSpec() = obj("codec" to "aac-lc", "channels" to 2, "sampleRate" to 48000, "bitrateBps" to 128000)

class Busy : IOException()
class PairFailed(cause: Exception) : IOException("Pairing failed", cause)

private const val KNOWN = 0x464c4b21 // FLK!
private const val RECOVER = 0x464c5221 // FLR!
private const val NONCE_EXPIRED = 2

class CastClient(
    private val address: InetAddress, private val port: Int = CAST_PORT,
    private val options: ClientOptions = ClientOptions(),
) : Closeable {
    val link = Link()
    private lateinit var peer: SecurePeer
    private lateinit var control: Channel
    private lateinit var sid: String
    private var epoch = 1
    private var ticket: String? = null
    private var modern = false
    private var configId = 1
    private var held = false
    private var audioEnabled = false
    var liveControls = false
        private set
    val readyToResume get() = liveControls && held
    val keyframeRequested get() = !held && feedback?.keyframe == true
    private var feedback: PlaybackFeedback? = null
    val playbackStats get() = feedback?.stats
    val firstPresentedUs get() = feedback?.firstPtsUs
    var display: DisplayCaps? = null
        private set
    var devicePreferences = DevicePreferences()
        private set
    private var accepted: VideoSpec? = null
    var canHold = false
        private set
    val canResume get() = ticket != null

    private var selected: InetSocketAddress? = null
    private val primary = InetSocketAddress(address, port)
    private val routes = buildList {
        add(primary)
        val target = options.target
        if (target != null && target.id.isNotEmpty() && primary == InetSocketAddress(localAddress(target.host), target.port)) {
            options.alternatives.asSequence().filter { it.id == target.id && it != target }
                .distinct().take(2).forEach { add(InetSocketAddress(localAddress(it.host), it.port)) }
        }
    }

    private fun open(route: InetSocketAddress, timeout: Int): Socket {
        val socket = link.own(Socket())
        try {
            socket.connect(route, timeout)
            return socket
        } catch (e: Exception) {
            val _ = runCatching { socket.close() }
            throw e
        }
    }

    private fun dial(preferred: InetSocketAddress? = null): Socket {
        // Pin control, video and audio to the first connected address for this attempt.
        selected?.let { return open(it, 4000) }
        val order = if (preferred != null && preferred in routes) listOf(preferred) + (routes - preferred) else routes
        val (route, socket) = connectFirst(order, { link.closed }, connect = ::open)
        selected = route
        return socket
    }

    private fun confirmedAddress(): String {
        val route = selected
        return if (route != null && route != primary) {
            Endpoint(requireNotNull(route.address.hostAddress), route.port).address
        } else options.target?.address.orEmpty()
    }

    fun authenticate(identity: KeyStore.PrivateKeyEntry, enterPin: () -> CharArray) {
        val timeout = link.deadline(PAIR_SECONDS + 6)
        try {
            val known = options.target?.let { options.trust?.find(it) }
            if (known != null) {
                val raw = dial()
                DataOutputStream(raw.getOutputStream()).apply {
                    writeInt(KNOWN)
                    write(fingerprint(identity.certificate as java.security.cert.X509Certificate))
                }
                when (raw.getInputStream().read()) {
                    1 -> Unit
                    0 -> throw Busy()
                    else -> throw IdentityChanged()
                }
                peer = SecurePeer(identity, known.key())
                try { control = Channel(link.own(peer.connect(raw, true), 6000)) }
                catch (_: javax.net.ssl.SSLException) { throw IdentityChanged() }
            } else {
                dial().use { raw ->
                    DataOutputStream(raw.getOutputStream()).writeInt(MAGIC)
                    val input = DataInputStream(raw.getInputStream())
                    if (input.readUnsignedByte() != 1) throw Busy()
                    val nonce = ByteArray(16).also(input::readFully)
                    val pin = enterPin()
                    try {
                        require(pin.size == 6 && pin.all { it in '0'..'9' })
                        peer = pair(raw, identity, true, nonce, pin)
                        require(input.readUnsignedByte() == 1)
                    } catch (failure: Exception) {
                        throw PairFailed(failure)
                    } finally { pin.fill('\u0000') }
                }
                control = Channel(link.own(peer.connect(dial(), true), 6000))
            }
            val remember = known != null || (options.trust != null && options.remember())
            // Only trust an authenticated identity, including when re-pairing at a new IP.
            val prior = known ?: options.trust?.list()?.singleOrNull { it.fingerprint == peer.peerId }
            devicePreferences = prior?.preferences ?: DevicePreferences()
            val welcome = control.request("HELLO", obj("major" to FLP_MAJOR, "minor" to FLP_MINOR,
                "videoModes" to true, "controlEvents" to true, "liveControls" to true, "remember" to remember, "name" to options.name,
                "reconnect" to (devicePreferences.reconnect ?: options.reconnect)), "WELCOME")
            acceptWelcome(welcome)
            if (modern && remember && welcome.bool("remembered")) {
                options.trust?.save(Device(peer.peerId, welcome.str("name"), welcome.str("id"),
                    confirmedAddress(), devicePreferences))
            }
        } finally { timeout.cancel(false) }
    }

    private fun acceptWelcome(welcome: JsonObject) {
        val newSid = welcome.str("sid")
        require(newSid.matches(Regex("[0-9a-f]{32}")) && welcome.int("epoch") == epoch &&
            welcome.int("major") == FLP_MAJOR && welcome.int("minor") in 0..FLP_MINOR)
        if (::sid.isInitialized) require(sid == newSid)
        sid = newSid
        control.sid = sid
        control.epoch = epoch
        modern = welcome.int("minor") == 1
        val caps = welcome.getAsJsonObject("receiverCaps")
        canHold = modern && caps?.flag("hold") == true
        val enhanced = modern && caps?.flag("controlEvents") == true
        liveControls = enhanced && canHold && caps.flag("liveControls")
        configId = if (liveControls) welcome.int("configId").also { require(it >= epoch) } else epoch
        if (liveControls) {
            val state = welcome.str("state")
            require(state in setOf("LIVE", "FROZEN", "HIDDEN"))
            held = state != "LIVE"
        }
        feedback = if (enhanced) PlaybackFeedback(configId, liveControls) else null
        display = if (modern) welcome.getAsJsonObject("receiverCaps")?.getAsJsonObject("display")?.let {
            DisplayCaps(it.int("width"), it.int("height"), it.int("hz"), it.bool("hardware"))
        } else null
        ticket = if (modern && welcome.has("resumeTicket")) welcome.str("resumeTicket") else null
    }

    /** Reuse only a confirmed peer pin. New TLS context, authenticated ticket and new media sockets. */
    fun resume(identity: KeyStore.PrivateKeyEntry, previous: CastClient, remainingMs: Long = 15_000L) {
        if (remainingMs <= 0) throw SocketTimeoutException()
        val timeout = timer.schedule({ close() }, remainingMs, TimeUnit.MILLISECONDS)
        try {
            reconnect(identity, previous)
        } finally {
            timeout.cancel(false)
        }
        if (link.closed) throw SocketTimeoutException()
    }

    private fun reconnect(identity: KeyStore.PrivateKeyEntry, previous: CastClient) {
        devicePreferences = previous.devicePreferences
        val raw = dial(previous.selected)
        DataOutputStream(raw.getOutputStream()).writeInt(RECOVER)
        when (raw.getInputStream().read()) {
            1 -> Unit
            NONCE_EXPIRED -> throw SessionGone()
            else -> throw Busy()
        }
        peer = previous.peer.fresh(identity)
        sid = previous.sid
        epoch = Math.addExact(previous.epoch, 1)
        control = Channel(link.own(peer.connect(raw, true), 6000))
        acceptWelcome(control.request("RECONNECT", obj("sid" to sid, "epoch" to previous.epoch,
            "resumeTicket" to requireNotNull(previous.ticket), "videoModes" to true, "controlEvents" to true, "liveControls" to true, "major" to FLP_MAJOR, "minor" to FLP_MINOR), "WELCOME"))
    }

    fun hold(hidden: Boolean) {
        check(canHold)
        val ack = control.request(if (hidden) "HIDE" else "FREEZE", obj())
        if (feedback != null) {
            val expected = if (hidden) "HIDDEN" else "FROZEN"
            if (ack.int("configId") != configId || ack.str("state") != expected) throw IOException("Hold not confirmed")
        }
        if (liveControls) {
            held = true
            accepted = null
            audioEnabled = false
            link.retire(Stream.AUDIO)
            link.retire(Stream.VIDEO)
            feedback = PlaybackFeedback(configId, false)
        }
    }

    fun handoff(resuming: Boolean = false) {
        check(canResume && (!resuming || (canHold && !liveControls)))
        control.request("RECONFIGURE", obj("reason" to if (resuming) "resume" else "rotation"))
    }

    fun adapt() {
        check(canResume)
        control.request("RECONFIGURE", obj("reason" to "adapt"))
    }

    fun supports(spec: VideoSpec): Boolean {
        if (spec == accepted) return true
        if (spec.extended && display == null) return false
        if (display == null && spec.codec == "avc") return true
        if (!modern || display?.fits(spec) == false) return false
        val ok = control.request("CHECK_VIDEO", spec.body(), "SUPPORT").bool("supported")
        if (ok) accepted = spec
        return ok
    }

    fun start(video: VideoSpec, sound: Boolean, quality: Quality): Pair<MediaSink, MediaSink?> {
        check(!readyToResume) { "An ordinary start cannot clear a hold" }
        return configure(video, sound, quality, false)
    }

    fun resumeMedia(video: VideoSpec, sound: Boolean, quality: Quality): Pair<MediaSink, MediaSink?> {
        check(readyToResume)
        return configure(video, sound, quality, true)
    }

    private fun configure(video: VideoSpec, sound: Boolean, quality: Quality, resuming: Boolean): Pair<MediaSink, MediaSink?> {
        if (!supports(video)) throw UnsupportedCodec()
        if (resuming) configId = Math.addExact(configId, 1)
        control.request("CAPS", obj("senderCaps" to video.body()))
        val config = control.request("CONFIG", obj("configId" to configId, "video" to video.body(),
            "audio" to if (sound) audioSpec() else null, "quality" to when (quality) {
                Quality.AUTO -> "auto"
                Quality.SOURCE -> "source"
                else -> quality.label
            }), "READY")
        require(config.int("configId") == configId)
        val picture = bind(Stream.VIDEO, config.str("videoTicket"))
        val audio = if (sound) bind(Stream.AUDIO, config.str("audioTicket")) else null
        val ack = control.request(if (resuming) "RESUME" else "START", obj("configId" to configId))
        if (resuming) {
            require(ack.int("configId") == configId && ack.str("state") == "STARTING")
            feedback = PlaybackFeedback(configId, true)
            held = false
        }
        audioEnabled = sound
        return picture to audio
    }

    private fun bind(stream: Stream, token: String): MediaSink {
        val raw = dial()
        val media = Channel(link.own(peer.connect(raw, true), 6000), sid, epoch)
        link.track(stream, raw, media.socket)
        media.request("BIND", obj("configId" to configId, "stream" to stream.name, "ticket" to token), "BOUND")
        return MediaSink(media.output, stream, configId.toUInt())
    }

    /** Stop the old capture before disabling. An enabled track always starts with fresh AAC config. */
    fun changeAudio(enabled: Boolean): MediaSink? {
        check(liveControls && !held && audioEnabled != enabled && feedback?.presented == true)
        val ack = control.request("AUDIO", obj("configId" to configId, "enabled" to enabled))
        require(ack.int("configId") == configId && ack.bool("enabled") == enabled)
        audioEnabled = enabled
        if (enabled) return bind(Stream.AUDIO, ack.str("audioTicket"))
        link.retire(Stream.AUDIO)
        return null
    }

    /** All control requests are serialized by one session worker. */
    fun ping(): Boolean {
        val t = System.nanoTime() / 1000
        val reports = feedback
        reports?.beginPing()
        val response = control.request("PING", obj("originUs" to t), "PONG", reports?.let { it::accept })
        require(response.long("originUs") == t)
        val presented = response.bool("presented")
        require(reports == null || reports.presented == presented)
        return presented
    }

    /** Leave the session worker time to send STOP, then unblock it even if a peer is silent. */
    fun cancelPending() = link.closeAfter(1200)

    fun stop() {
        if (link.closed) return
        val timer = link.deadline(1)
        try { if (::control.isInitialized) control.request("STOP", obj("reason" to "user")) }
        catch (_: Exception) {} finally { close(); timer.cancel(false) }
    }

    override fun close() = link.close()
}

/** Opt in only when the player can silence, flush and replace a track without touching video. */
interface LiveReceiver : ReceiverEvents {
    fun changeAudio(source: MediaSource?): Boolean
}

interface ReceiverEvents {
    fun pin(value: String): Boolean
    fun authenticated()
    fun activeDisplay(): DisplayCaps? = null
    fun supportsVideo(spec: VideoSpec): Boolean = !spec.extended
    val acceptsHold: Boolean get() = false
    fun hold(hidden: Boolean): Boolean = false
    fun trusted(): Boolean = true
    fun recovering(rotation: Boolean) = Unit
    fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit)
    fun ended(interrupted: Boolean)
}

/** A dedicated accept thread admits only one session. No unauthenticated socket is used for media. */
private fun listener() = try { ServerSocket(CAST_PORT, 8) } catch (_: BindException) { ServerSocket(0, 8) }

class CastServer(
    private val identity: KeyStore.PrivateKeyEntry, private val events: ReceiverEvents,
    private val listen: ServerSocket = listener(),
    private val options: ServerOptions = ServerOptions(),
    private val allowed: (InetAddress) -> Boolean = { it is Inet4Address && it.isSiteLocalAddress },
) : Closeable {
    private val current = AtomicReference<Incoming?>()
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "FLP session") }
    private var nextAttempt = 0L
    val port: Int get() = listen.localPort

    fun listen() {
        try {
            while (!listen.isClosed) {
                val raw = listen.accept()
                if (!allowed(raw.inetAddress)) { raw.close(); continue }
                val active = current.get()
                if (active != null) {
                    if (!active.offer(raw)) reject(raw)
                    continue
                }
                // A rotation or network recovery belongs to the reserved session, not a new pairing.
                if (reserved.get() == null) {
                    val now = System.nanoTime()
                    if (now < nextAttempt) { reject(raw); continue }
                    nextAttempt = now + 1_000_000_000L
                }
                val session = try { Incoming(raw) } catch (_: SocketException) { continue }
                current.set(session)
                if (listen.isClosed) { current.compareAndSet(session, null); session.close(); break }
                worker.execute {
                    var interrupted = true
                    try {
                        session.run()
                        interrupted = false
                    } catch (_: Exception) {
                        // Never log a PIN, credentials, request contents or endpoint.
                    } finally {
                        try { session.finish(interrupted) } finally { current.compareAndSet(session, null) }
                    }
                }
            }
        } catch (cause: SocketException) {
            if (!listen.isClosed) throw cause
        } finally {
            close()
            worker.shutdownNow()
        }
    }

    private fun reject(raw: Socket) {
        try { raw.use { it.getOutputStream().write(0) } } catch (_: IOException) {}
    }

    private enum class Protection { LIVE, FROZEN, HIDDEN }

    private fun remembered(peer: SecurePeer) =
        options.trust?.list()?.any { it.fingerprint == peer.peerId } == true

    private inner class Reservation(
        val peer: SecurePeer, val sid: String, val epoch: Int, val ticket: String,
        val reconnect: Boolean, val requiresTrust: Boolean,
    ) {
        private var expiry: ScheduledFuture<*>? = null
        private var expires = 0L

        @Synchronized fun reserve() {
            expires = System.nanoTime() + 15_000_000_000L
            reserved.set(this)
            expiry = timer.schedule({ release(this) }, 15, TimeUnit.SECONDS)
        }

        @Synchronized fun take(): Boolean {
            if (!reserved.compareAndSet(this, null)) return false
            expiry?.cancel(false)
            expiry = null
            return true
        }

        var lastConfig = epoch
        var protection = Protection.LIVE
        fun valid() = System.nanoTime() < expires && (!requiresTrust || remembered(peer))
    }

    private val reserved = AtomicReference<Reservation?>()
    private fun release(r: Reservation?) {
        if (r?.take() == true) events.ended(true)
    }

    fun disconnect() {
        val target = current.get()
        target?.cancelled = true
        release(reserved.get())
        if (target != null) timer.execute { target.close() }
    }
    fun mediaLost() {
        val target = current.get() ?: return
        if (target.streaming) timer.execute { target.close() }
    }
    override fun close() {
        listen.close()
        disconnect()
    }

    private inner class Incoming(private val first: Socket) : Closeable {
        val link = Link()
        val waiting = AtomicBoolean()
        val sockets = ArrayBlockingQueue<Socket>(1)
        @Volatile var cancelled = false
        @Volatile var streaming = false
        var announced = false
        private lateinit var peer: SecurePeer
        private var presented = AtomicBoolean()
        private var configId = 1
        private var next: Reservation? = null
        private var epoch = 1
        private var rotate = false
        private var protection = Protection.LIVE

        init { link.own(first) }

        fun finish(interrupted: Boolean) {
            close()
            if (!announced) return
            val r = next
            if (r != null && streaming && (rotate || (interrupted && r.reconnect)) &&
                !cancelled && !listen.isClosed) {
                r.lastConfig = configId
                r.protection = protection
                r.reserve()
                current.compareAndSet(this, null)
                events.recovering(rotate)
                if (cancelled || listen.isClosed) release(r)
            } else events.ended(interrupted && !cancelled)
        }

        fun offer(raw: Socket): Boolean {
            if (link.closed || raw.inetAddress != first.inetAddress || !waiting.compareAndSet(true, false)) return false
            return try { sockets.offer(link.own(raw)) } catch (_: IOException) { false }
        }

        private fun accept(stream: Stream? = null): Socket {
            val until = System.nanoTime() + 6_000_000_000L
            while (!link.closed && System.nanoTime() < until) {
                val raw = sockets.poll(150, TimeUnit.MILLISECONDS) ?: continue
                val tls = link.own(peer.connect(raw, false), 6000)
                if (stream != null) link.track(stream, raw, tls)
                return tls
            }
            throw SocketTimeoutException()
        }

        private fun bootstrap(pending: Reservation?): Socket {
            val input = DataInputStream(first.getInputStream())
            val magic = input.readInt()
            val output = first.getOutputStream()
            if (pending != null && magic != RECOVER) {
                output.write(0)
                throw Busy()
            }
            if (magic == KNOWN || magic == RECOVER) {
                if (magic == KNOWN) {
                    val key = ByteArray(32).also(input::readFully).hex()
                    val device = options.trust?.list()?.firstOrNull { it.fingerprint == key }
                    if (device == null) { output.write(NONCE_EXPIRED); throw IdentityChanged() }
                    peer = SecurePeer(identity, device.key())
                } else {
                    if (pending == null || !pending.valid()) {
                        release(pending)
                        output.write(NONCE_EXPIRED)
                        throw SessionGone()
                    }
                    peer = pending.peer.fresh(identity)
                }
                output.write(1)
                return link.own(peer.connect(first, false), 6000)
            }
            require(magic == MAGIC)
            first.use { raw ->
                val pin = random.nextInt(1_000_000).toString().padStart(6, '0')
                if (!events.pin(pin)) { output.write(0); throw Busy() }
                announced = true
                val expires = link.deadline(PAIR_SECONDS)
                val nonce = secret(16)
                try {
                    raw.soTimeout = 60_000
                    output.write(1)
                    output.write(nonce)
                    peer = pair(raw, identity, false, nonce, pin.toCharArray())
                    waiting.set(true)
                    output.write(1)
                } finally { expires.cancel(false) }
            }
            return accept()
        }

        fun run() {
            val reservedPeer = reserved.get()
            val control = Channel(bootstrap(reservedPeer), serverControl = true)
            val hello = control.receive()
            val version = hello.getAsJsonObject("body")
            val minor = minOf(version.int("minor"), FLP_MINOR)
            val enhanced = minor == 1 && version.flag("controlEvents")
            val live = if (enhanced && version.flag("liveControls") && events.acceptsHold)
                events as? LiveReceiver else null
            if (!enhanced) control.disableHistory()
            fun fail(code: ControlError): Nothing {
                next = null // A rejected request ends the epoch without creating a new reservation.
                if (enhanced) control.send("ERROR", obj("code" to code.name, "retryable" to false), true)
                throw IOException("Rejected control request")
            }
            if (version.int("major") != FLP_MAJOR || minor < 0) fail(ControlError.VERSION)
            val videoModes = minor == 1 && version.flag("videoModes")
            val sid: String
            val reconnect: Boolean
            val requiresTrust: Boolean
            var remember = false
            if (reservedPeer != null) {
                // Trust may have been revoked while mutual TLS was in progress.
                if (!reservedPeer.valid()) {
                    release(reservedPeer)
                    fail(ControlError.EXPIRED)
                }
                require(hello.str("type") == "RECONNECT" && minor == 1 &&
                    version.str("sid") == reservedPeer.sid && version.int("epoch") == reservedPeer.epoch &&
                    version.str("resumeTicket") == reservedPeer.ticket && reservedPeer.peer.peerId == peer.peerId)
                epoch = Math.addExact(reservedPeer.epoch, 1)
                sid = reservedPeer.sid
                reconnect = reservedPeer.reconnect
                requiresTrust = reservedPeer.requiresTrust
                protection = reservedPeer.protection
                require(reservedPeer.take())
                announced = true
            } else {
                require(hello.str("type") == "HELLO")
                val known = !announced
                if (known) {
                    require(events.trusted())
                    announced = true
                    if (!remembered(peer)) fail(ControlError.REVOKED)
                }
                sid = secret(16).hex()
                reconnect = minor == 1 && version.flag("reconnect")
                remember = minor == 1 && version.flag("remember") && options.trust != null
                // Only a fresh PIN pairing may create trust. Returning clients cannot re-add a removed key.
                requiresTrust = known || remember
                if (remember && !known) options.trust?.save(Device(peer.peerId, version.str("name")))
            }
            control.sid = sid
            control.epoch = epoch
            configId = if (live != null && reservedPeer != null) Math.addExact(reservedPeer.lastConfig, 1) else epoch
            val output = if (videoModes) events.activeDisplay() else null
            fun permitted(v: VideoSpec): Boolean {
                if (output == null && v.extended) return false
                if (output != null && (!output.fits(v) || !events.supportsVideo(v))) return false
                return v.codec == "avc" || (minor == 1 && options.hevc(v))
            }
            var checked: VideoSpec? = null
            val welcome = obj("major" to FLP_MAJOR, "minor" to minor, "sid" to sid, "epoch" to epoch,
                "receiverCaps" to obj("avc" to true, "aac" to true))
            if (minor == 1) {
                if (enhanced) welcome.getAsJsonObject("receiverCaps").addProperty("controlEvents", true)
                if (live != null) {
                    welcome.getAsJsonObject("receiverCaps").addProperty("liveControls", true)
                    welcome.addProperty("state", protection.name)
                    welcome.addProperty("configId", configId)
                }
                if (output != null) welcome.getAsJsonObject("receiverCaps").add("display",
                    obj("width" to output.width, "height" to output.height, "hz" to output.hz, "hardware" to output.hardware))
                if (events.acceptsHold) welcome.getAsJsonObject("receiverCaps").addProperty("hold", true)
                val token = Ticket(Stream.VIDEO).value
                next = Reservation(peer, sid, epoch, token, reconnect, requiresTrust)
                welcome.addProperty("resumeTicket", token)
                welcome.addProperty("remembered", remember)
                welcome.addProperty("name", options.name())
                welcome.addProperty("id", options.id)
            }
            control.send("WELCOME", welcome, true)
            events.authenticated()
            var spec: VideoSpec? = null
            var active = false
            var audioEnabled = false
            var reporter: PlaybackReporter? = null
            val timeout = link.deadline(60)
            try {
                // STOP and handoff return explicitly. A media failure between reads is still an interruption.
                while (true) {
                    if (link.closed) throw SocketException("Session closed")
                    val message = control.receive()
                    val body = message.getAsJsonObject("body")
                    when (message.str("type")) {
                        "PING" -> {
                            val origin = body.long("originUs")
                            val shown = presented.get()
                            if (live != null && active && shown) protection = Protection.LIVE
                            reporter?.beforePong(control, shown)
                            control.send("PONG", obj("originUs" to origin, "presented" to shown), true)
                        }
                        "CHECK_VIDEO" -> {
                            if (active || minor != 1) fail(ControlError.BAD_STATE)
                            val proposed = parseVideo(body)
                            val supported = permitted(proposed)
                            if (supported) checked = proposed
                            control.send("SUPPORT", obj("supported" to supported), true)
                        }
                        "CAPS" -> {
                            if (active || spec != null) fail(ControlError.BAD_STATE)
                            spec = parseVideo(body.getAsJsonObject("senderCaps"))
                            control.send("ACK", reply = true)
                        }
                        "CONFIG" -> {
                            val resuming = live != null && protection != Protection.LIVE
                            val requestedId = if (resuming) Math.addExact(configId, 1) else configId
                            if (active || spec == null || body.int("configId") != requestedId) fail(ControlError.BAD_STATE)
                            configId = requestedId
                            val video = parseVideo(body.getAsJsonObject("video"))
                            if (video != spec) fail(ControlError.BAD_FRAME)
                            if ((video.extended || video.codec == "hevc") && video != checked) fail(ControlError.UNSUPPORTED)
                            if (!permitted(video)) fail(ControlError.CODEC)
                            val sound = !body.get("audio").isJsonNull
                            if (sound && body.get("audio") != audioSpec()) fail(ControlError.UNSUPPORTED)
                            val picture = Ticket(Stream.VIDEO)
                            val audio = if (sound) Ticket(Stream.AUDIO) else null
                            waiting.set(true)
                            control.send("READY", obj("configId" to configId, "videoTicket" to picture.value,
                                "audioTicket" to audio?.value), true)
                            val v = bind(sid, Stream.VIDEO, picture, sound)
                            val a = audio?.let { bind(sid, Stream.AUDIO, it, false) }
                            val start = control.receive()
                            val expected = if (resuming) "RESUME" else "START"
                            if (start.str("type") != expected || start.getAsJsonObject("body").int("configId") != configId)
                                fail(ControlError.BAD_STATE)
                            if (resuming || protection == Protection.LIVE) {
                                // Never let a late callback from a retired decoder confirm this generation.
                                val firstFrame = AtomicBoolean()
                                presented = firstFrame
                                if (enhanced) reporter = PlaybackReporter(configId, events as? PlaybackMonitor,
                                    requestKeyframes = live != null)
                                events.stream(video, v, a) { firstFrame.set(true) }
                            } else {
                                require(events.acceptsHold && events.hold(protection == Protection.HIDDEN))
                            }
                            active = true
                            audioEnabled = sound
                            streaming = true
                            timeout.cancel(false)
                            val ack = if (resuming) obj("state" to "STARTING", "configId" to configId) else obj()
                            control.send("ACK", ack, true)
                        }
                        "FREEZE", "HIDE" -> {
                            val controlOnly = live != null && (streaming || reservedPeer != null) && spec == null
                            if ((!active && !controlOnly) || minor != 1 || !events.acceptsHold) fail(ControlError.BAD_STATE)
                            val hidden = message.str("type") == "HIDE"
                            if (!hidden && protection == Protection.HIDDEN) fail(ControlError.BAD_STATE)
                            protection = if (hidden) Protection.HIDDEN else Protection.FROZEN
                            if (!events.hold(hidden)) fail(ControlError.BAD_STATE)
                            if (live != null) {
                                streaming = true
                                timeout.cancel(false)
                                active = false
                                spec = null
                                checked = null
                                presented = AtomicBoolean()
                                reporter = null
                                audioEnabled = false
                                link.retire(Stream.AUDIO)
                                link.retire(Stream.VIDEO)
                            }
                            val ack = if (enhanced) obj("state" to protection.name, "configId" to configId) else obj()
                            control.send("ACK", ack, true)
                        }
                        "AUDIO" -> {
                            if (live == null || !active || !presented.get() || protection != Protection.LIVE ||
                                body.int("configId") != configId) fail(ControlError.BAD_STATE)
                            val enabled = body.bool("enabled")
                            if (enabled == audioEnabled) fail(ControlError.BAD_STATE)
                            val ack = obj("configId" to configId, "enabled" to enabled)
                            if (enabled) {
                                val audio = Ticket(Stream.AUDIO)
                                ack.addProperty("audioTicket", audio.value)
                                waiting.set(true)
                                control.send("ACK", ack, true)
                                bind(sid, Stream.AUDIO, audio, false, live::changeAudio)
                            } else {
                                if (!live.changeAudio(null)) fail(ControlError.BAD_STATE)
                                link.retire(Stream.AUDIO)
                                control.send("ACK", ack, true)
                            }
                            audioEnabled = enabled
                        }
                        "RECONFIGURE" -> {
                            if (!active || minor != 1) fail(ControlError.BAD_STATE)
                            if (live != null && body.has("reason") && body.str("reason") == "resume")
                                fail(ControlError.BAD_STATE)
                            rotate = true
                            control.send("ACK", reply = true)
                            if (body.has("reason") && body.str("reason") == "resume") protection = Protection.LIVE
                            return
                        }
                        "STOP" -> { cancelled = true; control.send("ACK", reply = true); return }
                        else -> fail(ControlError.UNSUPPORTED)
                    }
                }
            } finally { timeout.cancel(false) }
        }

        private fun bind(sid: String, stream: Stream, ticket: Ticket, another: Boolean,
                         attach: ((MediaSource) -> Boolean)? = null): MediaSource {
            val channel = Channel(accept(stream), sid, epoch)
            val message = channel.receive()
            val body = message.getAsJsonObject("body")
            require(message.str("type") == "BIND" && body.int("configId") == configId)
            ticket.claim(body.str("ticket"), body.str("stream"))
            val source = MediaSource(channel.input, stream, configId.toUInt())
            // An AUDIO enable ACK only grants a ticket. BOUND commits the switch after the
            // receiver attaches the reader. Report failure on this request, never on a later ping.
            if (attach != null && !attach(source)) {
                next = null
                channel.send("ERROR", obj("code" to ControlError.BAD_STATE.name, "retryable" to false), true)
                throw IOException("Audio track was declined")
            }
            if (another) waiting.set(true)
            channel.socket.soTimeout = 0 // control heartbeat owns idle detection for a static slide
            channel.send("BOUND", reply = true)
            return source
        }

        override fun close() = link.close()
    }
}
