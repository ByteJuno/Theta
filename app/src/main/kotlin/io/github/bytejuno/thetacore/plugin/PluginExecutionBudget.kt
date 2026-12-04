package io.github.bytejuno.thetacore.plugin

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-shared admission, independent of PluginWorker. No execution queue and no unbounded
 * cancellation threads. Timeout is a logical outcome, not a sandbox or a thread kill.
 * Only trusted, short host state transitions may be supplied as callbacks/timer actions.
 */
internal class PluginExecutionBudget(
    private val processSlots: Int = 8,
    private val perPluginSlots: Int = 2,
    cancellationThreads: Int = 2,
) : AutoCloseable, InvocationClock {
    init { require(processSlots > 0 && perPluginSlots > 0 && cancellationThreads > 0) }
    // Shared only by short host-memory transitions in the entry/invocation controllers.
    internal val gate = Any()
    private val lock get() = gate
    private val sequence = AtomicInteger()
    private fun factory(kind: String) = java.util.concurrent.ThreadFactory { action ->
        Thread(action, "theta-$kind-${sequence.incrementAndGet()}").apply { isDaemon = true }
    }
    private val workers = ThreadPoolExecutor(0, processSlots, 30, TimeUnit.SECONDS,
        SynchronousQueue(), factory("execution"), ThreadPoolExecutor.AbortPolicy())
    private val cancels = ThreadPoolExecutor(0, cancellationThreads, 30, TimeUnit.SECONDS,
        SynchronousQueue(), factory("cancellation"), ThreadPoolExecutor.AbortPolicy())
    private val clock = ScheduledThreadPoolExecutor(1, factory("deadline")).apply {
        removeOnCancelPolicy = true
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }
    private val active = mutableSetOf<Lease>()
    private var closed = false
    private var slotReleaseSignal = CompletableDeferred<Unit>()
    // Event-driven: only a rejected handoff (threads still busy/unwinding) arms a retry.
    // Pending handoffs retain their reserved slots; this is not an admission queue.
    private var retryArmed = false

    internal inner class Lease(
        val pluginId: String,
        val execution: kotlinx.coroutines.CompletableJob,
        val ownerChild: kotlinx.coroutines.CompletableJob,
        val onCancel: () -> Unit,
        val onExit: () -> Unit,
        val hostOrchestration: Boolean = false,
    ) {
        val actualExited = CompletableDeferred<Unit>()
        val cancellationDelivered = CompletableDeferred<Unit>()
        internal var submitted = false
        internal var pendingAction: (suspend CoroutineScope.() -> Unit)? = null
        internal var executionExited = false
        /** Release a reservation that never entered the executor. */
        fun abandon() = synchronized(lock) {
            check(!submitted)
            executionExited = true
            releaseIfFinished(this)
        }
        internal var cancelRequested = false
        internal var cancelRunning = false
        internal var cancelDelivered = false
        /** Safe on Main/owner cancellation: records a request; never calls Job.cancel inline. */
        fun cancel() {
            synchronized(lock) {
                if (this !in active || cancelRequested) return
                cancelRequested = true
                onCancel()
                pumpCancellation()
            }
        }
    }

    /** Null means immediate rejection (closed, stopped owner or exhausted process/plugin slots). */
    @OptIn(InternalCoroutinesApi::class)
    fun submit(
        pluginId: String,
        owner: CoroutineScope,
        onCancel: () -> Unit,
        onExit: () -> Unit,
        action: suspend CoroutineScope.() -> Unit,
    ): Lease? = synchronized(lock) {
        val lease = reserve(pluginId, owner, onCancel, onExit) ?: return null
        if (commit(lease, action)) lease else null
    }

    @OptIn(InternalCoroutinesApi::class)
    fun reserve(pluginId: String, owner: CoroutineScope, onCancel: () -> Unit, onExit: () -> Unit): Lease? =
        reserveInternal(pluginId, owner, onCancel, onExit, false)

    /** Only concrete host delegation tools use this path; no arbitrary plugin body runs here. */
    fun reserveHostOrchestration(pluginId: String, owner: CoroutineScope, onCancel: () -> Unit, onExit: () -> Unit): Lease? =
        reserveInternal(pluginId, owner, onCancel, onExit, true)

    @OptIn(InternalCoroutinesApi::class)
    private fun reserveInternal(pluginId: String, owner: CoroutineScope, onCancel: () -> Unit, onExit: () -> Unit,
        hostOrchestration: Boolean): Lease? = synchronized(lock) {
        val ownerJob = requireNotNull(owner.coroutineContext[Job]) { "Owner scope requires a Job" }
        if (closed || !ownerJob.isActive || (!hostOrchestration && !hasCapacity(pluginId))) return null
        // Only the host bridge is parented to owner. Direct parenting of the execution job would
        // run arbitrary plugin cancellation handlers on the thread calling owner.cancel().
        val bridge = Job(ownerJob)
        val lease = Lease(pluginId, Job(), bridge, onCancel, onExit, hostOrchestration)
        active += lease
        // Keep the owner subtree incomplete until actual exit, even after owner cancellation.
        // This host-only waiter never receives plugin code or its cancellation handlers.
        CoroutineScope(bridge + Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { lease.actualExited.await() }
        }
        bridge.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
            if (cause != null) lease.cancel()
        }
        lease
    }

    /** False is trusted proof the worker was not submitted. Uses the SAME reserved slot. */
    fun commit(lease: Lease, action: suspend CoroutineScope.() -> Unit): Boolean = synchronized(lock) {
        check(!lease.submitted)
        if (lease !in active || closed || lease.cancelRequested) {
            lease.executionExited = true
            releaseIfFinished(lease)
            return false
        }
        lease.submitted = true
        lease.pendingAction = action
        pumpExecution()
        true
    }

    private fun pumpExecution(): Unit = synchronized(lock) {
        active.toList().forEach { lease ->
            val action = lease.pendingAction ?: return@forEach
            if (closed || lease.cancelRequested) {
                lease.pendingAction = null
                lease.executionExited = true
                releaseIfFinished(lease)
                return@forEach
            }
            if (lease.hostOrchestration) {
                lease.pendingAction = null
                val task = CoroutineScope(lease.execution + Dispatchers.Default).launch {
                    if (synchronized(lock) { !lease.cancelRequested }) action()
                }
                task.invokeOnCompletion {
                    lease.execution.complete()
                    synchronized(lock) {
                        lease.executionExited = true
                        releaseIfFinished(lease)
                    }
                }
                return@forEach
            }
            try {
                workers.execute {
                    try {
                        runBlocking(lease.execution) {
                            if (synchronized(lock) { !lease.cancelRequested }) action()
                        }
                    } catch (_: Throwable) {
                        // Actions own sanitized logical outcomes; cancellation can escape runBlocking.
                    } finally {
                        // Completion handlers are plugin code too; keep them on this worker.
                        val completeNormally = synchronized(lock) { !lease.cancelRequested }
                        if (completeNormally) try { lease.execution.complete() } catch (_: Throwable) { }
                        synchronized(lock) {
                            lease.executionExited = true
                            releaseIfFinished(lease)
                        }
                    }
                }
                lease.pendingAction = null
            } catch (_: RejectedExecutionException) {
                // A released worker may not have returned to SynchronousQueue yet. Keep this
                // admitted action and its durable claim; retry only the unsubmitted handoff.
                armRetry()
            }
        }
    }

    /** Timers run host-only transitions on an independent thread, never plugin callbacks. */
    fun schedule(delayMillis: Long, action: () -> Unit): java.util.concurrent.ScheduledFuture<*>? =
        synchronized(lock) {
            if (closed) null else clock.schedule({ action() }, delayMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
        }

    fun occupiedSlots(): Int = synchronized(lock) { active.size }

    fun isClosed(): Boolean = synchronized(lock) { closed }

    private fun hasCapacity(pluginId: String) =
        active.count { !it.hostOrchestration } < processSlots &&
            active.count { !it.hostOrchestration && it.pluginId == pluginId } < perPluginSlots

    /** Observe admission without reserving a slot or missing a concurrent release. */
    suspend fun awaitCapacity(pluginId: String): Boolean {
        while (true) {
            val release = synchronized(lock) {
                if (closed) return false
                if (hasCapacity(pluginId)) return true
                slotReleaseSignal
            }
            release.await()
        }
    }

    /** Completes the next time any active slot is released (or immediately if closed). */
    fun nextSlotRelease(): Deferred<Unit> = synchronized(lock) {
        if (closed) CompletableDeferred(Unit) else slotReleaseSignal
    }

    override fun nowNanos() = System.nanoTime()
    override fun elapsedRealtimeNanos() = nowNanos()
    override fun arm(delayMillis: Long, action: () -> Unit): () -> Unit {
        val future = schedule(delayMillis, action)
        return { future?.cancel(false) }
    }

    private fun pumpCancellation(): Unit = synchronized(lock) {
        active.toList().forEach { lease ->
            if (!lease.cancelRequested || lease.cancelRunning || lease.cancelDelivered) return@forEach
            lease.cancelRunning = true
            try {
                cancels.execute {
                    try { lease.execution.cancel() } catch (_: Throwable) { /* plugin handler */ }
                    finally {
                        synchronized(lock) {
                            lease.cancelRunning = false
                            lease.cancelDelivered = true
                            releaseIfFinished(lease)
                            pumpCancellation()
                        }
                        lease.cancellationDelivered.complete(Unit)
                    }
                }
            } catch (_: RejectedExecutionException) {
                lease.cancelRunning = false // Retain pending request; bounded by active slots.
                armRetry()
            }
        }
    }

    private fun armRetry() {
        if (retryArmed) return
        try {
            clock.schedule(Runnable {
                synchronized(lock) { retryArmed = false }
                pumpExecution()
                pumpCancellation()
            }, 5, TimeUnit.MILLISECONDS)
            retryArmed = true
        } catch (_: RejectedExecutionException) {
            // The clock stops only after every lease, including pending cancellations, released.
        }
    }

    private fun releaseIfFinished(lease: Lease) {
        if (!lease.executionExited || lease.cancelRunning ||
            (lease.cancelRequested && !lease.cancelDelivered)) return
        if (!active.remove(lease)) return
        val releasedSignal = slotReleaseSignal
        slotReleaseSignal = CompletableDeferred()
        // Do not complete/cancel execution here: Job callbacks can be arbitrary plugin code,
        // and must never execute while the host admission gate is held.
        lease.ownerChild.complete()
        lease.onExit()
        lease.actualExited.complete(Unit)
        releasedSignal.complete(Unit)
        finishShutdownIfEmpty()
    }

    /** Admission closes immediately; retained slots/pending cancellations continue draining. */
    override fun close() = synchronized(lock) {
        if (closed) return
        closed = true
        slotReleaseSignal.complete(Unit)
        active.toList().forEach { it.cancel() }
        pumpExecution()
        workers.shutdown() // Never shutdownNow: interruption is not proof of actual exit.
        finishShutdownIfEmpty()
    }

    private fun finishShutdownIfEmpty() {
        if (closed && active.isEmpty()) {
            cancels.shutdown()
            clock.shutdown()
        }
    }
}
