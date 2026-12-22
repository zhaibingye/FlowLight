package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.transport.*
import java.util.ArrayDeque
import kotlin.test.*

class WindowsDiscoveryTest {
    private val id = "b".repeat(32)
    private val instance = "小会议室.东._flowlight._tcp.local."
    private val row = arrayOf("192.168.3.14", "61432", "V", "1", "id", id, "busy", "0")

    private class Fake : DnsApi {
        var created = 0L
        val queues = linkedMapOf<Long, ArrayDeque<Array<String>>>()
        override fun open(index: Int, instance: String?): Long {
            queues[++created] = ArrayDeque()
            return created
        }
        fun reply(handle: Long, vararg fields: String) {
            queues.getValue(handle).addLast(arrayOf(*fields))
        }
        override fun next(handle: Long) = queues.getValue(handle).pollFirst()
        override fun close(handle: Long) { checkNotNull(queues.remove(handle)) }
    }

    @Test fun malformedServicePropertiesCannotBecomeConnectionCandidates() {
        assertEquals(61432, resolvedOffer("会议室", row)?.endpoint?.port)
        assertNull(resolvedOffer("会议室", row + arrayOf("v", "1")))
        assertNull(resolvedOffer("会议室", row.dropLast(1).toTypedArray()))
        assertNull(resolvedOffer("bad\nname", row))
        for ((i,value) in listOf(0 to "8.8.8.8", 0 to "127.0.0.1", 0 to "dns.local",
            1 to "0", 1 to "65536", 3 to "2", 5 to "", 5 to "invalid", 7 to "true")) {
            assertNull(resolvedOffer("会议室", row.copyOf().also { it[i] = value }))
        }
    }

    private fun sweep(fake: Fake, results: DiscoveryResults) =
        DnsSweep(fake, { _, endpoint -> endpoint.host.startsWith("192.168.3.") }) { key, value ->
            if (value == null) results.lost(key) else results.put(value, key)
        }

    @Test fun twoInterfacesAndUdpRemainIndependentWhenAnInstanceIsWithdrawn() {
        val fake = Fake()
        val results = DiscoveryResults()
        val udp = Offer(Endpoint(row[0], 61432, id), "UDP", false)
        results.put(udp)
        sweep(fake, results).use { search ->
            search.browse(3)
            search.browse(4)
            fake.reply(1, "+", instance)
            fake.reply(2, "+", instance)
            search.tick()
            fake.reply(3, *row.copyOf().also { it[7] = "1" })
            fake.reply(4, *row.copyOf().also { it[0] = "192.168.3.18" })
            search.tick()
            assertEquals(2, results.snapshot().size)
            assertEquals("小会议室.东", results.snapshot().first().name)
            assertTrue(results.snapshot().first().busy)
            assertEquals(1, results.snapshot().receivers(null).size)
            fake.reply(1, "-", instance)
            search.tick()
            assertEquals(udp, results.snapshot().first())
            assertEquals(1, results.snapshot().alternativesFor(udp.endpoint).size)
            fake.reply(2, "-", instance)
            search.tick()
            assertEquals(listOf(udp), results.snapshot())
        }
        assertTrue(fake.queues.isEmpty())
    }

    @Test fun removalBeatsLateResolutionAndOnlyOnLinkAddressesSurvive() {
        val fake = Fake()
        val results = DiscoveryResults()
        sweep(fake, results).use { search ->
            search.browse(7)
            fake.reply(1, "+", "other._http._tcp.local")
            fake.reply(1, "+", instance)
            fake.reply(1, "+", instance)
            search.tick()
            assertEquals(2L, fake.created)
            fake.reply(2, *row)
            fake.reply(1, "-", instance)
            search.tick()
            assertTrue(results.snapshot().isEmpty())
            fake.reply(1, "+", instance)
            search.tick()
            fake.reply(3, *row.copyOf().also { it[0] = "10.0.0.4" })
            search.tick()
            assertTrue(results.snapshot().isEmpty())
        }
        assertTrue(fake.queues.isEmpty())
    }

    @Test fun concurrentResolvesAndQueuedWorkAreBoundedAndCancelled() {
        val fake = Fake()
        sweep(fake, DiscoveryResults()).use { search ->
            search.browse(7)
            repeat(100) { fake.reply(1, "+", "$it.$instance") }
            repeat(4) { search.tick() }
            assertEquals(9, fake.queues.size)
        }
        assertTrue(fake.queues.isEmpty())
    }

    @Test fun idleRefreshFollowsLinkChangesAndWakeOnly() {
        val monitor = LinkMonitor()
        val links = listOf(DiscoveryLink(3, emptyList()))
        assertFalse(monitor.changed(links, 0))
        assertFalse(monitor.changed(links.toList(), 3000))
        assertTrue(monitor.changed(emptyList(), 6000))
        assertTrue(monitor.changed(links, 9000))
        assertTrue(monitor.changed(links, 90000))
        assertFalse(monitor.changed(links, 93000))
    }

    @Test fun windowsLoopbackCanCancelNativeOperationsWithoutAnExternalReceiver() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        WinNative.load(java.nio.file.Path.of("../../build/windows"))
        val index = java.net.NetworkInterface.getByInetAddress(java.net.InetAddress.getLoopbackAddress()).index
        repeat(12) {
            for (service in listOf(null, instance.removeSuffix("."))) {
                val handle = WinNative.dnsOpen(index, service)
                if (handle != 0L) {
                    try { WinNative.dnsNext(handle) } finally { WinNative.dnsClose(handle) }
                }
            }
        }
    }
}
