package io.github.bytejuno.thetacore.terminal

/** One user-owned terminal. Bytes are never converted to lines or written to disk. */
internal class PtySession(
    val send: (ByteArray) -> Boolean,
    val resize: (Int, Int) -> Unit,
) {
    val output = PtyOutput()
    // Only accessed on the UI thread. Survives navigation, never owns an Activity while detached.
    var screen: PtyScreen? = null
    var parsed = 0L
}

/** A bounded byte journal. One renderer consumes successive ranges and acknowledges them
 * after parsing, so a busy PTY cannot enqueue unbounded UI work. Detached sessions still
 * drain, and the last window can be replayed if Android kills the renderer. */
internal class PtyOutput(private val capacity: Int = TERMINAL_OUTPUT_BUFFER_BYTES) {
    private val lock = Object()
    private val bytes = ByteArray(capacity)
    private var end = 0L
    private var acknowledged = 0L
    private var attached = false
    private var signal: (() -> Unit)? = null
    private var pending = false
    @Volatile var finished = false
        private set

    fun append(source: ByteArray, count: Int) = synchronized(lock) {
        require(count in 1..minOf(source.size, capacity))
        val offset = (end % capacity).toInt()
        val first = minOf(count, capacity - offset)
        source.copyInto(bytes, offset, 0, first)
        source.copyInto(bytes, 0, first, count)
        end += count
        notifyReader()
    }

    fun awaitSpace(maxChunk: Int) = synchronized(lock) {
        if (attached && end - acknowledged > capacity - maxChunk) lock.wait(50L)
        !attached || end - acknowledged <= capacity - maxChunk
    }

    fun connect(listener: (() -> Unit)?) = synchronized(lock) {
        signal = listener
        pending = false
        acknowledged = (end - capacity).coerceAtLeast(0L)
        if (listener != null) notifyReader()
    }

    fun foreground(visible: Boolean) = synchronized(lock) {
        attached = visible
        lock.notifyAll()
    }

    fun finish() = synchronized(lock) {
        finished = true
        notifyReader()
    }

    private fun notifyReader() {
        if (!pending && signal != null) {
            pending = true
            signal?.invoke()
        }
    }

    data class Chunk(val data: ByteArray, val next: Long, val overrun: Boolean)

    fun read(offset: Long, size: Int = 32 * 1024): Chunk = synchronized(lock) {
        pending = false
        val start = maxOf(end - capacity, offset)
        val length = minOf(end - start, size.toLong()).toInt()
        val pos = (start % capacity).toInt()
        val first = minOf(length, capacity - pos)
        val data = ByteArray(length)
        bytes.copyInto(data, 0, pos, pos + first)
        bytes.copyInto(data, first, 0, length - first)
        Chunk(data, start + length, start > offset)
    }

    fun acknowledge(offset: Long) = synchronized(lock) {
        acknowledged = offset
        lock.notifyAll()
    }
}
