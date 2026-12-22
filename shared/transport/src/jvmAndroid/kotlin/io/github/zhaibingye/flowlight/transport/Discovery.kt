package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.validDeviceName
import java.io.*
import java.net.*
import java.util.Collections

const val DISCOVERY_PORT = 54683
const val SERVICE_TYPE = "_flowlight._tcp."
private val idPattern = Regex("[a-f0-9]{32}")

fun discoveryId() = secret(16).hex()

data class Endpoint(val host: String, val port: Int = CAST_PORT, val id: String = "") {
    init {
        localAddress(host)
        require(port in 1..65535 && (id.isEmpty() || idPattern.matches(id)))
    }
    val address get() = if (port == CAST_PORT) host else "$host:$port"
    fun qr(): String {
        require(id.isNotEmpty())
        return "flowlight://connect?v=1&host=$host&port=$port&id=$id"
    }
    companion object {
        fun manual(value: String): Endpoint {
            val parts = value.trim().split(':')
            require(parts.size in 1..2)
            return Endpoint(parts[0], if (parts.size == 1) CAST_PORT else decimalPort(parts[1]))
        }
        fun scan(value: String): Endpoint {
            require(value.length <= 128)
            val (ip, port, id) = requireNotNull(Regex(
                """flowlight://connect\?v=1&host=([0-9.]{7,15})&port=([0-9]{1,5})&id=([a-f0-9]{32})"""
            ).matchEntire(value)).destructured
            return Endpoint(ip, decimalPort(port), id)
        }
        private fun decimalPort(value: String) = value.toInt().also { require(it.toString() == value) }
    }
}

data class Offer(val endpoint: Endpoint, val name: String, val busy: Boolean) {
    init { require(endpoint.id.isNotEmpty() && validDeviceName(name)) }
}

internal object DiscoveryWire {
    private fun decode(bytes: ByteArray, length: Int, type: String) = run {
        require(length in 1..512 && length <= bytes.size)
        val data = ByteArrayOutputStream(length + 4)
        DataOutputStream(data).apply { writeInt(length); write(bytes, 0, length) }
        readObject(DataInputStream(data.toByteArray().inputStream())).also {
            require(it.str("type") == type && it.int("v") == 1 && idPattern.matches(it.str("nonce")))
        }
    }
    fun query(nonce: String) = obj("type" to "DISCOVER", "v" to 1, "nonce" to nonce).toString().encodeToByteArray()
    fun answer(bytes: ByteArray, length: Int, offer: Offer): ByteArray {
        val query = decode(bytes, length, "DISCOVER")
        require(query.size() == 3)
        return obj("type" to "OFFER", "v" to 1, "nonce" to query.str("nonce"), "name" to offer.name,
            "id" to offer.endpoint.id, "port" to offer.endpoint.port, "busy" to offer.busy)
            .toString().encodeToByteArray().also { require(it.size <= 512) }
    }
    fun offer(packet: DatagramPacket, nonce: String): Offer {
        val data = decode(packet.data, packet.length, "OFFER")
        require(data.str("nonce") == nonce)
        val busy = data.getAsJsonPrimitive("busy")
        require(busy.isBoolean)
        return Offer(Endpoint(requireNotNull(packet.address.hostAddress), data.int("port"), data.str("id")),
            data.str("name"), busy.asBoolean)
    }
}

internal fun InterfaceAddress.containsHost(host: InetAddress): Boolean {
    if (host !is Inet4Address || !host.isSiteLocalAddress || address !is Inet4Address ||
        host == address || networkPrefixLength !in 1..30 || host == destination()) return false
    val a = address.address
    val b = host.address
    return (0 until networkPrefixLength.toInt()).all { i ->
        (a[i / 8].toInt() xor b[i / 8].toInt()) and (128 shr (i % 8)) == 0
    }
}

private fun InterfaceAddress.destination(): InetAddress =
    broadcast ?: directedBroadcast(address, networkPrefixLength.toInt())

