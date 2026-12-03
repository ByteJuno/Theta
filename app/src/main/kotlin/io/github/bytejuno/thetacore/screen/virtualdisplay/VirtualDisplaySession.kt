package io.github.bytejuno.thetacore.screen.virtualdisplay

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicBoolean

internal data class VirtualDisplayState(val displayId: Int? = null, val activePackageName: String? = null,
    val closing: Boolean = false, val failure: String? = null, val generation: Long = 0)

internal class VirtualDisplaySession(
    private val transport: VirtualDisplayTransport,
    val size: VirtualDisplaySize = VirtualDisplaySize(),
    private val scope: CoroutineScope,
    private val idleMs: Long = 60_000,
) {
    private val gate = Mutex()
    private val mutable = MutableStateFlow(VirtualDisplayState())
    val state = mutable.asStateFlow()
    @Volatile private var connection: VirtualDisplayConnection? = null
    @Volatile private var owner: String? = null
    private val stopping = AtomicBoolean()
    private var idle: Job? = null
    private var generation = 0L
    var onFrame: ((CaptureFrame) -> Unit)? = null
    val ready get() = transport.ready

    /** Holds one display for the full controller operation, including observation and after-action. */
    suspend fun <T> use(runId: String, block: suspend (Int) -> T): T = gate.withLock {
        idle?.cancel(); idle = null
        try {
            if (owner != null && owner != runId) closeLocked()
            if (connection == null) {
                stopping.set(false)
                if (!transport.ready) throw VirtualDisplayFailure("ROOT_NOT_CONFIRMED")
                owner = runId
                connection = transport.open()
                if (stopping.get()) throw VirtualDisplayFailure("SESSION_STOPPED")
                val reply = exchange(VirtualDisplayCommand("create", buildJsonObject {
                    put("width", size.width); put("height", size.height); put("dpi", size.dpi)
                }))
                val id = reply["displayId"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
                    ?: throw VirtualDisplayFailure("INVALID_DISPLAY")
                mutable.value = VirtualDisplayState(displayId = id, generation = ++generation)
            }
            if (stopping.get()) throw VirtualDisplayFailure("SESSION_STOPPED")
            block(requireNotNull(state.value.displayId))
        } catch (error: Throwable) {
            withContext(NonCancellable) { closeLocked() }
            if (error is VirtualDisplayFailure) mutable.value = VirtualDisplayState(failure = error.code)
            throw error
        } finally {
            if (connection != null) {
                val expected = generation
                idle = scope.launch {
                    delay(idleMs)
                    gate.withLock { if (expected == generation) closeLocked() }
                }
            }
        }
    }

    /** Must be called inside use; failure never triggers a replay on a different display. */
    suspend fun exchange(command: VirtualDisplayCommand): JsonObject {
        if (stopping.get()) throw VirtualDisplayFailure("SESSION_STOPPED")
        val reply = try { requireNotNull(connection).exchange(command, size) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: VirtualDisplayFailure) { throw failure }
        catch (_: Exception) { throw VirtualDisplayFailure("CHANNEL_LOST", command.writes) }
        if (reply["ok"]?.jsonPrimitive?.booleanOrNull != true) {
            val code = reply["code"]?.jsonPrimitive?.contentOrNull?.takeIf { it.matches(Regex("[A-Z_]{1,64}")) } ?: "INVALID_REPLY"
            throw VirtualDisplayFailure(code, command.writes && reply["started"]?.jsonPrimitive?.booleanOrNull != false)
        }
        return reply
    }
    fun launched(packageName: String) { mutable.value = mutable.value.copy(activePackageName = packageName) }
    fun publish(frame: CaptureFrame) { runCatching { onFrame?.invoke(frame) } }
    fun requestStop(runId: String? = null) {
        if (runId != null && owner != runId) return
        stopping.set(true); connection?.requestStop()
        val expected = connection
        scope.launch { gate.withLock { if (connection === expected) closeLocked() } }
    }
    suspend fun stop(runId: String? = null) = gate.withLock {
        if (runId == null || owner == runId) closeLocked()
    }
    private suspend fun closeLocked() {
        idle?.cancel(); idle = null
        val current = connection
        if (current != null) {
            mutable.value = mutable.value.copy(closing = true)
            withContext(NonCancellable) { current.close() }
        }
        connection = null; owner = null
        mutable.value = VirtualDisplayState()
    }
}
