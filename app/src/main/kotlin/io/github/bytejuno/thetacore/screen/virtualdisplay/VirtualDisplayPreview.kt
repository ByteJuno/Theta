package io.github.bytejuno.thetacore.screen.virtualdisplay

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One in-flight capture, 3 fps maximum. No timer or frame retained while hidden/asleep. */
internal class VirtualDisplayPreview(
    private val scope: CoroutineScope,
    private val capture: suspend (Long) -> CaptureFrame?,
    private val show: (CaptureFrame?) -> Unit,
    private val failed: () -> Unit = {},
) : AutoCloseable {
    private val captureGate = Mutex()
    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var worker: Job? = null
    private var wanted: Long? = null
    private var closed = false
    private var revision = 0L
    fun reconnect() {
        val id = wanted ?: return
        update(null, false, false)
        update(id, true, true)
    }
    fun refreshNow() { wake.trySend(Unit) }
    fun update(generation: Long?, expanded: Boolean, interactive: Boolean) {
        val next = generation?.takeIf { !closed && expanded && interactive }
        if (next == wanted) return
        wanted = next
        val token = ++revision
        val old = worker
        old?.cancel()
        show(null)
        if (next == null) return // Keep the draining job so reopening must join it.
        worker = scope.launch {
            val id = next
            old?.join() // A noncancellable platform read must exit before another capture starts.
            var misses = 0
            while (isActive && token == revision) {
                val frame = try {
                    captureGate.withLock { currentCoroutineContext().ensureActive(); capture(id) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (error !is VirtualDisplayFailure || (!error.connectionUsable && error.code != "FRAME_UNAVAILABLE")) {
                        if (token == revision) failed()
                        break
                    }
                    if (++misses == 3 && token == revision) failed()
                    withTimeoutOrNull(if (misses < 3) 600L else 1200L) { wake.receive() }
                    continue
                }
                if (!isActive || token != revision) break
                if (frame != null) {
                    misses = 0
                    show(frame)
                } else if (++misses == 6) failed()
                withTimeoutOrNull(334) { wake.receive() }
            }
        }
    }
    override fun close() { closed = true; update(null, false, false) }
}
