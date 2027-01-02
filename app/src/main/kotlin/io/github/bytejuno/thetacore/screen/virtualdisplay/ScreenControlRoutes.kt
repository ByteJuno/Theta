package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class ScreenPause { PAUSING, PAUSED }

/** Most recent main-screen operation wins. List equality preserves changes of order in StateFlow. */
internal data class ScreenControlTargets(
    val main: List<String> = emptyList(),
    val virtual: Set<String> = emptySet(),
    val pauses: Map<String, ScreenPause> = emptyMap(),
) {
    fun excluding(id: String) = copy(main = main - id, virtual = virtual - id, pauses = pauses - id)
}

/** Only admitted chat executions own an indicator. A display may remain allocated after a switch. */
internal class ScreenControlRoutes {
    private val executions = mutableMapOf<String, String>()
    // In-flight tools never wait under the exclusive screen resource. Only the run loop waits.
    private class Control {
        var needsObservation = false
        var observed = false
        var returnToChat = false
    }
    // Each admission is tied to the execution that actually began the action, even if
    // the same run is rebound during an approval or after cancellation.
    class Action(val runId: String, val execution: String?) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Action>
    }
    private val inFlight = mutableSetOf<Action>()
    private val controls = mutableMapOf<String, Control>()
    private val mutable = MutableStateFlow(ScreenControlTargets())
    val active = mutable.asStateFlow()

    @Synchronized fun executionId(runId: String): String? = executions[runId]

    @Synchronized fun bind(runId: String, executionId: String) {
        val previous = executions.put(runId, executionId)
        if (previous != null && previous != executionId) {
            controls.remove(previous)
            mutable.value = mutable.value.excluding(previous)
        }
        if (executionId !in controls) controls[executionId] = Control()
    }

    @Synchronized fun routed(runId: String, display: RequestedDisplay): Boolean {
        val current = mutable.value
        if (display == RequestedDisplay.MAIN && current.pauses.isNotEmpty()) return false
        val execution = executions[runId] ?: return true
        if (execution in current.pauses) return false
        if (display == RequestedDisplay.VIRTUAL) controls[execution]?.returnToChat = false
        mutable.value = when (display) {
            RequestedDisplay.MAIN -> current.copy(main = (current.main - execution) + execution, virtual = current.virtual - execution)
            RequestedDisplay.VIRTUAL -> current.excluding(execution).copy(virtual = current.virtual + execution)
            RequestedDisplay.AUTO -> return true
        }
        return true
    }

    /** Only an explicit click on the displayed execution can hand the physical screen to the user. */
    @Synchronized fun pause(execution: String): Boolean {
        val current = mutable.value
        if (execution !in current.main || current.pauses.isNotEmpty()) return false
        // Taking over the physical display invalidates every prior view of that display.
        current.main.forEach { id ->
            controls[id]?.apply {
                returnToChat = false
                needsObservation = true
                observed = false
            }
        }
        val phase = if (inFlight.isNotEmpty()) ScreenPause.PAUSING else ScreenPause.PAUSED
        mutable.value = current.copy(pauses = current.pauses + (execution to phase))
        return true
    }

    @Synchronized fun resume(execution: String): Boolean {
        val current = mutable.value
        if (current.pauses[execution] != ScreenPause.PAUSED) return false
        mutable.value = current.copy(pauses = current.pauses - execution)
        return true
    }

    suspend fun awaitRunning(execution: String) {
        if (execution !in active.value.pauses) return
        val next = active.first { execution !in it.pauses }
        if (execution !in next.main && execution !in next.virtual) throw CancellationException("Screen owner released")
    }

    // A read and a blind tap submitted in the same model response still use pre-pause coordinates.
    // Allow writes only once a fresh observation can actually enter a subsequent model request.
    @Synchronized fun beforeModel(execution: String) {
        val control = controls[execution] ?: return
        if (control.observed && execution !in mutable.value.pauses) control.needsObservation = false
    }

    @Synchronized fun needsObservation(runId: String): Boolean =
        controls[executions[runId]]?.needsObservation == true

    @Synchronized fun canDispatch(runId: String, writes: Boolean, action: Action? = null): Boolean {
        if (action != null && (action !in inFlight || action.runId != runId || action.execution != executions[runId])) return false
        return mutable.value.pauses.isEmpty() && (!writes || !needsObservation(runId))
    }

    @Synchronized fun beginAction(runId: String, writes: Boolean, execution: String? = executionId(runId)): Action? {
        if (execution != executions[runId] || !canDispatch(runId, writes)) return null
        return Action(runId, execution).also { inFlight.add(it) }
    }

    @Synchronized fun endAction(action: Action, observed: Boolean = false, appliedMainInput: Boolean = false) {
        if (!inFlight.remove(action)) return
        val current = mutable.value
        if (current.pauses.isEmpty() && executions[action.runId] == action.execution) {
            if (observed) controls[action.execution]?.observed = true
            if (appliedMainInput && action.execution in current.main) controls[action.execution]?.returnToChat = true
        }
        val owner = current.pauses.keys.singleOrNull() ?: return
        if (inFlight.isEmpty() && current.pauses[owner] == ScreenPause.PAUSING) {
            mutable.value = current.copy(pauses = mapOf(owner to ScreenPause.PAUSED))
        }
    }

    /** Present-to-user deliberately leaves the app on the physical display. */
    @Synchronized fun handOffToUser(runId: String) {
        controls[executions[runId]]?.returnToChat = false
    }

    // The owner gate still blocks the next queued turn from running at this point.
    @Synchronized fun deferReturn(execution: String) {
        controls[execution]?.returnToChat = true
    }

    class Released(val returnToChat: Boolean)

    fun finish(runId: String, expected: String? = null) = release(runId, expected) != null

    @Synchronized fun release(runId: String, expected: String?): Released? {
        val execution = executions[runId] ?: return null
        if (expected != null && expected != execution) return null
        executions.remove(runId)
        val control = controls.remove(execution)
        val current = mutable.value
        val returnToChat = control?.returnToChat == true && current.main.all { it == execution } &&
            execution !in current.virtual && current.pauses.isEmpty() && inFlight.isEmpty()
        mutable.value = current.excluding(execution)
        return Released(returnToChat)
    }
}

internal fun VirtualDisplayState.activeFor(routes: ScreenControlTargets): Boolean =
    displayId != null && !closing && (executionId == null || executionId in routes.virtual)

internal fun screenHandoffResult() = ToolResult(
    "Main-screen control was paused. After resume, call screen_observe and wait for its result before planning new input.",
    structured = buildJsonObject { put("code", "SCREEN_REOBSERVE_REQUIRED") },
    isError = true, effect = ToolEffect.NONE,
)