/** A hotspot may be up without being the default network. No subnet or host probing. */
internal fun interfaces(): List<InterfaceAddress> = runCatching {
    Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap { net ->
        // Some hotspot drivers omit the broadcast address. Keep other interfaces usable on failure.
        runCatching {
            if (!net.isUp || net.isLoopback || net.isPointToPoint ||
                net.name.startsWith("rmnet") || net.name.startsWith("radio")) emptyList()
            else net.interfaceAddresses.filter {
                it.address is Inet4Address && it.address.isSiteLocalAddress && it.networkPrefixLength in 1..30
            }
        }.getOrDefault(emptyList())
    }
}.getOrDefault(emptyList())

/** Local IPv4 routes for a DNS-SD browse. No hostname resolution or remote probes. */
data class DiscoveryLink(val index: Int, val addresses: List<InterfaceAddress>) {
    fun contains(endpoint: Endpoint): Boolean {
        val ip = localAddress(endpoint.host)
        return addresses.any { it.containsHost(ip) }
    }
}

fun discoveryLinks(): List<DiscoveryLink> = interfaces().mapNotNull { address ->
    val index = runCatching { NetworkInterface.getByInetAddress(address.address)?.index }.getOrNull()
    if (index == null || index <= 0) null else index to address
}.groupBy({ it.first }, { it.second }).map { (index, addresses) ->
    DiscoveryLink(index, addresses.sortedBy { it.address.hostAddress })
}.sortedBy { it.index }

internal fun directedBroadcast(address: InetAddress, prefix: Int): InetAddress {
    require(address is Inet4Address && prefix in 1..30)
    val bytes = address.address
    for (i in prefix..31) {
        val index = i / 8
        bytes[index] = (bytes[index].toInt() or (128 shr (i % 8))).toByte()
    }
    return InetAddress.getByAddress(bytes)
}

class Beacon(private val state: () -> Offer?) : Closeable {
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var done = false
    fun listen() {
        val last = LinkedHashMap<InetAddress, Long>()
        val input = ByteArray(513)
        DatagramSocket(DISCOVERY_PORT).use { udp ->
            socket = udp
            while (!done) {
                val packet = DatagramPacket(input, input.size)
                udp.receive(packet)
                val source = packet.address
                val now = System.nanoTime()
                if (!source.isSiteLocalAddress || packet.length > 512 ||
                    last[source]?.let { now - it < 1_000_000_000L } == true) continue
                if (last.size >= 128) last.remove(last.keys.first())
                last[source] = now
                val offer = state() ?: continue
                if (interfaces().none { it.containsHost(source) }) continue
                val reply = runCatching { DiscoveryWire.answer(input, packet.length, offer) }.getOrNull() ?: continue
                val _ = runCatching { udp.send(DatagramPacket(reply, reply.size, source, packet.port)) }
            }
        }
    }
    override fun close() { done = true; socket?.close() }
}

fun findOffers(found: (Offer) -> Unit) {
    val nonce = discoveryId()
    val bytes = DiscoveryWire.query(nonce)
    val networks = interfaces()
    val sockets = networks.mapNotNull { net ->
        if (!net.destination().isSiteLocalAddress) return@mapNotNull null
        val socket = runCatching { DatagramSocket(0, net.address) }.getOrNull() ?: return@mapNotNull null
        runCatching {
            socket.broadcast = true
            socket.soTimeout = 90
            net to socket
        }.onFailure { socket.close() }.getOrNull()
    }
    try {
        val data = ByteArray(513)
        repeat(2) {
            if (sockets.isEmpty() || Thread.currentThread().isInterrupted) return
            sockets.forEach { (net, socket) ->
                val _ = runCatching { socket.send(DatagramPacket(bytes, bytes.size, net.destination(), DISCOVERY_PORT)) }
            }
            val end = System.nanoTime() + 1_100_000_000L
            while (System.nanoTime() < end && !Thread.currentThread().isInterrupted) {
                sockets.forEach { (net, socket) ->
                    if (Thread.currentThread().isInterrupted) return
                    val p = DatagramPacket(data, data.size)
                    val _ = runCatching {
                        socket.receive(p)
                        if (p.port == DISCOVERY_PORT && net.containsHost(p.address)) found(DiscoveryWire.offer(p, nonce))
                    }
                }
            }
        }
    } finally { sockets.forEach { it.second.close() } }
}
