package io.github.zhaibingye.flowlight.transport

import java.io.IOException
import java.net.InetAddress
import kotlin.test.*

class RoutesTest {
    private val id = "a".repeat(32)
    private fun entry(last: Int, key: String = id) =
        Offer(Endpoint("192.168.42.$last", id = key), "投影仪", false)

    @Test fun lostServiceKeepsUdpAndOtherReceiversWithSameName() {
        val found = DiscoveryResults()
        found.put(entry(2))
        found.put(entry(2).copy(busy = true), "projector")
        found.put(entry(3, "b".repeat(32)), "projector (2)")
        assertTrue(found.snapshot().first().busy)
        assertTrue(found.lost("projector"))
        assertEquals(listOf(entry(2), entry(3, "b".repeat(32))), found.snapshot())
        assertFalse(found.lost("projector"))
        assertEquals(2, found.snapshot().receivers(null).size)
    }

    @Test fun refreshLimitsSourcesAndStillAllowsUpdates() {
        val found = DiscoveryResults()
        (1..64).forEach { assertTrue(found.put(entry(it))) }
        assertFalse(found.put(entry(65)))
        assertTrue(found.put(entry(2).copy(busy = true)))
        assertEquals(64, found.snapshot().size)
        assertTrue(found.snapshot().last().busy)
    }

    @Test fun onlyCurrentIdleRoutesForSameIdWithBoundedFanout() {
        val offers = listOf(entry(1), entry(2, "b".repeat(32)), entry(3).copy(busy = true),
            entry(4), entry(4), entry(5), entry(6))
        val first = entry(1).endpoint
        assertEquals(listOf(entry(4).endpoint, entry(5).endpoint), offers.alternativesFor(first))
        assertTrue(offers.alternativesFor(Endpoint.manual(first.address)).isEmpty())
        assertTrue(offers.alternativesFor(entry(8).endpoint).isEmpty())
        assertEquals(2, offers.receivers(null).size)
    }

    @Test fun preferRememberedAddressOnlyIfPresentInDiscovery() {
        val known = object : Trust {
            override fun list() = listOf(Device("1".repeat(64), "投影仪", id, entry(3).endpoint.address))
            override fun save(device: Device) = Unit
            override fun remove(key: String) = Unit
        }
        assertEquals(entry(3), listOf(entry(1), entry(3)).receivers(known).single())
        assertEquals(entry(1), listOf(entry(1), entry(2)).receivers(known).single())
    }

    @Test fun hotspotBroadcastUsesActualPrefix() {
        fun host(address: String, prefix: Int) = directedBroadcast(InetAddress.getByName(address), prefix).hostAddress
        assertEquals("192.168.43.255", host("192.168.43.1", 24))
        assertEquals("172.20.10.15", host("172.20.10.1", 28))
        assertEquals("10.0.7.255", host("10.0.4.11", 22))
        assertFailsWith<IllegalArgumentException> { host("10.0.1.1", 32) }
    }

    @Test fun onlyRetryOpenErrorsWithinOneBudget() {
        var now = 0L
        val timeouts = mutableListOf<Int>()
        val result = connectFirst(listOf(1, 2, 3), { false }, { now }) { route, timeout ->
            timeouts += timeout
            now += timeout * 1_000_000L
            if (route == 1) throw IOException()
            "connected"
        }
        assertEquals(2 to "connected", result)
        assertEquals(listOf(1333, 1333), timeouts)
        var opens = 0
        assertFailsWith<Unreachable> {
            connectFirst(listOf(1, 2), { false }, { now }) { _, _ ->
                opens++
                now += 4_000_000_000L
                throw IOException()
            }
        }
        assertEquals(1, opens)
    }

    @Test fun cancelledConnectionNeverMovesToNextAddress() {
        var opens = 0
        assertFailsWith<IOException> {
            connectFirst(listOf(1, 2), { opens > 0 }) { _, _ -> opens++; throw IOException() }
        }
        assertEquals(1, opens)
    }
}
