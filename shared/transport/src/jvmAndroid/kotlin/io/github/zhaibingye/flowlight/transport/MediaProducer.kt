package io.github.zhaibingye.flowlight.transport

import java.io.Closeable

/**
 * Keep a native encoder alive while a writer borrows one of its buffers.
 * Closing rejects queued sends. A running send releases the encoder on its way out.
 * Neither the blocking send nor the native release runs under the state lock.
 */
class MediaProducer(private val release: () -> Unit) : Closeable {
    private var writing = false
    private var closed = false

    fun write(block: () -> Unit) {
        synchronized(this) {
            if (closed) return
            check(!writing)
            writing = true
        }
        try {
            block()
        } finally {
            val retire = synchronized(this) {
                writing = false
                closed
            }
            if (retire) release()
        }
    }

    override fun close() {
        val retire = synchronized(this) {
            if (closed) return
            closed = true
            !writing
        }
        if (retire) release()
    }
}
