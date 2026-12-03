package io.github.bytejuno.thetacore.screen.virtualdisplay

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicBoolean

internal data class VirtualDisplayState(val displayId: Int? = null, val activePackageName: String? = null,
    val closing: Boolean = false, val failure: String? = null, val generation: Long = 0, val runId: String? = null, val executionId: String? = null)

internal class VirtualDisplaySession(
    private val transport: VirtualDisplayTransport,
    val size: VirtualDisplaySize = VirtualDisplaySize(),
    private val scope: CoroutineScope,
    private val idleMs: Long = 60_000,
    private val executionId: (String) -> String? = { it },
) {
    private val gate = Mutex()
    private val mutable = MutableStateFlow(VirtualDisplayState())
    val state = mutable.asStateFlow()
    // One published identity covers opening, connected and closing. Old stop requests retain
    // this identity even while transport callbacks block or a newer run replaces it.
    private class Instance(val owner: String) {
        @Volatile var connection: VirtualDisplayConnection? = null
        val stopping = AtomicBoolean()
        var operationApplied = false // Only accessed under gate.
    }
    @Volatile private var current: Instance? = null
    private var idle: Job? = null
    private var generation = 0L
    @Volatile private var stoppedByUser: Pair<String, String?>? = null
    var onFrame: ((CaptureFrame) -> Unit)? = null
    val ready get() = transport.ready

    /** Holds one display for the full controller operation, including observation and after-action. */
    suspend fun <T> use(runId: String, block: suspend (Int) -> T): T = gate.withLock {
        if (stoppedByUser == (runId to executionId(runId))) throw VirtualDisplayFailure("SESSION_STOPPED")
        idle?.cancel(); idle = null
        current?.operationApplied = false
        try {
            if (current?.owner != null && current?.owner != runId) closeLocked()
            if (current == null) {
                if (!transport.ready) throw VirtualDisplayFailure("CHANNEL_NOT_READY")
                val opening = Instance(runId)
                current = opening
                opening.connection = transport.open()
                if (opening.stopping.get()) throw VirtualDisplayFailure("SESSION_STOPPED")
                val reply = exchange(VirtualDisplayCommand("create", buildJsonObject {
                    put("width", size.width); put("height", size.height); put("dpi", size.dpi)
                }))
                val id = reply["displayId"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
                    ?: throw VirtualDisplayFailure("INVALID_DISPLAY")
                mutable.value = VirtualDisplayState(displayId = id, generation = ++generation, runId = runId, executionId = executionId(runId))
            }
            requireNotNull(current).operationApplied = false
            if (current?.stopping?.get() == true) throw VirtualDisplayFailure("SESSION_STOPPED")
            mutable.value = mutable.value.copy(failure = null)
            val result = block(requireNotNull(state.value.displayId))
            // Optional observation can catch cancellation while collecting its tree. Join
            // display cleanup before releasing this operation even if that callback returns.
            currentCoroutineContext().ensureActive()
            result
        } catch (error: Throwable) {
            val applied = current?.operationApplied == true
            val failure = error as? VirtualDisplayFailure ?: VirtualDisplayFailure("VIRTUAL_DISPLAY_FAILED")
            // A rejected command is not a dead connection. Releasing this display would also
            // destroy its app tasks, even when the rejected operation never reached Android.
            val keep = failure.connectionUsable && state.value.displayId != null && current?.stopping?.get() == false
            if (!keep) withContext(NonCancellable) { closeLocked() }
            if (error is CancellationException) throw error
            mutable.value = mutable.value.copy(failure = failure.code)
            throw VirtualDisplayFailure(failure.code, failure.mayHaveExecuted, applied || failure.priorWriteApplied, keep)
        } finally {
            if (current != null) {
                val expected = current
                idle = scope.launch {
                    delay(idleMs)
                    gate.withLock { closeLocked(expected) }
                }
            }
        }
    }

    /** Must be called inside use; failure never triggers a replay on a different display. */
    suspend fun exchange(command: VirtualDisplayCommand): JsonObject {
        val instance = current ?: throw VirtualDisplayFailure("SESSION_STOPPED")
        if (instance.stopping.get()) throw VirtualDisplayFailure("SESSION_STOPPED")
        // Complete payload validation before entering any transport, including multi-step input.
        try { VirtualDisplayProtocol.encode(command, size) }
        catch (_: Exception) { throw VirtualDisplayFailure("INVALID_COMMAND", connectionUsable = true) }
        val reply = try { requireNotNull(instance.connection).exchange(command, size) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: VirtualDisplayFailure) { throw failure }
        catch (_: Exception) { throw VirtualDisplayFailure("CHANNEL_LOST", command.writes) }
        if (reply["ok"]?.jsonPrimitive?.booleanOrNull != true) {
            val code = reply["code"]?.jsonPrimitive?.contentOrNull?.takeIf { it.matches(Regex("[A-Z_]{1,64}")) } ?: "INVALID_REPLY"
            val started = reply["started"]?.jsonPrimitive?.booleanOrNull
            throw VirtualDisplayFailure(code, command.writes && started != false,
                connectionUsable = started != null && code !in setOf("INVALID_REPLY", "SESSION_STOPPED", "CHANNEL_LOST"))
        }
        if (command.writes) instance.operationApplied = true
        return reply
    }
    /** Preview never opens a display, renews its idle lease, or interrupts a running action. */
    suspend fun preview(expectedGeneration: Long): CaptureFrame? {
        if (!gate.tryLock()) return null
        try {
            if (state.value.generation != expectedGeneration || state.value.displayId == null ||
                state.value.closing || current?.stopping?.get() != false) return null
            val reply = exchange(VirtualDisplayCommand("capture"))
            return CaptureFrame(java.util.Base64.getDecoder().decode(reply.getValue("jpeg").jsonPrimitive.content),
                reply.getValue("width").jsonPrimitive.int, reply.getValue("height").jsonPrimitive.int,
                reply.getValue("protectedDisplay").jsonPrimitive.boolean)
        } finally { gate.unlock() }
    }
    fun stopFromUser(expected: VirtualDisplayState): Boolean {
        val instance = current ?: return false
        if (state.value != expected || expected.runId == null || instance.owner != expected.runId) return false
        if (!instance.stopping.compareAndSet(false, true)) return false
        stoppedByUser = expected.runId to expected.executionId
        requestStopInstance(instance)
        return true
    }
    fun launched(packageName: String) { mutable.value = mutable.value.copy(activePackageName = packageName) }
    fun publish(frame: CaptureFrame) { runCatching { onFrame?.invoke(frame) } }
    fun requestStop(runId: String? = null) {
        val expected = current ?: return
        if (runId != null && expected.owner != runId) return
        requestStopInstance(expected)
    }
    private fun requestStopInstance(expected: Instance) {
        expected.stopping.set(true)
        expected.connection?.requestStop()
        scope.launch { gate.withLock { closeLocked(expected) } }
    }
    suspend fun stop(runId: String? = null) {
        val expected = current ?: return
        if (runId != null && expected.owner != runId) return
        gate.withLock { closeLocked(expected) }
    }
    private suspend fun closeLocked(expected: Instance? = current) {
        if (current !== expected) return
        idle?.cancel(); idle = null
        val connection = expected?.connection
        if (connection != null) {
            mutable.value = mutable.value.copy(closing = true)
            withContext(NonCancellable) { connection.close() }
        }
        current = null
        mutable.value = VirtualDisplayState()
    }
}
