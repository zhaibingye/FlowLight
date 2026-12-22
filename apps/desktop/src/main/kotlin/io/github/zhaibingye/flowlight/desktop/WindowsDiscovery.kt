package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.validDeviceName
import io.github.zhaibingye.flowlight.transport.*
import java.awt.EventQueue
import java.io.Closeable
import kotlin.concurrent.thread

internal interface DnsApi {
    fun open(index: Int, instance: String?): Long
    fun next(handle: Long): Array<String>?
    fun close(handle: Long)
}

private object SystemDns : DnsApi {
    override fun open(index: Int, instance: String?) = WinNative.dnsOpen(index, instance)
    override fun next(handle: Long) = WinNative.dnsNext(handle)
    override fun close(handle: Long) = WinNative.dnsClose(handle)
}

private const val SUFFIX = ".${SERVICE_TYPE}local"

internal fun resolvedOffer(name: String, row: Array<String>): Offer? = runCatching {
    require(row.size in 8..66 && row.size % 2 == 0)
    val txt = mutableMapOf<String, String>()
    for (i in 2 until row.size step 2) {
        require(txt.put(row[i].lowercase(), row[i+1]) == null)
    }
    require(txt["v"] == "1" && txt["busy"] in setOf("0", "1"))
    val address = Endpoint(row[0], row[1].toInt(), txt.getValue("id"))
    Offer(address, name, txt["busy"] == "1")
}.getOrNull()

/** One bounded sweep. DNS callbacks only enqueue native data. One worker owns all handles. */
internal class DnsSweep(
    private val dns: DnsApi = SystemDns,
    private val onLink: (Int, Endpoint) -> Boolean,
    private val change: (String, Offer?) -> Unit,
) : Closeable {
    private val browsers = mutableMapOf<Int, Long>()
    private data class Request(val index: Int, val instance: String, var handle: Long = 0)
    private val requests = linkedMapOf<String, Request>()
    private var started = 0

    fun browse(index: Int) {
        if (index <= 0 || index in browsers || browsers.size >= 64) return
        val handle = dns.open(index, null)
        if (handle != 0L) browsers[index] = handle
    }

    private fun event(index: Int, row: Array<String>) {
        if (row.size != 2 || (row[0] != "+" && row[0] != "-")) return
        val instance = row[1].removeSuffix(".")
        if (!instance.endsWith(SUFFIX, ignoreCase = true) ||
            !validDeviceName(instance.dropLast(SUFFIX.length))) return
        val key = "$index/${instance.lowercase()}"
        if (row[0] == "-") {
            requests.remove(key)?.let { if (it.handle != 0L) dns.close(it.handle) }
            change(key, null)
        } else if (key !in requests && requests.size < 64 && started < 64) {
            requests[key] = Request(index, instance)
        }
    }

    fun tick() {
        browsers.forEach { (index, handle) ->
            for (i in 0 until 64) event(index, dns.next(handle) ?: break)
        }
        var active = requests.values.count { it.handle != 0L }
        val iterator = requests.iterator()
        while (iterator.hasNext()) {
            val (key, request) = iterator.next()
            if (request.handle == 0L) {
                if (active >= 8) continue
                if (started >= 64) { iterator.remove(); continue }
                started++
                request.handle = dns.open(request.index, request.instance)
                if (request.handle == 0L) { iterator.remove(); continue }
                active++
            }
            val row = dns.next(request.handle) ?: continue
            dns.close(request.handle)
            active--
            iterator.remove()
            val offer = resolvedOffer(request.instance.dropLast(SUFFIX.length), row) ?: continue
            if (onLink(request.index, offer.endpoint)) change(key, offer)
        }
    }

    override fun close() {
        browsers.values.forEach(dns::close)
        browsers.clear()
        requests.values.forEach { if (it.handle != 0L) dns.close(it.handle) }
        requests.clear()
    }
}

/** All list mutations and completion callbacks run on the AWT event thread. */
internal class DesktopSearch(private val publish: (List<Offer>, Boolean) -> Unit) : Closeable {
    private val results = DiscoveryResults()
    private var closed = false
    private var remaining = 2
    private val workers = mutableListOf<Thread>()

    fun start(links: List<DiscoveryLink>?) {
        worker("UDP") {
            findOffers { emit(null, it) }
        }
        worker("DNS-SD") {
            val routes = (links ?: discoveryLinks()).associateBy { it.index }
            val local = { index: Int, endpoint: Endpoint -> routes[index]?.contains(endpoint) == true }
            DnsSweep(onLink = local, change = ::emit).use { sweep ->
                if (routes.isEmpty()) return@worker
                routes.keys.forEach(sweep::browse)
                val start = System.nanoTime()
                while (System.nanoTime() - start < 3_000_000_000L) {
                    sweep.tick()
                    Thread.sleep(50)
                }
            }
        }
    }

    private fun worker(method: String, action: () -> Unit) {
        workers += thread(name = "FlowLight $method", isDaemon = true) {
            try {
                action()
            } catch (_: InterruptedException) {
                // A newer sweep, a connection, or application exit superseded this one.
            } catch (_: Exception) {
                // The other path and manual entry remain available.
            } finally {
                EventQueue.invokeLater {
                    if (!closed && --remaining == 0) publish(results.snapshot(), false)
                }
            }
        }
    }

    private fun emit(service: String?, offer: Offer?) = EventQueue.invokeLater {
        if (!closed) {
            val changed = if (offer != null) results.put(offer, service)
                else results.lost(requireNotNull(service))
            if (changed) publish(results.snapshot(), true)
        }
    }

    override fun close() {
        closed = true
        workers.forEach { it.interrupt() }
    }
}

/** A wake-up or clock jump only triggers fresh discovery, never authorization or resumption. */
internal class LinkMonitor {
    private var previous: List<DiscoveryLink>? = null
    private var time = 0L
    fun changed(links: List<DiscoveryLink>, nowMs: Long): Boolean {
        val changed = previous != null && (previous != links || nowMs - time !in 0..8000L)
        previous = links
        time = nowMs
        return changed
    }
}
