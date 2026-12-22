package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.Appearance
import io.github.zhaibingye.flowlight.core.DevicePreferences
import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.core.MediaHeader
import io.github.zhaibingye.flowlight.core.Quality
import io.github.zhaibingye.flowlight.transport.*
import java.io.IOException
import java.net.*
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// Only JDK types cross this boundary. Both copies of the fixture link against their own app jars.
interface TestPeer : AutoCloseable {
    fun load(root: Path)
    fun receive(profile: Path, pins: BlockingQueue<CharArray>, revoke: Boolean): Int
    fun send(profile: Path, port: Int, pins: BlockingQueue<CharArray>, first: Boolean, revoked: Boolean)
    fun verify(first: Boolean, revoked: Boolean)
}

class PackagePeer : TestPeer {
    private val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val deviceId = "1".repeat(32)
    private val preference = DevicePreferences(quality = Quality.P720, audio = true, stats = true)
    private val spec = VideoSpec(1280, 720, 30, 3_000_000)
    private var server: CastServer? = null
    private var listener: Thread? = null
    @Volatile private var prompts = 0
    private var hidden = false
    private var streams = 0
    private var recoveries = 0
    private var stopped = CompletableFuture<Boolean>()

    override fun load(root: Path) {
        val jar = CastClient::class.java.protectionDomain.codeSource.location
        check(Path.of(jar.toURI()).parent == root.resolve("bin/app"))
        check(WindowsVault::class.java.classLoader == javaClass.classLoader)
        WinNative.load(root)
    }

    override fun receive(profile: Path, pins: BlockingQueue<CharArray>, revoke: Boolean): Int {
        val vault = WindowsVault(profile)
        if (revoke) vault.remove(vault.list().single().fingerprint)
        prompts = 0
        hidden = false
        streams = 0
        recoveries = 0
        stopped = CompletableFuture()
        val callbacks = object : ReceiverEvents {
            override fun pin(value: String): Boolean {
                prompts++
                return pins.offer(value.toCharArray())
            }
            override fun authenticated() = Unit
            override val acceptsHold get() = true
            override fun hold(hidden: Boolean): Boolean {
                this@PackagePeer.hidden = hidden
                return true
            }
            override fun recovering(rotation: Boolean) {
                if (!rotation) recoveries++
            }
            override fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit) {
                streams++
                check(spec == this@PackagePeer.spec)
                checkNotNull(audio)
                // START must be acknowledged before the sender can submit its first samples.
                thread(isDaemon = true, name = "Synthetic FLP media") {
                    try {
                        fun sample(source: MediaSource, flags: Int, marker: Int) {
                            val payload = ByteBuffer.allocate(4)
                            val header = source.read(payload)
                            check(header.flags == flags && payload.position() == 4 && payload.getInt(0) == marker)
                        }
                        sample(video, MediaHeader.CONFIG, 11)
                        sample(video, MediaHeader.KEYFRAME, 12)
                        sample(audio, MediaHeader.CONFIG, 21)
                        sample(audio, 0, 22)
                        presented()
                    } catch (e: Exception) { stopped.completeExceptionally(e) }
                }
            }
            override fun ended(interrupted: Boolean) { stopped.complete(interrupted) }
        }
        val incoming = CastServer(vault.identity, callbacks, ServerSocket(0, 4, local),
            ServerOptions(id = deviceId, trust = vault)) { it == local }
        server = incoming
        listener = thread(isDaemon = true) { incoming.listen() }
        return incoming.port
    }

    override fun send(profile: Path, port: Int, pins: BlockingQueue<CharArray>, first: Boolean, revoked: Boolean) {
        val vault = WindowsVault(profile)
        val settings = PortableSettings(profile)
        val global = SenderPreferences(Quality.P480, audio = false, encoding = Encoding.HEVC,
            reconnect = false, stats = true, appearance = Appearance.LIGHT)
        val keys = Hotkeys("F--Q", enabled = false)
        if (first) settings.write(global, keys)
        else check(settings.preferences == global && settings.hotkeys() == keys)
        // The private IP is a synthetic discovery hint only. TCP connects exclusively to loopback.
        val options = ClientOptions(target = Endpoint("192.168.1.2", port, deviceId), trust = vault,
            remember = { true }, reconnect = true)
        CastClient(local, port, options).use { client ->
            try {
                client.authenticate(vault.identity) {
                    check(first)
                    checkNotNull(pins.poll(5, TimeUnit.SECONDS))
                }
            } catch (e: IdentityChanged) {
                if (revoked) return
                throw e
            }
            check(!revoked && client.canResume && client.canHold)
            check(client.devicePreferences == if (first) DevicePreferences() else preference)
            val (video, audio) = client.start(spec, true, Quality.P720)
            fun sample(sink: MediaSink, flags: Int, marker: Int) {
                sink.send(ByteBuffer.allocate(4).putInt(marker).flip(), 0, flags)
            }
            sample(video, MediaHeader.CONFIG, 11)
            sample(video, MediaHeader.KEYFRAME, 12)
            sample(checkNotNull(audio), MediaHeader.CONFIG, 21)
            sample(audio, 0, 22)
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
            while (!client.ping()) {
                check(System.nanoTime() < end)
                Thread.sleep(20)
            }
            client.hold(true)
            // Simulate a lost link, not a STOP. Wait for the receiver's one-second admission gate.
            client.close()
            Thread.sleep(1100)
            CastClient(local, port, options).use { resumed ->
                resumed.resume(vault.identity, client)
                check(resumed.devicePreferences == client.devicePreferences)
                resumed.start(spec, true, Quality.P720)
                check(!resumed.ping())
                resumed.stop()
            }
            // Saved overrides take effect on the next authenticated session.
            if (first) vault.setPreferences(vault.list().single().fingerprint, preference)
        }
    }

    override fun verify(first: Boolean, revoked: Boolean) {
        if (!revoked) {
            check(!stopped.get(4, TimeUnit.SECONDS))
            check(hidden && streams == 1 && recoveries == 1)
        }
        check(prompts == if (first) 1 else 0)
    }

    override fun close() {
        server?.close()
        listener?.join(3000)
        check(listener?.isAlive != true)
    }
}

