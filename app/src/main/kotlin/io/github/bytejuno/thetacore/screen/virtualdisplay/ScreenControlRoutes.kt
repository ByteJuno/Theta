package io.github.bytejuno.thetacore.screen.virtualdisplay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Most recent main-screen operation wins. List equality preserves changes of order in StateFlow. */
internal data class ScreenControlTargets(
    val main: List<String> = emptyList(),
    val virtual: Set<String> = emptySet(),
) {
    fun excluding(id: String) = ScreenControlTargets(main - id, virtual - id)
}

/** Only admitted chat executions own an indicator. A display may remain allocated after a switch. */
internal class ScreenControlRoutes {
    private val executions = mutableMapOf<String, String>()
    private val mutable = MutableStateFlow(ScreenControlTargets())
    val active = mutable.asStateFlow()

    @Synchronized fun executionId(runId: String): String? = executions[runId]

    @Synchronized fun bind(runId: String, executionId: String) {
        val previous = executions.put(runId, executionId)
        if (previous != null && previous != executionId) mutable.value = mutable.value.excluding(previous)
    }

    @Synchronized fun routed(runId: String, display: RequestedDisplay) {
        val execution = executions[runId] ?: return
        val current = mutable.value
        mutable.value = when (display) {
            RequestedDisplay.MAIN -> ScreenControlTargets((current.main - execution) + execution, current.virtual - execution)
            RequestedDisplay.VIRTUAL -> ScreenControlTargets(current.main - execution, current.virtual + execution)
            RequestedDisplay.AUTO -> return
        }
    }

    @Synchronized fun finish(runId: String) {
        val execution = executions.remove(runId) ?: return
        mutable.value = mutable.value.excluding(execution)
    }
}

internal fun VirtualDisplayState.activeFor(routes: ScreenControlTargets): Boolean =
    displayId != null && !closing && (executionId == null || executionId in routes.virtual)
