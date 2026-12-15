package io.github.bytejuno.thetacore.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class CallOutcome { RUNNING, OK, ERROR, CANCELLED, UNKNOWN }

internal data class McpCallRow(
    val sequence: Long,
    val connection: String?, // null for the built-in server
    val tool: String?, // null for unrecognized incoming tool names
    val started: Long,
    val outcome: CallOutcome = CallOutcome.RUNNING,
    val durationMs: Long? = null,
)

/** Ephemeral diagnostics. Never accept call arguments, response bodies or error messages here. */
internal class McpCalls(
    private val now: () -> Long = System::currentTimeMillis,
    private val ticks: () -> Long = System::nanoTime,
) {
    private val mutableRows = MutableStateFlow<List<McpCallRow>>(emptyList())
    val rows = mutableRows.asStateFlow()
    private var sequence = 0L
    private val owners = mutableMapOf<String, Any>()

    @Synchronized fun connect(id: String): McpCallSource {
        val generation = Any()
        owners[id] = generation
        return McpCallSource(this, id, generation)
    }

    @Synchronized fun disconnect(id: String, forget: Boolean = false) {
        owners.remove(id)
        if (forget) mutableRows.value = mutableRows.value.filterNot { it.connection == id }
    }

    @Synchronized fun clear() { mutableRows.value = emptyList() }
    @Synchronized fun expire() {
        val time = now()
        mutableRows.value = mutableRows.value.filter { time - it.started in 0L until DAY }
    }

    @Synchronized private fun begin(source: McpCallSource?, name: String?): Long? {
        if (source != null && owners[source.id] !== source.generation) return null
        expire()
        val row = McpCallRow(++sequence, source?.id, name, now())
        mutableRows.value = listOf(row) + mutableRows.value.take(LIMIT - 1)
        return row.sequence
    }

    @Synchronized private fun finish(id: Long, result: CallOutcome, start: Long) {
        // Updating only existing rows prevents a late completion from resurrecting cleared history.
        expire()
        val elapsed = ((ticks() - start) / 1_000_000L).coerceAtLeast(0L)
        mutableRows.value = mutableRows.value.map {
            if (it.sequence == id) it.copy(outcome = result, durationMs = elapsed) else it
        }
    }

    suspend fun <T> record(source: McpCallSource?, name: String?, isError: (T) -> Boolean, action: suspend () -> T): T {
        val id = begin(source, name) ?: return action()
        val start = ticks()
        var result = CallOutcome.UNKNOWN
        try {
            val value = action()
            result = if (isError(value)) CallOutcome.ERROR else CallOutcome.OK
            return value
        } catch (cancel: CancellationException) {
            result = CallOutcome.CANCELLED
            throw cancel
        } finally { finish(id, result, start) }
    }

    companion object {
        const val LIMIT = 200
        const val DAY = 86_400_000L
    }
}

internal class McpCallSource(val history: McpCalls, val id: String, val generation: Any)
