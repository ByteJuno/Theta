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

internal data class VirtualTouchEvent(
    val sequence: Long,
    val x1: Float,
    val y1: Float,
    val x2: Float = x1,
    val y2: Float = y1,
    val isSwipe: Boolean = false,
)

internal data class PresentOutcome(
    val moved: Boolean,
    val packageName: String?,
    val taskId: Int? = null,
    val code: String = if (moved) "OK" else "NOT_MOVED",
    val unknown: Boolean = false,
)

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
        val takeoverClaimed = AtomicBoolean()
        var operationApplied = false // Only accessed under gate.
    }
    @Volatile private var current: Instance? = null
    private var idle: Job? = null
    private var generation = 0L
    @Volatile private var stoppedByUser: Pair<String, String?>? = null
    private val touchSeq = java.util.concurrent.atomic.AtomicLong()
    private val mutableTouch = MutableStateFlow<VirtualTouchEvent?>(null)
    val touchEvent = mutableTouch.asStateFlow()
    private val mutableFrame = MutableStateFlow<CaptureFrame?>(null)
    val latestFrame = mutableFrame.asStateFlow()
    var onFrame: ((CaptureFrame) -> Unit)? = null
    val ready get() = transport.ready

    fun publishTouch(x1: Float, y1: Float, x2: Float = x1, y2: Float = y1, isSwipe: Boolean = false) {
        mutableTouch.value = VirtualTouchEvent(
            sequence = touchSeq.incrementAndGet(),
            x1 = x1.coerceIn(0f, 1f),
            y1 = y1.coerceIn(0f, 1f),
            x2 = x2.coerceIn(0f, 1f),
            y2 = y2.coerceIn(0f, 1f),
            isSwipe = isSwipe,
        )
    }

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
            // Execution registration may finish after the display was allocated. Never
            // transfer ownership of an already bound display to another execution.
            val previous = mutable.value
            mutable.value = previous.copy(failure = null, executionId = previous.executionId ?: executionId(runId))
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
            // Never hold the command gate waiting for the first image of an empty display.
            if (state.value.activePackageName == null) return null
            val reply = exchange(VirtualDisplayCommand("capture", buildJsonObject { put("preview", 1) }))
            val frame = CaptureFrame(java.util.Base64.getDecoder().decode(reply.getValue("jpeg").jsonPrimitive.content),
                reply.getValue("width").jsonPrimitive.int, reply.getValue("height").jsonPrimitive.int,
                reply.getValue("protectedDisplay").jsonPrimitive.boolean)
            mutableFrame.value = frame
            return frame
        } finally { gate.unlock() }
    }
    fun stopFromUser(expected: VirtualDisplayState): Boolean {
        val instance = current ?: return false
        if (state.value != expected || expected.runId == null || instance.owner != expected.runId) return false
        if (!instance.takeoverClaimed.compareAndSet(false, true)) return false
        if (!instance.stopping.compareAndSet(false, true)) return false
        stoppedByUser = expected.runId to expected.executionId
        requestStopInstance(instance)
        return true
    }
    fun claimUserTakeover(expected: VirtualDisplayState): Boolean {
        val instance = current ?: return false
        if (state.value != expected || expected.runId == null || instance.owner != expected.runId) return false
        if (instance.stopping.get()) return false
        if (!instance.takeoverClaimed.compareAndSet(false, true)) return false
        stoppedByUser = expected.runId to expected.executionId
        return true
    }
    suspend fun finishUserTakeover(expected: VirtualDisplayState): PresentOutcome? = gate.withLock {
        val instance = current ?: return@withLock null
        if (instance.owner != expected.runId || state.value.generation != expected.generation) return@withLock null
        moveAndCloseLocked(instance)
    }
    suspend fun presentToMain(runId: String? = null): PresentOutcome = gate.withLock {
        val instance = current ?: return@withLock PresentOutcome(false, null, code = "NO_DISPLAY")
        if (runId != null && instance.owner != runId) {
            return@withLock PresentOutcome(false, null, code = "DIFFERENT_RUN")
        }
        moveAndCloseLocked(instance)
    }

    private suspend fun moveAndCloseLocked(instance: Instance): PresentOutcome {
        val pkg = state.value.activePackageName
        val unknown = PresentOutcome(false, pkg, code = "MOVE_UNKNOWN", unknown = true)
        try {
            if (instance.stopping.get() || state.value.displayId == null) return unknown
            val reply = withTimeoutOrNull(2_500L) {
                exchange(VirtualDisplayCommand("move_to_main", buildJsonObject {
                    pkg?.let { put("packageName", it) }
                }))
            } ?: return unknown
            val moved = reply["moved"]?.jsonPrimitive?.booleanOrNull ?: return unknown
            val taskId = reply["taskId"]?.jsonPrimitive?.intOrNull
            val code = reply["code"]?.jsonPrimitive?.contentOrNull ?: if (moved) "OK" else "NOT_MOVED"
            return PresentOutcome(moved, pkg, taskId, code)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing response does not prove Android did not move the task.
            return unknown
        } finally {
            instance.stopping.set(true)
            instance.connection?.requestStop()
            closeLocked(instance)
        }
    }
    suspend fun injectUserTap(expectedGeneration: Long, normX: Float, normY: Float, longPress: Boolean): Boolean {
        val locked = withTimeoutOrNull(1_500L) {
            gate.withLock {
                if (state.value.generation != expectedGeneration || state.value.displayId == null ||
                    state.value.closing || current?.stopping?.get() != false) return@withLock false
                val nx = normX.coerceIn(0f, 1f)
                val ny = normY.coerceIn(0f, 1f)
                val x = (nx * (size.width - 1)).toInt().coerceIn(0, size.width - 1)
                val y = (ny * (size.height - 1)).toInt().coerceIn(0, size.height - 1)
                publishTouch(nx, ny, isSwipe = false)
                val op = if (longPress) "long_press" else "tap"
                val args = buildJsonObject {
                    put("x", x); put("y", y)
                    if (longPress) put("durationMs", 650)
                }
                runCatching { exchange(VirtualDisplayCommand(op, args)) }.isSuccess
            }
        }
        return locked == true
    }
    suspend fun injectUserSwipe(
        expectedGeneration: Long,
        normX1: Float,
        normY1: Float,
        normX2: Float,
        normY2: Float,
        durationMs: Int,
    ): Boolean {
        val locked = withTimeoutOrNull(1_500L) {
            gate.withLock {
                if (state.value.generation != expectedGeneration || state.value.displayId == null ||
                    state.value.closing || current?.stopping?.get() != false) return@withLock false
                val nx1 = normX1.coerceIn(0f, 1f)
                val ny1 = normY1.coerceIn(0f, 1f)
                val nx2 = normX2.coerceIn(0f, 1f)
                val ny2 = normY2.coerceIn(0f, 1f)
                val x1 = (nx1 * (size.width - 1)).toInt().coerceIn(0, size.width - 1)
                val y1 = (ny1 * (size.height - 1)).toInt().coerceIn(0, size.height - 1)
                val x2 = (nx2 * (size.width - 1)).toInt().coerceIn(0, size.width - 1)
                val y2 = (ny2 * (size.height - 1)).toInt().coerceIn(0, size.height - 1)
                publishTouch(nx1, ny1, nx2, ny2, isSwipe = true)
                val args = buildJsonObject {
                    put("x1", x1); put("y1", y1); put("x2", x2); put("y2", y2)
                    put("durationMs", durationMs.coerceIn(180, 900))
                }
                runCatching { exchange(VirtualDisplayCommand("swipe", args)) }.isSuccess
            }
        }
        return locked == true
    }
    // A reused display can now contain a different app. Invalidate even A -> B -> A gestures.
    fun launched(packageName: String) {
        val previous = mutable.value.activePackageName
        if (previous == packageName) return
        // Empty displays have no app frame to invalidate; keep the initial preview subscription.
        if (previous == null) {
            mutable.value = mutable.value.copy(activePackageName = packageName)
            return
        }
        mutableFrame.value = null
        mutableTouch.value = null
        mutable.value = mutable.value.copy(activePackageName = packageName, generation = ++generation)
    }
    fun publish(frame: CaptureFrame) {
        mutableFrame.value = frame
        runCatching { onFrame?.invoke(frame) }
    }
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
        mutableTouch.value = null
        mutableFrame.value = null
        mutable.value = VirtualDisplayState()
    }
}
