package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.Stream
import java.io.IOException
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.*

class LinkLifecycleTest {
    private class RecordedSocket(private val broken: Boolean = false) : Socket() {
        val closes = AtomicInteger()
        override fun setTcpNoDelay(on: Boolean) {
            if (broken) throw SocketException("fixture")
        }
        override fun setSoTimeout(timeout: Int) = Unit
        override fun close() { closes.incrementAndGet() }
    }

    @Test fun closeEmptiesBothRegistriesAndIsIdempotent() {
        val link = Link()
        val endpoints = List(6) { RecordedSocket().also { link.own(it) } }
        link.track(Stream.VIDEO, endpoints[2], endpoints[3])
        link.track(Stream.AUDIO, endpoints[4], endpoints[5])
        link.retire(Stream.AUDIO)
        assertEquals(4, link.socketCount)
        link.close()
        link.close()
        assertEquals(0, link.socketCount)
        assertEquals(0, link.trackCount)
        link.retire(Stream.VIDEO)
        assertTrue(endpoints.all { it.closes.get() == 1 })
    }

    @Test fun lateRegistrationCannotRetainRejectedResources() {
        val link = Link()
        link.close()
        val raw = RecordedSocket()
        assertFailsWith<IOException> { link.own(raw) }
        assertEquals(1, raw.closes.get())
        assertEquals(0, link.socketCount)
        assertFailsWith<IOException> { link.track(Stream.VIDEO, raw, raw) }
        assertEquals(0, link.trackCount)
    }

    @Test fun socketSetupFailureReleasesOwnershipImmediately() {
        val link = Link()
        val raw = RecordedSocket(true)
        assertFailsWith<SocketException> { link.own(raw) }
        assertEquals(0, link.socketCount)
        assertEquals(1, raw.closes.get())
        link.close()
        assertEquals(1, raw.closes.get())
    }

    @Test fun repeatedCancellationArmsOnlyOneDeadlineAndNormalStopDisarmsIt() {
        val link = Link()
        val baseline = pendingDeadlines
        repeat(10) { link.closeAfter(5000) }
        assertEquals(baseline + 1, pendingDeadlines)
        link.close()
        link.closeAfter(5000)
        assertEquals(baseline, pendingDeadlines)
    }

    @Test fun cancellationBreaksAnIdleReadWithoutASecondControlWriter() {
        val loopback = java.net.InetAddress.getLoopbackAddress()
        java.net.ServerSocket(0, 1, loopback).use { server ->
            val link = Link()
            val socket = link.own(Socket(loopback, server.localPort))
            server.accept().use {
                val done = CountDownLatch(1)
                val reader = thread(isDaemon = true) {
                    try { socket.getInputStream().read() } catch (_: IOException) { done.countDown() }
                }
                link.closeAfter(60)
                assertTrue(done.await(2, TimeUnit.SECONDS))
                reader.join(1000)
                assertTrue(link.closed)
                assertEquals(0, link.socketCount)
            }
        }
    }

    @Test fun closingDuringASendDefersReleaseAndRejectsDelayedWork() {
        val calls = AtomicInteger()
        val producer = MediaProducer { calls.incrementAndGet() }
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val writer = thread(isDaemon = true) {
            producer.write {
                entered.countDown()
                unblock.await(4, TimeUnit.SECONDS)
            }
        }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        producer.close()
        producer.close()
        assertEquals(0, calls.get())
        producer.write { fail("Late send after close") }
        unblock.countDown()
        writer.join(2000)
        assertFalse(writer.isAlive)
        producer.close()
        assertEquals(1, calls.get())
    }

    @Test fun aFailedSendStillReleasesTheEncoderOnce() {
        val calls = AtomicInteger()
        val producer = MediaProducer { calls.incrementAndGet() }
        assertFailsWith<IOException> {
            producer.write {
                assertFailsWith<IllegalStateException> { producer.write {} }
                throw IOException("fixture")
            }
        }
        producer.close()
        producer.close()
        assertEquals(1, calls.get())
    }

    @Test fun cancellationAlsoInterruptsAWritableStreamWhosePeerNeverReads() {
        val local = java.net.InetAddress.getLoopbackAddress()
        java.net.ServerSocket(0, 1, local).use { listener ->
            Link().use { link ->
                val sender = link.own(Socket(local, listener.localPort))
                sender.sendBufferSize = 4096
                listener.accept().use { receiver ->
                    receiver.receiveBufferSize = 4096
                    val sending = CountDownLatch(1)
                    val writer = thread(isDaemon = true) {
                        val block = ByteArray(64 * 1024)
                        try {
                            val out = sender.getOutputStream()
                            sending.countDown()
                            while (!sender.isClosed) out.write(block)
                        } catch (_: IOException) { /* Local cancellation unblocks write(). */ }
                    }
                    assertTrue(sending.await(2, TimeUnit.SECONDS))
                    link.closeAfter(100)
                    writer.join(2500)
                    assertFalse(writer.isAlive)
                    assertTrue(sender.isClosed)
                    assertEquals(0, link.socketCount)
                }
            }
        }
    }

    @Test fun simultaneousMuteAndStopCloseEachEndpointOnce() {
        repeat(40) {
            val link = Link()
            val raw = RecordedSocket()
            val tls = RecordedSocket()
            link.track(Stream.AUDIO, link.own(raw), link.own(tls))
            val ready = CountDownLatch(1)
            val worker = thread(isDaemon = true) {
                ready.await()
                link.retire(Stream.AUDIO)
            }
            ready.countDown()
            link.close()
            worker.join(2000)
            assertFalse(worker.isAlive)
            assertEquals(0, link.socketCount)
            assertEquals(0, link.trackCount)
            assertEquals(1, raw.closes.get())
            assertEquals(1, tls.closes.get())
        }
    }
}
