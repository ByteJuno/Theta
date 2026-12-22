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
            while (isActive && token == revision) {
                val frame = try {
                    captureGate.withLock { currentCoroutineContext().ensureActive(); capture(id) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (error is VirtualDisplayFailure && error.code == "FRAME_UNAVAILABLE") {
                        withTimeoutOrNull(600) { wake.receive() }
                        continue
                    }
                    if (token == revision) { show(null); failed() }
                    break
                }
                if (isActive && token == revision && frame != null) show(frame)
                withTimeoutOrNull(334) { wake.receive() }
            }
        }
    }
    override fun close() { closed = true; update(null, false, false) }
}
