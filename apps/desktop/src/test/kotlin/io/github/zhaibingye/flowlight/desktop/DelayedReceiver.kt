package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.transport.CAST_PORT
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Local test fixture, between this test process and the emulator's adb forward only.
 * The encrypted replies can be delayed. No recording or modification of protocol bytes. */
internal class DelayedReceiver : AutoCloseable {
    private val local = InetAddress.getLoopbackAddress()
    private val server = ServerSocket(CAST_PORT, 4, local)
    @Volatile var delay = false
    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                val receiver = Socket(local, 54684)
                client.tcpNoDelay = true
                receiver.tcpNoDelay = true
                copy(client, receiver, false)
                copy(receiver, client, true)
            }
        }
    }
    private fun copy(from: Socket, to: Socket, downstream: Boolean) = thread(isDaemon = true) {
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            val block = ByteArray(16384)
            while (!from.isClosed) {
                val n = input.read(block)
                if (n < 0) break
                if (downstream && delay) Thread.sleep(180)
                output.write(block, 0, n)
            }
        } catch (_: java.io.IOException) {
            // A new media epoch deliberately closes all its predecessor's sockets.
        } finally { from.close(); to.close() }
    }
    override fun close() = server.close()
}
