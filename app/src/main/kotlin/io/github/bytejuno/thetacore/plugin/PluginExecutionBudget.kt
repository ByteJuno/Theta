package io.github.bytejuno.thetacore.plugin

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/**
 * Process-shared admission, independent of PluginWorker. No admission queue and no unbounded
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
    // Queue coroutine continuations of already admitted leases, never new invocations. A
    // suspended SDK bridge must free its thread as well as its execution permit for children.
    private val workers = ThreadPoolExecutor(processSlots, processSlots, 30, TimeUnit.SECONDS,
        LinkedBlockingQueue(), factory("execution"), ThreadPoolExecutor.AbortPolicy()).apply {
        allowCoreThreadTimeOut(true)
    }
    private val dispatcher = workers.asCoroutineDispatcher()
    private val cancels = ThreadPoolExecutor(0, cancellationThreads, 30, TimeUnit.SECONDS,
        SynchronousQueue(), factory("cancellation"), ThreadPoolExecutor.AbortPolicy())
    private val clock = ScheduledThreadPoolExecutor(1, factory("deadline")).apply {
        removeOnCancelPolicy = true
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }
    private val active = mutableSetOf<Lease>()
    private var closed = false
    private var slotReleaseSignal = CompletableDeferred<Unit>()
    // Event-driven retry for cancellation handoffs while cancellation threads unwind.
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
        internal var delegating = false
        internal var childWaiters = 0
        internal var runningSegments = 0
        internal val continuations = ArrayDeque<Runnable>()
        suspend fun <T> withChildren(action: suspend () -> T): T {
            synchronized(lock) {
                check(this in active && !executionExited)
                // Bound retained ancestors too. Exhaustion fails explicitly instead of
                // waiting for a descendant which needs its ancestor to return.
                if (childWaiters == 0) {
                    check(active.count { it.childWaiters > 0 } < processSlots * 8) { "Subagent nesting capacity unavailable" }
                }
                childWaiters++
            }
            try {
                return action()
            } finally {
                // The tracked dispatcher reacquires admission before ANY plugin continuation,
                // including cancellation/finally, runs. Sibling bridge calls share this lease.
                synchronized(lock) { childWaiters-- }
            }
        }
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
            lease.pendingAction = null
            // Job completion can become observable before all invokeOnCompletion handlers
            // return. Track dispatched segments as well as structured Job completion.
            var segments = 0
            var completed = false
            fun finishSegment() = synchronized(lock) {
                if (completed && segments == 0) {
                    lease.executionExited = true
                    releaseIfFinished(lease)
                }
            }
            val trackedDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    synchronized(lock) {
                        segments++
                        lease.continuations.addLast(Runnable {
                            try { block.run() }
                            finally {
                                synchronized(lock) {
                                    segments--
                                    lease.runningSegments--
                                    finishSegment()
                                    if (lease in active && lease.runningSegments == 0 && lease.childWaiters > 0) {
                                        lease.delegating = true
                                        signalCapacity()
                                    }
                                }
                            }
                        })
                        pumpContinuations()
                    }
                }
            }
            val task = CoroutineScope(lease.execution + trackedDispatcher + SubagentCapacity(lease)).launch {
                if (synchronized(lock) { !lease.cancelRequested }) action()
            }
            task.invokeOnCompletion {
                // Completion handlers are plugin code too; actual exit is recorded only
                // after structured children and the execution completion handlers return.
                val completeNormally = synchronized(lock) { !lease.cancelRequested }
                if (completeNormally) try { lease.execution.complete() } catch (_: Throwable) { }
                synchronized(lock) {
                    completed = true
                    finishSegment()
                }
            }
        }
    }

    /** Only already admitted plugin continuations queue here. Host child orchestration uses
     * a separate dispatcher, so a suspended ancestor retains its exit barrier but not a slot.
     * Each resuming sibling must reacquire the shared lease before executing plugin code. */
    private fun pumpContinuations() {
        active.forEach { lease ->
            if (lease.continuations.isEmpty()) return@forEach
            if (lease.delegating) {
                if (!hasCapacity(lease.pluginId)) return@forEach
                lease.delegating = false
            }
            while (lease.continuations.isNotEmpty()) {
                lease.runningSegments++
                dispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, lease.continuations.removeFirst())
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
        active.count { !it.hostOrchestration && !it.delegating } < processSlots &&
            active.count { !it.hostOrchestration && !it.delegating && it.pluginId == pluginId } < perPluginSlots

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
        // Do not complete/cancel execution here: Job callbacks can be arbitrary plugin code,
        // and must never execute while the host admission gate is held.
        lease.ownerChild.complete()
        lease.onExit()
        lease.actualExited.complete(Unit)
        signalCapacity()
        finishShutdownIfEmpty()
    }

    /** Admission closes immediately; retained slots/pending cancellations continue draining. */
    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            slotReleaseSignal.complete(Unit)
            active.toList().forEach { it.cancel() }
            pumpExecution()
            finishShutdownIfEmpty()
        }
    }

    private fun signalCapacity() {
        val released = slotReleaseSignal
        slotReleaseSignal = CompletableDeferred()
        pumpContinuations()
        released.complete(Unit)
    }

    private fun finishShutdownIfEmpty() {
        if (closed && active.isEmpty()) {
            workers.shutdown() // Cancellation cleanup must retain its dispatcher until actual exit.
            cancels.shutdown()
            clock.shutdown()
        }
    }
}
