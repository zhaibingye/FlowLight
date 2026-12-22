@file:Suppress("DEPRECATION")

package io.github.zhaibingye.flowlight.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.io.Closeable
import java.util.ArrayDeque
import java.util.concurrent.Executors

/** DNS-SD and UDP carry untrusted addresses. Only the TLS layer authorizes a device. */
class Advertiser(context: Context) : Closeable {
    private val nsd = context.getSystemService(NsdManager::class.java)
    @Volatile private var latest: Offer? = null
    private var listener: NsdManager.RegistrationListener? = null
    private val beacon = Beacon { latest }
    private val executor = Executors.newSingleThreadExecutor()
    init { executor.execute { val _ = runCatching { beacon.listen() } } }

    fun publish(value: Offer?) {
        if (latest == value) return
        latest = value
        listener?.let { val _ = runCatching { nsd.unregisterService(it) } }
        listener = null
        if (value == null) return
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        val _ = runCatching {
            val info = NsdServiceInfo().apply {
                serviceName = value.name
                serviceType = SERVICE_TYPE
                port = value.endpoint.port
                setAttribute("v", "1")
                setAttribute("id", value.endpoint.id)
                setAttribute("busy", if (value.busy) "1" else "0")
            }
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration)
            listener = registration
        }
    }
    override fun close() { publish(null); beacon.close(); executor.shutdownNow() }
}

class Browser(context: Context, private val change: (List<Offer>) -> Unit) : Closeable {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private val results = DiscoveryResults()
    private var resolving: NsdServiceInfo? = null
    private var withdrawn = false
    private var closed = false
    private fun put(offer: Offer, service: String? = null) {
        if (!closed && results.put(offer, service)) change(results.snapshot())
    }

    // Legacy Android permits a single resolve operation per process.
    private fun resolveNext() {
        if (closed || resolving != null || queue.isEmpty()) return
        val item = queue.removeFirst()
        resolving = item
        withdrawn = false
        fun finish(offer: Offer?) = main.post {
            if (!withdrawn && offer != null) put(offer, item.serviceName)
            resolving = null
            resolveNext()
        }
        runCatching {
            nsd.resolveService(item, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) { finish(null) }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    finish(runCatching {
                        fun attr(k: String) = requireNotNull(info.attributes[k]).decodeToString(throwOnInvalidSequence = true)
                        require(attr("v") == "1" && attr("busy") in setOf("0", "1"))
                        val host = requireNotNull(info.host?.hostAddress)
                        Offer(Endpoint(host, info.port, attr("id")), info.serviceName, attr("busy") == "1")
                    }.getOrNull())
                }
            })
        }.onFailure { finish(null) }
    }

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
                if (!closed && queue.size < 64 && info.serviceType.trim('.') == SERVICE_TYPE.trim('.')) {
                    queue.add(info)
                    resolveNext()
                }
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            main.post {
                if (!closed) {
                    queue.removeAll { it.serviceName == info.serviceName }
                    if (resolving?.serviceName == info.serviceName) withdrawn = true
                    if (results.lost(info.serviceName)) change(results.snapshot())
                }
            }
        }
    }
    fun start() {
        val _ = runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery) }
        worker.execute { findOffers { main.post { put(it) } } }
    }
    override fun close() {
        closed = true
        queue.clear()
        worker.shutdownNow()
        val _ = runCatching { nsd.stopServiceDiscovery(discovery) }
    }
}
