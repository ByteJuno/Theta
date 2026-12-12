package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.Status

// Session admission and history loading also run on the plain JVM, without Android framework stubs.
internal fun timelineNowMillis(): Long = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

/** In-memory, monotonic observations from the existing status ticker. Do not fabricate
 * timings for restored calls or fast calls whose RUNNING state was never observed. */
internal data class TimelineTiming(
    val runId: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val starts: Map<String, Long> = emptyMap(),
    val durations: Map<String, Long> = emptyMap(),
) {
    fun observe(records: Collection<InvocationRecord>, now: Long): TimelineTiming {
        if (endedAt != null || now < startedAt) return this
        var result = this
        for (record in records) {
            if (record.input.runId != runId) continue
            val id = record.callId
            val start = result.starts[id]
            if (record.state == Status.RUNNING && start == null && id !in result.durations) {
                result = result.copy(starts = result.starts + (id to now))
            } else if (record.state.terminal && start != null && now >= start) {
                result = result.copy(starts = result.starts - id, durations = result.durations + (id to now - start))
            }
        }
        return result
    }
}
