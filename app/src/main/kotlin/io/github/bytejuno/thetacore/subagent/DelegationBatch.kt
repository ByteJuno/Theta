package io.github.bytejuno.thetacore.subagent

import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

/** Only an individual worker is cancellable by the card. Its supervisor still produces a receipt. */
internal class DelegationBatch(val session: String, val call: String, val trackers: List<TaskProgress>) {
    private val workers = ConcurrentHashMap<Int, Job>()
    private val stopped = ConcurrentHashMap.newKeySet<Int>()
    private val started = System.nanoTime()
    internal fun remainingMs(now: Long, tracker: TaskProgress, limits: SubagentPreferences): Long {
        val total = limits.totalMinutes * 60_000L - (now - started) / 1_000_000L
        if (tracker.snapshot().stage == TaskStage.QUEUED) return total
        return minOf(total, limits.idleMinutes * 60_000L - (now - tracker.lastActivity) / 1_000_000L)
    }
    fun rows() = trackers.map { it.snapshot() }

    fun stop(index: Int): Boolean {
        val task = trackers.getOrNull(index) ?: return false
        if (!task.snapshot().active || !stopped.add(index)) return false
        workers[index]?.cancel()
        return true
    }

    suspend fun run(index: Int, limits: SubagentPreferences, execute: suspend () -> SubagentRunResult): SubagentRunResult = supervisorScope {
        val tracker = trackers[index]
        val worker = async(start = CoroutineStart.LAZY) { execute() }
        workers[index] = worker
        if (index in stopped) worker.cancel()
        val timeout = CompletableDeferred<String>()
        val watchdog = launch {
            while (isActive) {
                val now = System.nanoTime()
                val total = limits.totalMinutes * 60_000L - (now - started) / 1_000_000L
                val row = tracker.snapshot()
                val remaining = remainingMs(now, tracker, limits)
                if (remaining <= 0) {
                    timeout.complete(when {
                        row.stage == TaskStage.QUEUED -> "QUEUE_TIMEOUT"
                        total <= 0 -> "BATCH_TIMEOUT"
                        row.currentTool != null -> "TOOL_IDLE_TIMEOUT"
                        else -> "MODEL_IDLE_TIMEOUT"
                    })
                    worker.cancel()
                    break
                }
                delay(if (row.stage == TaskStage.QUEUED) minOf(remaining, 1000L) else remaining)
            }
        }
        try {
            tracker.finish(worker.await())
        } catch (e: CancellationException) {
            val result = tracker.interrupted(if (timeout.isCompleted) timeout.await() else "CANCELLED", timeout.isCompleted)
            currentCoroutineContext().ensureActive()
            result
        } catch (e: Exception) {
            // Preserve admission failures for single-call clients; isolate siblings in batches.
            if (trackers.size == 1) throw e
            currentCoroutineContext().ensureActive()
            tracker.interrupted("Child failed: ${e.javaClass.simpleName}", true)
        } finally {
            watchdog.cancel()
            workers.remove(index)
        }
    }
}
