package io.github.zhaibingye.flowlight.transport

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/** One search only. A lost DNS-SD instance must not erase independent UDP replies. */
class DiscoveryResults {
    private val sources = linkedMapOf<String, Offer>()

    fun put(offer: Offer, service: String? = null): Boolean {
        val key = if (service != null) "dns/$service" else "udp/${offer.endpoint.id}/${offer.endpoint.address}"
        if (sources.size >= 64 && key !in sources) return false
        sources.remove(key)
        sources[key] = offer
        return true
    }

    fun lost(service: String) = sources.remove("dns/$service") != null

    /** If both methods report the same route, use the most recent status. */
    fun snapshot(): List<Offer> = sources.values.associateBy { it.endpoint }.values.toList()
}

/** Discovery IDs only group hints. Pairing and certificate checks still authorize each session. */
fun List<Offer>.receivers(trust: Trust?): List<Offer> = groupBy { it.endpoint.id }.values.map { group ->
    val address = trust?.find(group.first().endpoint)?.address
    group.firstOrNull { it.endpoint.address == address } ?: group.first()
}

fun List<Offer>.alternativesFor(selected: Endpoint): List<Endpoint> {
    if (selected.id.isEmpty() || none { it.endpoint == selected }) return emptyList()
    return asSequence().filter { !it.busy }.map { it.endpoint }
        .filter { it.id == selected.id && it != selected }.distinct().take(2).toList()
}

class Unreachable(cause: IOException) : IOException("Receiver unreachable", cause)

/** Retry just the TCP open. The caller exchanges no FLP bytes until this returns. */
internal fun <T, R> connectFirst(
    routes: List<T>, cancelled: () -> Boolean, clock: () -> Long = System::nanoTime,
    connect: (T, Int) -> R,
): Pair<T, R> {
    val start = clock()
    for ((index, route) in routes.withIndex()) {
        if (cancelled()) throw IOException("Connection cancelled")
        val left = 4000L - TimeUnit.NANOSECONDS.toMillis(clock() - start)
        if (left <= 0) break
        val timeout = (left / (routes.size - index)).coerceAtLeast(1).toInt()
        try {
            return route to connect(route, timeout)
        } catch (e: IOException) {
            if (cancelled()) throw e
            if (index == routes.lastIndex) throw Unreachable(e)
        }
    }
    throw Unreachable(SocketTimeoutException())
}
