package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.agent.run.ChatModelRoute
import io.github.bytejuno.thetacore.provider.quickRoute
import kotlinx.coroutines.delay

internal data class PredictionOffer(val text: String, val session: String, val completed: String,
    val preferences: PredictionPreferences, val route: ChatModelRoute?) {
    fun isCurrent(config: PredictionPreferences, snapshot: ChatUiSnapshot): Boolean =
        config === preferences && config.enabled && session == snapshot.chat.sessionId &&
            completed == snapshot.chat.completedSpeechExecution && route == snapshot.models.catalog.quickRoute() &&
            snapshot.canPredict()
}

internal fun ChatUiSnapshot.canPredict(): Boolean = remote == null && quickChoice == null && !recoveryMode &&
    chat.sessionId != null && !chat.loading && !chat.active && !chat.pending && !chat.pendingUnattended &&
    chat.completedSpeechExecution != null && chat.result?.state == RunState.COMPLETED &&
    !chat.result.serverExecutionUnknown && chat.error == null && chat.character == null && chat.archivedTask == null &&
    !chat.compacting && !chat.showingOlder && chat.reconciliation == null && chat.recoveries.isEmpty() &&
    chat.interruptedGoal == null && chat.toolInputs.isEmpty() && chat.queued == null && chat.followUps.isEmpty() &&
    chat.pendingWakeups.isEmpty() && chat.records.values.none { it.pending != null || it.recoveryPending } &&
    !models.saving && !models.loading && draft.text.isEmpty() &&
    draft.images.isEmpty() && draft.documents.isEmpty() && !draft.importing && !draft.reviewing

@Composable
internal fun rememberInputPrediction(runtime: InputPredictions, snapshot: ChatUiSnapshot, visible: Boolean): PredictionOffer? {
    val config by runtime.preferences.collectAsState()
    if (!config.enabled) return null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = visible && lifecycle == Lifecycle.State.RESUMED
    val chat = snapshot.chat
    val session = chat.sessionId ?: return null
    val completed = chat.completedSpeechExecution
    val ready = foreground && snapshot.canPredict()
    val route = snapshot.models.catalog.quickRoute()
    var observed by remember(session, config, route) { mutableStateOf<String?>(null) }
    var suggestion by remember(session, config, route, completed) { mutableStateOf<PredictionOffer?>(null) }
    LaunchedEffect(session, config, route, foreground, chat.executionId, completed, ready) {
        if (chat.active) {
            observed = chat.executionId.takeIf { foreground }
        } else if (!foreground) {
            observed = null
        } else if (completed != null && observed == completed) {
            observed = null
            if (ready) {
                delay(350)
                suggestion = runtime.suggest(session, chat.messages, config)?.let {
                    PredictionOffer(it, session, completed, config, route)
                }
            }
        }
    }
    return suggestion.takeIf { ready }
}
