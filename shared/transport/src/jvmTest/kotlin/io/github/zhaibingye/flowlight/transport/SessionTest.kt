package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.*
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.*
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.security.*
import java.math.BigInteger
import java.util.Date
import java.util.concurrent.*
import kotlin.concurrent.thread
import kotlin.test.*

class SessionTest {
    private val local = InetAddress.getLoopbackAddress()

    @Test fun resumeDeadlineClosesAStalledHandshake() {
        val key = identity()
        ServerSocket(0, 1, local).use { server ->
            val previous = CastClient(local, server.localPort)
            CastClient(local, server.localPort).use { candidate ->
                val start = System.nanoTime()
                assertFailsWith<IOException> { candidate.resume(key, previous, 250) }
                assertTrue(candidate.link.closed)
                assertTrue(System.nanoTime() - start < 3_000_000_000L)
            }
            previous.close()
        }
    }

    private fun identity(): KeyStore.PrivateKeyEntry {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val subject = X500Name("CN=FlowLightTest")
        val now = System.currentTimeMillis()
        val cert = JcaX509v3CertificateBuilder(subject, BigInteger.ONE, Date(now - 1000),
            Date(now + 120000), subject, key.public)
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(key.private))
        return KeyStore.PrivateKeyEntry(key.private, arrayOf(JcaX509CertificateConverter().getCertificate(cert)))
    }

    private open class Events : ReceiverEvents, PlaybackMonitor {
        var counters: PlaybackCounters? = null
        override fun playbackCounters() = counters
        var output: DisplayCaps? = null
        override fun activeDisplay() = output
        override fun supportsVideo(spec: VideoSpec) = spec.fps <= 60 || spec.height <= 1080
        var onTrusted: () -> Boolean = { true }
        override fun trusted() = onTrusted()
        var enableHold = false
        val holds = LinkedBlockingQueue<Boolean>()
        override val acceptsHold get() = enableHold
        override fun hold(hidden: Boolean) = holds.offer(hidden)
        val code = CompletableFuture<String>()
        val ended = CompletableFuture<Boolean>()
        val firstFrame = CompletableFuture<() -> Unit>()
        val streams = java.util.concurrent.atomic.AtomicInteger()
        val inputs = CompletableFuture<Pair<MediaSource, MediaSource?>>()
        override fun pin(value: String) = code.complete(value)
        override fun authenticated() = Unit
        override fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit) {
            streams.incrementAndGet()
            inputs.complete(video to audio)
            firstFrame.complete(presented)
        }
        override fun ended(interrupted: Boolean) { ended.complete(interrupted) }
    }

    private fun exercise(reconnect: Boolean = false, options: ServerOptions = ServerOptions(),
                         events: Events = Events(), test: (CastClient, Events, Int) -> Unit) {
        val server = CastServer(identity(), events, ServerSocket(0, 4, local), options) { it == local }
        val loop = thread { server.listen() }
        try {
            CastClient(local, server.port, ClientOptions(reconnect = reconnect)).use { test(it, events, server.port) }
        } finally {
            server.close()
            loop.join(3000)
            assertFalse(loop.isAlive)
        }
    }

    private class MemoryTrust : Trust {
        private val items = ConcurrentHashMap<String, Device>()
        override fun list() = items.values.toList()
        override fun save(device: Device) { items[device.fingerprint] = device }
        override fun remove(key: String) { items.remove(key) }
    }

    @Test fun discoveryAndQrAcceptOnlyLocalEndpoints() {
        val nonce = discoveryId()
        val item = Offer(Endpoint("192.168.1.2", 56789, discoveryId()), "教室 1", true)
        val request = DiscoveryWire.query(nonce)
        val reply = DiscoveryWire.answer(request, request.size, item)
        val packet = DatagramPacket(reply, reply.size, localAddress(item.endpoint.host), DISCOVERY_PORT)
        assertEquals(item, DiscoveryWire.offer(packet, nonce))
        assertFails { DiscoveryWire.offer(packet, discoveryId()) }
        assertFails { DiscoveryWire.answer(request, 513, item) }
        assertEquals(item.endpoint, Endpoint.scan(item.endpoint.qr()))
        val qr = item.endpoint.qr()
        listOf(qr + "&port=1", qr + "#x", qr.replace("192.168.1.2", "8.8.8.8"),
            qr.replace("v=1", "v=2"), qr.replace("56789", "65536"), "https://example.org",
            qr.replace("192.168.1.2", "127.0.0.1")).forEach { assertFails { Endpoint.scan(it) } }
        assertEquals(56789, Endpoint.manual("192.168.1.3:56789").port)
        listOf("10.0.0.1:", "10.0.0.1:0", "10.0.0.1:80000", "192.168.1.1:0008").forEach {
            assertFails { Endpoint.manual(it) }
        }
    }

    private fun pairedControl(events: Events, port: Int, test: (Channel) -> Unit) {
        val sender = identity()
        val peer = Socket(local, port).use { socket ->
            socket.soTimeout = 5000
            DataOutputStream(socket.getOutputStream()).writeInt(MAGIC)
            val input = DataInputStream(socket.getInputStream())
            assertEquals(1, input.readUnsignedByte())
            val nonce = ByteArray(16).also(input::readFully)
            val paired = pair(socket, sender, true, nonce, events.code.get(2, TimeUnit.SECONDS).toCharArray())
            assertEquals(1, input.readUnsignedByte())
            paired
        }
        Socket(local, port).use { socket ->
            peer.connect(socket, true).use { test(Channel(it)) }
        }
    }

    @Test fun minorZeroSenderGetsNoTrustOrResumeExtensions() = exercise { _, events, port ->
        pairedControl(events, port) { channel ->
            val welcome = channel.request("HELLO", obj("major" to 1, "minor" to 0,
                "name" to "Android", "remember" to false), "WELCOME")
            assertEquals(0, welcome.int("minor"))
            assertFalse(welcome.has("resumeTicket") || welcome.has("remembered"))
            channel.sid = welcome.str("sid")
            channel.request("STOP", obj("reason" to "user"))
        }
        assertFalse(events.ended.get(2, TimeUnit.SECONDS))
    }

    @Test fun malformedConsentNeverPersistsTrust() {
        val trust = MemoryTrust()
        exercise(options = ServerOptions(trust = trust)) { _, events, port ->
            pairedControl(events, port) { channel ->
                assertFailsWith<IOException> {
                    channel.request("HELLO", obj("major" to 1, "minor" to 1, "remember" to "true",
                        "name" to "Synthetic"), "WELCOME")
                }
            }
            assertTrue(events.ended.get(2, TimeUnit.SECONDS))
            assertTrue(trust.list().isEmpty())
        }
    }

    @Test fun hevcRequiresExactApprovalEvenAtOrdinaryResolutions() {
        for (previous in listOf(null, 1280, 640)) {
            exercise(options = ServerOptions(hevc = { true })) { _, events, port ->
                pairedControl(events, port) { channel ->
                    val welcome = channel.request("HELLO", obj("major" to 1, "minor" to 1,
                        "name" to "Synthetic", "futureOption" to true), "WELCOME")
                    channel.sid = welcome.str("sid")
                    fun proposal(width: Int) = obj("codec" to "hevc", "width" to width, "height" to 480,
                        "fpsNum" to 30, "fpsDen" to 1, "rotation" to 0, "bitrateBps" to 1000000)
                    if (previous != null) {
                        assertTrue(channel.request("CHECK_VIDEO", proposal(previous), "SUPPORT").bool("supported"))
                    }
                    channel.request("CAPS", obj("senderCaps" to proposal(640)))
                    val config = obj("video" to proposal(640), "audio" to null, "quality" to "auto", "configId" to 1)
                    if (previous == 640) {
                        assertTrue(channel.request("CONFIG", config, "READY").has("videoTicket"))
                    } else {
                        assertFailsWith<IOException> { channel.request("CONFIG", config, "READY") }
                        assertTrue(events.ended.get(2, TimeUnit.SECONDS))
                    }
                    assertEquals(0, events.streams.get())
                }
            }
        }
    }

    @Test fun requireTypedFlagsAndHeartbeatValues() {
        assertFalse(obj().flag("missing"))
        assertTrue(obj("hold" to true).flag("hold"))
        for (value in listOf("true", "false", 1, null)) {
            assertFails { obj("hold" to value).flag("hold") }
        }
        assertFails { obj("originUs" to "1234").long("originUs") }
        assertEquals(1234L, obj("originUs" to 1234L).long("originUs"))
    }

    @Test fun repliesAndRequestsAreNotInterchangeable() {
        fun channel(vararg frames: com.google.gson.JsonObject): Channel {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                for (frame in frames) {
                    val data = frame.toString().encodeToByteArray()
                    output.writeInt(data.size)
                    output.write(data)
                }
            }
            return Channel(object : Socket() {
                override fun getInputStream() = bytes.toByteArray().inputStream()
                override fun getOutputStream() = ByteArrayOutputStream()
            })
        }
        val first = obj("type" to "PING", "body" to obj(), "id" to 1)
        val replay = channel(first, first)
        replay.receive()
        assertFails { replay.receive() }
        assertFails { channel(first.apply { addProperty("replyTo", 1) }).receive() }
        val session = "a".repeat(32)
        fun reply(sid: String, epoch: Int, request: Int = 1) = channel(
            obj("type" to "WELCOME", "id" to 1, "replyTo" to request, "sid" to sid,
                "epoch" to epoch, "body" to obj("sid" to session, "epoch" to 1))
        ).request("HELLO", expect = "WELCOME")
        assertEquals(session, reply(session, 1).str("sid"))
        assertFails { reply("b".repeat(32), 1) }
        assertFails { reply(session, 2) }
        assertFails { reply(session, 1, 2) }
    }

    @Test fun handshakeNegotiatesFeedbackAndRejectsOutOfOrderCommands() = exercise { _, events, port ->
        pairedControl(events, port) { channel ->
            val hello = obj("major" to 1, "minor" to 1, "controlEvents" to true)
            val welcome = channel.request("HELLO", hello, "WELCOME")
            assertTrue(welcome.getAsJsonObject("receiverCaps").bool("controlEvents"))
            channel.sid = welcome.str("sid")
            // An identical HELLO has no sid. Only its original response can be returned.
            val bytes = obj("id" to 1, "type" to "HELLO", "body" to hello).toString().encodeToByteArray()
            channel.output.run { writeInt(bytes.size); write(bytes); flush() }
            val replay = channel.receive(1)
            assertTrue(replay.getAsJsonObject("body") == welcome)
            val rejection = assertFailsWith<RemoteError> { channel.request("HIDE") }
            assertEquals(ControlError.BAD_STATE, rejection.code)
            assertFalse(rejection.retryable)
        }
        assertTrue(events.ended.get(2, TimeUnit.SECONDS))
        assertEquals(0, events.streams.get())
    }

    @Test fun firstFrameAndRealCountersCrossTheEncryptedControlChannel() = exercise { client, events, _ ->
        client.authenticate(identity()) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        client.start(VideoSpec(640, 480, 30, 1000000), false, Quality.AUTO)
        assertFalse(client.ping())
        events.counters = PlaybackCounters(29, 2, 456L)
        events.firstFrame.get(2, TimeUnit.SECONDS).invoke()
        assertTrue(client.ping())
        assertEquals(456L, client.firstPresentedUs)
        Thread.sleep(1050)
        assertTrue(client.ping())
        assertEquals(2L, client.playbackStats?.lateDrops)
        assertEquals(29L, client.playbackStats?.rendered)
        client.stop()
    }

    @Test fun optionalHoldRequiresCapabilityAndAcknowledgment() = exercise { client, events, _ ->
        events.enableHold = true
        client.authenticate(identity()) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        assertTrue(client.canHold)
        assertFalse(client.liveControls)
        client.start(VideoSpec(640, 480, 30, 1000000), false, Quality.AUTO)
        client.hold(false)
        client.hold(true)
        assertEquals(listOf(false, true), events.holds.toList())
        client.stop()
    }

    private class LiveEvents : Events(), LiveReceiver {
        init { enableHold = true }
        val pictures = LinkedBlockingQueue<Pair<MediaSource, () -> Unit>>()
        val tracks = LinkedBlockingQueue<MediaSource>()
        var refuseAudio = false
        var disabled = 0
        override fun changeAudio(source: MediaSource?): Boolean {
            if (refuseAudio) return false
            if (source == null) disabled++ else tracks.add(source)
            return true
        }
        override fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit) {
            super.stream(spec, video, audio, presented)
            pictures.add(video to presented)
            audio?.let(tracks::add)
        }
    }

    private fun transfer(sink: MediaSink, source: MediaSource, flags: Int): MediaHeader {
        sink.send(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)), 0, flags)
        return source.read(ByteBuffer.allocate(4))
    }

    @Test fun soundSwitchOnlyReplacesAudioAndRestartsItsSequence() = exercise(events = LiveEvents()) { client, base, _ ->
        val events = base as LiveEvents
        client.authenticate(identity()) { events.code.get(3, TimeUnit.SECONDS).toCharArray() }
        assertTrue(client.liveControls)
        val (picture, _) = client.start(VideoSpec(640, 480, 30, 1_000_000), false, Quality.AUTO)
        val (video, show) = events.pictures.remove()
        assertFailsWith<IllegalStateException> { client.changeAudio(true) }
        transfer(picture, video, MediaHeader.CONFIG)
        transfer(picture, video, MediaHeader.KEYFRAME)
        show()
        assertTrue(client.ping())
        repeat(4) { index ->
            val audio = checkNotNull(client.changeAudio(true))
            val source = checkNotNull(events.tracks.poll(2, TimeUnit.SECONDS))
            assertEquals(0u, transfer(audio, source, MediaHeader.CONFIG).sequence)
            assertEquals(1u, transfer(audio, source, 0).sequence)
            assertNull(client.changeAudio(false))
            assertFailsWith<IOException> { source.read(ByteBuffer.allocate(4)) }
            assertTrue(client.ping())
            assertEquals((index + 2).toUInt(), transfer(picture, video, 0).sequence)
        }
        assertEquals(1, events.streams.get())
        assertEquals(4, events.disabled)
        client.stop()
    }

    @Test fun declinedAudioBindingCannotLookLikeASuccessfulUnmute() = exercise(events = LiveEvents()) { client, base, _ ->
        val events = base as LiveEvents
        events.refuseAudio = true
        client.authenticate(identity()) { events.code.get(3, TimeUnit.SECONDS).toCharArray() }
        client.start(VideoSpec(640, 480, 30, 1_000_000), false, Quality.AUTO)
        events.firstFrame.get(2, TimeUnit.SECONDS).invoke()
        assertTrue(client.ping())
        val error = assertFailsWith<RemoteError> { client.changeAudio(true) }
        assertEquals(ControlError.BAD_STATE, error.code)
        assertTrue(events.tracks.isEmpty())
        assertTrue(events.ended.get(3, TimeUnit.SECONDS))
    }

    @Test fun resumeReplacesTracksButKeepsControlEvenWithAutoReconnectOff() =
        exercise(events = LiveEvents()) { client, base, _ ->
            val events = base as LiveEvents
            client.authenticate(identity()) { events.code.get(3, TimeUnit.SECONDS).toCharArray() }
            val spec = VideoSpec(640, 480, 30, 1_000_000)
            client.start(spec, true, Quality.AUTO)
            val (old, stale) = events.pictures.remove()
            client.hold(false)
            client.hold(true)
            stale()
            assertFalse(client.ping())
            assertFailsWith<IOException> { old.read(ByteBuffer.allocate(4)) }
            assertFailsWith<IllegalStateException> { client.changeAudio(true) }
            assertFailsWith<IllegalStateException> { client.handoff(true) }
            repeat(2) { i ->
                if (i > 0) client.hold(true)
                assertFailsWith<IllegalStateException> { client.start(spec, false, Quality.AUTO) }
                val (video, _) = client.resumeMedia(spec.copy(height = 360), false, Quality.AUTO)
                val (source, show) = events.pictures.remove()
                stale()
                assertFalse(client.ping())
                assertEquals(2u + i.toUInt(), transfer(video, source, MediaHeader.CONFIG).configId)
                transfer(video, source, MediaHeader.KEYFRAME)
                show()
                assertTrue(client.ping())
            }
            client.stop()
            assertFalse(events.ended.get(3, TimeUnit.SECONDS))
        }

    @Test fun hiddenReconnectHasNoMediaUntilUserResumes() = exercise(true, events = LiveEvents()) { first, base, port ->
        val events = base as LiveEvents
        val key = identity()
        first.authenticate(key) { events.code.get(3, TimeUnit.SECONDS).toCharArray() }
        val spec = VideoSpec(640, 480, 30, 1_000_000)
        first.start(spec, false, Quality.AUTO)
        events.pictures.remove()
        first.hold(true)
        first.close()
        Thread.sleep(1100)
        CastClient(local, port).use { client ->
            client.resume(key, first)
            assertTrue(client.liveControls)
            client.hold(true)
            assertFalse(client.ping())
            assertTrue(events.pictures.isEmpty())
            assertFailsWith<IllegalStateException> { client.start(spec, false, Quality.AUTO) }
            val (video, _) = client.resumeMedia(spec, false, Quality.AUTO)
            val (source, _) = events.pictures.remove()
            assertEquals(3u, transfer(video, source, MediaHeader.CONFIG).configId)
            Thread.sleep(1050)
            assertFalse(client.ping())
            assertTrue(client.keyframeRequested)
            assertFalse(client.ping())
            assertFalse(client.keyframeRequested)
            client.stop()
        }
    }

    @Test fun disconnectDuringTheReconnectWindowReleasesTheReservationOnce() {
        val recovering = CompletableFuture<Unit>()
        val ends = java.util.concurrent.atomic.AtomicInteger()
        val events = object : Events() {
            override fun recovering(rotation: Boolean) { recovering.complete(Unit) }
            override fun ended(interrupted: Boolean) {
                ends.incrementAndGet()
                super.ended(interrupted)
            }
        }
        val server = CastServer(identity(), events, ServerSocket(0, 4, local)) { it == local }
        val listener = thread { server.listen() }
        try {
            val baseline = pendingDeadlines
            CastClient(local, server.port, ClientOptions(reconnect = true)).use { client ->
                client.authenticate(identity()) { events.code.get(3, TimeUnit.SECONDS).toCharArray() }
                client.start(VideoSpec(640, 480, 30, 1_000_000), false, Quality.AUTO)
            }
            recovering.get(3, TimeUnit.SECONDS)
            repeat(3) { server.disconnect() }
            assertTrue(events.ended.get(2, TimeUnit.SECONDS))
            val until = System.nanoTime() + 1_000_000_000L
            while (pendingDeadlines > baseline && System.nanoTime() < until) Thread.sleep(10)
            assertTrue(pendingDeadlines <= baseline)
        } finally {
            server.close()
            listener.join(3000)
        }
        assertFalse(listener.isAlive)
        assertEquals(1, ends.get())
    }

    @Test fun resumedSessionRetiresTheOldReservationTimer() = exercise(true) { client, events, port ->
        val sender = identity()
        val video = VideoSpec(640, 480, 30, 1_000_000)
        client.authenticate(sender) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        client.start(video, false, Quality.AUTO)
        val baseline = pendingDeadlines
        client.close()
        Thread.sleep(1100)
        CastClient(local, port).use { next ->
            next.resume(sender, client)
            next.start(video, false, Quality.AUTO)
            assertTrue(pendingDeadlines <= baseline, "A consumed reservation should not retain the prior session")
            next.stop()
        }
        assertFalse(events.ended.get(3, TimeUnit.SECONDS))
    }

    @Test fun protectedReconnectBindsNoPlayerUntilExplicitResume() = exercise(true) { first, events, port ->
        events.enableHold = true
        val sender = identity()
        val video = VideoSpec(640, 480, 30, 1_000_000)
        first.authenticate(sender) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        first.start(video, true, Quality.AUTO)
        first.hold(false)
        assertFalse(events.holds.remove())
        fun recover(previous: CastClient): CastClient {
            previous.close()
            Thread.sleep(1100)
            val next = CastClient(local, port)
            next.resume(sender, previous)
            next.start(video, true, Quality.AUTO)
            return next
        }
        // Abrupt link loss while frozen. Even a peer that binds audio cannot start playback.
        val frozen = recover(first)
        assertFalse(events.holds.remove())
        assertEquals(1, events.streams.get())
        assertFalse(frozen.ping())
        frozen.hold(true)
        assertTrue(events.holds.remove())
        val hidden = recover(frozen)
        assertTrue(events.holds.remove())
        assertEquals(1, events.streams.get())
        hidden.adapt()
        val changed = recover(hidden)
        assertTrue(events.holds.remove())
        assertEquals(1, events.streams.get())
        changed.handoff(resuming = true)
        recover(changed).use { resumed ->
            assertEquals(2, events.streams.get())
            resumed.stop()
        }
        assertFalse(events.ended.get(3, TimeUnit.SECONDS))
    }

    @Test fun unsupportedHoldIsNeverSentToOlderReceivers() = exercise { client, events, _ ->
        client.authenticate(identity()) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        assertFalse(client.canHold)
        assertFailsWith<IllegalStateException> { client.hold(true) }
        assertFalse(client.ping())
        client.stop()
    }

    @Test fun adaptationUsesFreshEpochEvenWithReconnectDisabled() = exercise { client, events, port ->
        val sender = identity()
        client.authenticate(sender) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        client.start(VideoSpec(1280, 720, 30, 3000000), false, Quality.AUTO)
        assertTrue(client.canResume)
        client.adapt()
        client.close()
        Thread.sleep(1100)
        CastClient(local, port).use { adjusted ->
            adjusted.resume(sender, client)
            adjusted.start(VideoSpec(852, 480, 24, 900000), false, Quality.AUTO)
            assertFalse(adjusted.ping())
            adjusted.stop()
        }
        assertFalse(events.ended.get(3, TimeUnit.SECONDS))
    }

    @Test fun highModesRequireExactReceiverApproval() = exercise { client, events, _ ->
        events.output = DisplayCaps(3840, 2160, 120, true)
        client.authenticate(identity()) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        val uhd = VideoSpec(3840, 2160, 60, 50_000_000)
        val unsupported = uhd.copy(fps = 120)
        assertEquals(events.output, client.display)
        assertTrue(client.supports(uhd))
        assertTrue(client.supports(VideoSpec(1920, 1080, 120, 24000000)))
        assertFalse(client.supports(unsupported))
        assertFailsWith<UnsupportedCodec> { client.start(unsupported, false, Quality.SOURCE) }
        client.start(uhd, false, Quality.SOURCE)
        client.stop()
    }

    @Test fun missingDisplayKeepsLegacyEnvelope() = exercise { client, events, _ ->
        client.authenticate(identity()) { events.code.get(4, TimeUnit.SECONDS).toCharArray() }
        assertNull(client.display)
        assertFalse(client.supports(VideoSpec(3840, 2160, 30, 16000000)))
        assertFalse(client.supports(VideoSpec(1280, 720, 60, 4000000)))
        client.start(VideoSpec(1280, 720, 30, 3000000), false, Quality.AUTO)
        client.stop()
    }

    @Test fun mediaCannotCrossEpochs() {
        val data = ByteArrayOutputStream()
        val sink = MediaSink(DataOutputStream(data), Stream.VIDEO, 2u)
        sink.send(ByteBuffer.wrap(byteArrayOf(1,2)), 0, MediaHeader.CONFIG)
        fun reader(epoch: UInt) = MediaSource(DataInputStream(data.toByteArray().inputStream()), Stream.VIDEO, epoch)
        assertFailsWith<IllegalArgumentException> { reader(1u).read(ByteBuffer.allocate(2)) }
        assertEquals(2u, reader(2u).read(ByteBuffer.allocate(2)).configId)
    }

    @Test fun sameNameAndAmbiguousAddressNeverSelectAnotherProfile() {
        val store = MemoryTrust()
        fun Trust.preferencesFor(endpoint: Endpoint, global: SenderPreferences) =
            find(endpoint)?.preferences?.resolve(global) ?: global
        val target = Endpoint("192.168.1.2", id = discoveryId())
        val other = target.copy(id = discoveryId())
        val key = "a".repeat(64)
        store.save(Device(key, "投影仪", target.id, target.address))
        val defaults = SenderPreferences()
        store.setPreferences(key, DevicePreferences(audio = false))
        assertFalse(store.preferencesFor(Endpoint.scan(target.qr()), defaults).audio)
        assertFalse(store.preferencesFor(Endpoint.manual(target.address), defaults).audio)
        store.save(Device("b".repeat(64), "投影仪", other.id, target.address))
        assertTrue(store.preferencesFor(Endpoint.manual(target.address), defaults).audio)
        assertTrue(store.preferencesFor(other, defaults).audio)
        assertFalse(store.preferencesFor(target.copy(host = "192.168.1.3"), defaults).audio)
        store.setPreferences(key, DevicePreferences())
        assertTrue(store.preferencesFor(target, defaults).audio)
        assertEquals(2, store.list().size)
        store.remove(key)
        assertFails { store.setPreferences(key, DevicePreferences(audio = false)) }
    }

    @Test fun trustedPairCanReturnUntilReceiverRevokes() {
        val tx = MemoryTrust()
        val rx = MemoryTrust()
        val id = discoveryId()
        val events = Events()
        val server = CastServer(identity(), events, ServerSocket(0, 4, local), ServerOptions(id = id, trust = rx)) { it == local }
        val loop = thread { server.listen() }
        val config = ClientOptions(trust = tx, target = Endpoint("192.168.1.5", server.port, id), remember = { true })
        val sender = identity()
        try {
            CastClient(local, server.port, config).use { c ->
                c.authenticate(sender) { events.code.get(2, TimeUnit.SECONDS).toCharArray() }
                c.stop()
            }
            assertEquals(1, rx.list().size)
            assertEquals(1, tx.list().size)
            tx.setPreferences(tx.list().single().fingerprint, DevicePreferences(Quality.P480, false))
            Thread.sleep(1100)
            CastClient(local, server.port, config).use { c ->
                c.authenticate(sender) { error("Must use the verified device pin") }
                assertEquals(DevicePreferences(Quality.P480, false), c.devicePreferences)
                assertFalse(c.ping())
                c.stop()
            }
            assertEquals(DevicePreferences(Quality.P480, false), tx.list().single().preferences)
            rx.remove(rx.list().single().fingerprint)
            Thread.sleep(1100)
            CastClient(local, server.port, config).use { c ->
                assertFailsWith<IdentityChanged> { c.authenticate(sender) { error("No silent downgrade") } }
            }
        } finally { server.close(); loop.join(3000) }
    }

    @Test fun revokedDuringKnownHandshakeCannotRestoreTrust() {
        val rx = MemoryTrust()
        val id = discoveryId()
        exercise(options = ServerOptions(id = id, trust = rx)) { _, events, port ->
            val config = ClientOptions(trust = MemoryTrust(), target = Endpoint("192.168.1.5", port, id),
                remember = { true })
            val sender = identity()
            CastClient(local, port, config).use { first ->
                first.authenticate(sender) { events.code.get(2, TimeUnit.SECONDS).toCharArray() }
                first.stop()
            }
            events.onTrusted = {
                rx.remove(rx.list().single().fingerprint)
                true
            }
            Thread.sleep(1100)
            CastClient(local, port, config).use { known ->
                assertFailsWith<IOException> { known.authenticate(sender) { error("No new PIN") } }
            }
            assertTrue(rx.list().isEmpty())
        }
    }

    @Test fun revokedWhileRecoveringCannotResumeWithSavedTicket() {
        val rx = MemoryTrust()
        exercise(options = ServerOptions(trust = rx)) { _, events, port ->
            val sender = identity()
            val config = ClientOptions(trust = MemoryTrust(), remember = { true }, reconnect = true)
            val first = CastClient(local, port, config)
            first.use {
                it.authenticate(sender) { events.code.get(2, TimeUnit.SECONDS).toCharArray() }
                it.start(VideoSpec(640, 480, 30, 1000000), false, Quality.AUTO)
            }
            Thread.sleep(1100)
            rx.remove(rx.list().single().fingerprint)
            CastClient(local, port).use { resumed ->
                assertFailsWith<SessionGone> { resumed.resume(sender, first) }
            }
            assertTrue(events.ended.get(2, TimeUnit.SECONDS))
            assertEquals(1, events.streams.get())
        }
    }

    @Test fun aQuickRotationCanRecoverOnTheFirstAttempt() {
        val reserved = CompletableFuture<Boolean>()
        val events = object : Events() {
            override fun recovering(rotation: Boolean) { reserved.complete(rotation) }
        }
        val server = CastServer(identity(), events, ServerSocket(0, 4, local)) { it == local }
        val loop = thread { server.listen() }
        val sender = identity()
        val portrait = VideoSpec(720, 1280, 30, 2800000)
        try {
            CastClient(local, server.port).use { previous ->
                previous.authenticate(sender) { events.code.get(2, TimeUnit.SECONDS).toCharArray() }
                previous.start(portrait, false, Quality.AUTO)
                previous.handoff()
                assertTrue(reserved.get(2, TimeUnit.SECONDS))
                CastClient(local, server.port).use { next ->
                    next.resume(sender, previous)
                    next.start(portrait.copy(width = 1280, height = 720), false, Quality.AUTO)
                    next.stop()
                }
            }
            assertFalse(events.ended.get(2, TimeUnit.SECONDS))
            assertEquals(2, events.streams.get())
        } finally { server.close(); loop.join(3000) }
    }

    @Test fun recoveryRotatesBothTicketAndEpochWithTemporaryTrust() {
        val events = Events()
        val server = CastServer(identity(), events, ServerSocket(0, 4, local)) { it == local }
        val loop = thread { server.listen() }
        val sender = identity()
        val spec = VideoSpec(720, 1280, 30, 2800000)
        val trust = MemoryTrust()
        val options = ClientOptions(trust = trust, reconnect = true)
        try {
            val first = CastClient(local, server.port, options)
            first.authenticate(sender) { events.code.get(2, TimeUnit.SECONDS).toCharArray() }
            assertTrue(first.canResume)
            assertTrue(trust.list().isEmpty())
            assertFalse(first.supports(spec.copy(codec = "hevc")))
            first.start(spec, false, Quality.AUTO)
            first.close()
            Thread.sleep(1100)
            val second = CastClient(local, server.port)
            second.resume(sender, first)
            second.start(spec.copy(width = 1280, height = 720), false, Quality.AUTO)
            second.handoff()
            second.close()
            Thread.sleep(1100)
            CastClient(local, server.port).use { old ->
                assertFailsWith<IOException> { old.resume(sender, first) }
            }
            Thread.sleep(1100)
            CastClient(local, server.port).use { fresh ->
                fresh.resume(sender, second)
                fresh.start(spec, false, Quality.AUTO)
                fresh.stop()
            }
            assertFalse(events.ended.get(2, TimeUnit.SECONDS))
        } finally { server.close(); loop.join(3000) }
    }

    @Test fun pairedControlPlusTwoMediaSockets() = exercise { client, events, port ->
        client.authenticate(identity()) { events.code.get(2, TimeUnit.SECONDS).toCharArray() }
        assertFalse(client.ping())
        CastClient(local, port).use { extra ->
            assertFailsWith<IOException> { extra.authenticate(identity()) { error("already in use") } }
        }
        val (video, audio) = client.start(VideoSpec(1280, 720, 30, 3000000), true, Quality.AUTO)
        val (v, a) = events.inputs.get(1, TimeUnit.SECONDS)
        val bytes = byteArrayOf(0,0,0,1,103,1,2,3)
        video.send(ByteBuffer.wrap(bytes), 0, MediaHeader.CONFIG)
        audio!!.send(ByteBuffer.wrap(byteArrayOf(17, -112)), 0, MediaHeader.CONFIG)
        val buf = ByteBuffer.allocate(8)
        assertEquals(8, v.read(buf).payloadBytes)
        assertContentEquals(bytes, buf.array())
        assertEquals(2, a!!.read(buf.clear()).payloadBytes)
        client.stop()
        assertFalse(events.ended.get(2, TimeUnit.SECONDS))
    }

    @Test fun pictureOnlyWaitsForReceiverAndCleansUpOnDisconnect() = exercise { client, events, _ ->
        client.authenticate(identity()) { events.code.get(2, TimeUnit.SECONDS).toCharArray() }
        val (_, sound) = client.start(VideoSpec(720, 1280, 30, 2764800), false, Quality.AUTO)
        assertNull(sound)
        assertNull(events.inputs.get(2, TimeUnit.SECONDS).second)
        assertFalse(client.ping())
        events.firstFrame.get(2, TimeUnit.SECONDS).invoke()
        assertTrue(client.ping())
        client.close()
        assertTrue(events.ended.get(2, TimeUnit.SECONDS))
    }

    @Test fun wrongCodeClosesBeforeControl() = exercise { client, events, _ ->
        assertFailsWith<PairFailed> {
            client.authenticate(identity()) {
                events.code.get().toCharArray().also { it[0] = if (it[0] == '0') '1' else '0' }
            }
        }
        assertTrue(events.ended.get(2, TimeUnit.SECONDS))
        assertFalse(events.inputs.isDone)
    }

    @Test fun receiverCanStopAndPairAgainWithoutRestartingServer() {
        val rounds = List(2) { Events() }
        var next = 0
        val events = object : ReceiverEvents {
            override fun pin(value: String) = rounds[next].pin(value)
            override fun authenticated() = Unit
            override fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit) {
                rounds[next].stream(spec, video, audio, presented)
            }
            override fun ended(interrupted: Boolean) = rounds[next++].ended(interrupted)
        }
        val server = CastServer(identity(), events, ServerSocket(0, 4, local)) { it == local }
        val loop = thread { server.listen() }
        try {
            val sender = identity()
            rounds.forEachIndexed { i, round ->
                if (i > 0) Thread.sleep(1100) // global pairing rate limit
                CastClient(local, server.port).use { client ->
                    client.authenticate(sender) { round.code.get(2, TimeUnit.SECONDS).toCharArray() }
                    client.start(VideoSpec(1280, 720, 30, 3000000), false, Quality.AUTO)
                    server.disconnect()
                    round.ended.get(3, TimeUnit.SECONDS)
                    assertFailsWith<IOException> { client.ping() }
                }
            }
        } finally {
            server.close()
            loop.join(3000)
            assertFalse(loop.isAlive)
        }
    }

    @Test fun differentCertificateFailsMutualTls() {
        val a = identity()
        val b = identity()
        fun pin(entry: KeyStore.PrivateKeyEntry) = MessageDigest.getInstance("SHA-256").digest(entry.certificate.publicKey.encoded)
        ServerSocket(0, 1, local).use { server ->
            val wrongPeer = SecurePeer(a, pin(identity()))
            val receiver = SecurePeer(b, pin(a))
            val remote = thread { server.accept().use { val _ = runCatching { receiver.connect(it, false) } } }
            Socket(local, server.localPort).use { assertFailsWith<IOException> { wrongPeer.connect(it, true) } }
            remote.join(7000)
            assertFalse(remote.isAlive)
        }
    }

    @Test fun ticketIsShortLivedSingleUseAndBound() {
        val ticket = Ticket(Stream.VIDEO, 0)
        assertFails { ticket.claim(ticket.value, "AUDIO", 1) }
        assertFails { ticket.claim(ticket.value, "VIDEO", 5000000001L) }
        assertFails { ticket.claim("bad", "VIDEO", 2) }
        ticket.claim(ticket.value, "VIDEO", 3)
        assertFails { ticket.claim(ticket.value, "VIDEO", 4) }
    }

    @Test fun mediaSplitCoalescedAndTruncated() {
        val raw = ByteArrayOutputStream()
        val sink = MediaSink(DataOutputStream(raw), Stream.VIDEO)
        sink.send(ByteBuffer.wrap(byteArrayOf(1,2,3)), 0, 1)
        sink.send(ByteBuffer.wrap(byteArrayOf(4,5,6)), 33333, 2)
        fun source(bytes: ByteArray) = MediaSource(DataInputStream(object : ByteArrayInputStream(bytes) {
            override fun read(dst: ByteArray, off: Int, len: Int) = super.read(dst, off, minOf(1, len))
        }), Stream.VIDEO)
        val full = source(raw.toByteArray())
        val dst = ByteBuffer.allocate(6)
        full.read(dst)
        assertEquals(33333uL, full.read(dst).ptsUs)
        assertContentEquals(byteArrayOf(1,2,3,4,5,6), dst.array())
        assertFailsWith<EOFException> { source(raw.toByteArray().copyOf(34)).read(dst.clear()) }
    }

    @Test fun rejectUnusableFrameBeforeReadingPayload() {
        fun bytes(sequence: UInt, flags: Int, config: UInt = 1u, size: Int = 1): ByteArray {
            val header = MediaHeader(Stream.VIDEO, flags, config, sequence, 0uL, size)
            return ByteArray(32).also(header::writeTo)
        }
        fun input(data: ByteArray) = MediaSource(DataInputStream(data.inputStream()), Stream.VIDEO)
        val config = bytes(0u, MediaHeader.CONFIG) + byteArrayOf(1)
        val dst = ByteBuffer.allocate(4)
        listOf(bytes(0u, 0), bytes(1u, 1), bytes(0u, 1, 2u), bytes(0u, 1, size = 5)).forEach {
            assertFailsWith<IllegalArgumentException> { input(it).read(dst.clear()) }
        }
        listOf(bytes(1u, 0), bytes(1u, 1), bytes(2u, 2), bytes(1u, 2, 2u)).forEach {
            val stream = input(config + it)
            stream.read(dst.clear())
            assertFailsWith<IllegalArgumentException> { stream.read(dst.clear()) }
        }
    }

    @Test fun controlLimitsAndAddresses() {
        fun decode(text: String) = readObject(DataInputStream(ByteArrayOutputStream().apply {
            DataOutputStream(this).writeInt(text.toByteArray().size)
            write(text.toByteArray())
        }.toByteArray().inputStream()))
        assertEquals("流光", decode("""{"name":"流光"}""").str("name"))
        listOf("""{"id":1,"id":2}""", "{}{}", """{"id":NaN}""", "a".repeat(65537),
            """{"o":""".repeat(17) + "{}" + "}".repeat(17)).forEach { assertFails { decode(it) } }
        assertEquals("192.168.10.3", localAddress("192.168.10.3").hostAddress)
        listOf("127.0.0.1","8.8.8.8","host","192.168.1.255","10.9.1.256","0.0.0.0").forEach {
            assertFails { localAddress(it) }
        }
    }
}