object CompatibilityProbe {
    @JvmStatic fun main(args: Array<String>) {
        val current = Path.of(args[0]).toRealPath()
        val old = Path.of(args[1]).toRealPath()
        val scratch = Path.of(args[2]).toRealPath()
        val previousSelector = ProxySelector.getDefault()
        val unexpected = AtomicInteger()
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> {
                if (uri.scheme != "socket" || uri.host != "127.0.0.1") {
                    unexpected.incrementAndGet()
                    error("Unexpected network request in the offline fixture")
                }
                return listOf(Proxy.NO_PROXY)
            }
            override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
        })
        try {
            val urls = Files.newDirectoryStream(old.resolve("bin/app"), "*.jar").use { jars ->
                jars.map { it.toUri().toURL() } + javaClass.protectionDomain.codeSource.location
            }
            val loader = object : URLClassLoader(urls.toTypedArray(), ClassLoader.getPlatformClassLoader()) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> =
                    if (name == TestPeer::class.java.name) TestPeer::class.java else super.loadClass(name, resolve)
            }
            loader.use {
                val legacy = it.loadClass(PackagePeer::class.java.name).getConstructor().newInstance() as TestPeer
                val candidate = PackagePeer()
                legacy.load(old)
                candidate.load(current)
                fun run(sender: TestPeer, receiver: TestPeer, first: Boolean = false, revoked: Boolean = false) {
                    val pins = ArrayBlockingQueue<CharArray>(1)
                    receiver.use { reader ->
                        val port = reader.receive(scratch.resolve("receiver"), pins, revoked)
                        sender.send(scratch.resolve("sender"), port, pins, first, revoked)
                        reader.verify(first, revoked)
                        check(pins.isEmpty())
                    }
                }
                run(legacy, candidate, first = true)
                run(candidate, legacy)
                run(candidate, legacy, revoked = true)
                check(unexpected.get() == 0)
                println("PASS: offline loopback, both versions, dual media, hidden reconnect, stop, DPAPI, settings and revocation")
            }
        } finally { ProxySelector.setDefault(previousSelector) }
    }
}
