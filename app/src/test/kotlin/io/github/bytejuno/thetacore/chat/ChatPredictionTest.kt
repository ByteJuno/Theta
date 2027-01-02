package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChatPredictionTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val catalog = ProviderCatalog(listOf(ConfiguredProvider(
        ProviderConnection("p", "Provider", "https://example.invalid"), listOf(EnabledModel("chat")))),
        ModelBindings(ModelRef("p", "chat")))
    private var chat by mutableStateOf(ChatState(sessionId = "s", loading = false))
    private var draft by mutableStateOf("")
    private var visible by mutableStateOf(true)
    private var offer: PredictionOffer? = null
    private val initial = PredictionPreferences(enabled = true)

    private fun snapshot(state: ChatState = chat) = ChatUiSnapshot(state, ModelSelectionState(catalog),
        ChatApprovalSettings(), ChatPersonaState(busy = false), "", ChatDraftSnapshot(draft, emptyList(), null), 0)

    private fun completed() = chat.copy(active = false, executionId = null, completedSpeechExecution = "run",
        result = RunResult(RunState.COMPLETED, "done", 1, 0), messages = listOf(
            message(Role.USER, textPart("Go for a walk")), message(Role.ASSISTANT, textPart("Try the riverside."))))

    private fun show(runtime: InputPredictions, body: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        var lifecycle: Lifecycle? = null
        try {
            controller.get().setContentView(ComposeView(controller.get()).apply { setContent {
                val current = rememberInputPrediction(runtime, snapshot(), visible)
                lifecycle = LocalLifecycleOwner.current.lifecycle
                SideEffect { offer = current }
            } })
            rule.waitForIdle()
            assertEquals(Lifecycle.State.RESUMED, lifecycle?.currentState)
            body()
        } finally { controller.pause().stop().destroy() }
    }

    private fun finish() {
        rule.runOnIdle { chat = chat.copy(active = true, executionId = "run") }
        rule.mainClock.advanceTimeBy(32)
        rule.waitForIdle()
        rule.runOnIdle { chat = completed() }
        rule.mainClock.advanceTimeBy(32)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(400)
    }

    @Test fun onlyNewForegroundCompletionPredictsAndClearingRestoresWithoutAnotherRequest() {
        var requests = 0
        val runtime = InputPredictions(initial, {}) { _, _, _ -> requests++; "What should I bring?" }
        show(runtime) {
            assertNull(offer)
            finish()
            rule.waitUntil(5000) { offer != null }
            assertEquals(1, requests)
            rule.runOnIdle { draft = "My own words" }
            rule.waitForIdle()
            assertNull(offer)
            rule.runOnIdle { draft = "" }
            rule.waitForIdle()
            assertEquals("What should I bring?", offer?.text)
            assertEquals(1, requests)
        }
    }

    @Test fun intermediateIdleRefreshDoesNotLoseTheCompletion() {
        val runtime = InputPredictions(initial, {}) { _, _, _ -> "Where next?" }
        show(runtime) {
            rule.runOnIdle { chat = chat.copy(active = true, executionId = "run") }
            rule.mainClock.advanceTimeBy(32)
            rule.waitForIdle()
            rule.runOnIdle { chat = chat.copy(active = false) }
            rule.mainClock.advanceTimeBy(32)
            rule.waitForIdle()
            rule.runOnIdle { chat = completed() }
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(432)
            rule.waitUntil(5000) { offer != null }
            assertEquals("Where next?", offer?.text)
        }
    }

    @Test fun openingCompletedHistoryDoesNotTriggerARequest() {
        chat = completed()
        var requests = 0
        show(InputPredictions(initial, {}) { _, _, _ -> requests++; "Unexpected" }) {
            rule.mainClock.advanceTimeBy(1000)
            rule.waitForIdle()
            assertNull(offer)
            assertEquals(0, requests)
        }
    }

    @Test fun navigatingAwayCancelsAnInflightPredictionAndLateResultCannotCrossSessions() {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val runtime = InputPredictions(initial, {}) { _, _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        show(runtime) {
            finish()
            rule.waitUntil(5000) { started.isCompleted }
            rule.runOnIdle { chat = ChatState(sessionId = "other", loading = false) }
            rule.waitForIdle()
            rule.waitUntil(5000) { cancelled.isCompleted }
            assertNull(offer)
        }
    }

    @Test fun hidingThePageCancelsAndDoesNotGenerateOnReturn() {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var requests = 0
        val runtime = InputPredictions(initial, {}) { _, _, _ ->
            requests++
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        show(runtime) {
            finish()
            rule.waitUntil(5000) { started.isCompleted }
            rule.runOnIdle { visible = false }
            rule.waitForIdle()
            rule.waitUntil(5000) { cancelled.isCompleted }
            rule.runOnIdle { visible = true }
            rule.mainClock.advanceTimeBy(1000)
            rule.waitForIdle()
            assertNull(offer)
            assertEquals(1, requests)
        }
    }

    @Test fun offersRejectNewSessionTurnDraftAndDisabledConfiguration() {
        chat = completed()
        val current = snapshot()
        val suggestion = PredictionOffer("Next?", "s", "run", initial, catalog.quickRoute())
        assertTrue(suggestion.isCurrent(initial, current))
        assertFalse(suggestion.isCurrent(initial.copy(), current))
        assertFalse(suggestion.isCurrent(initial, snapshot(chat.copy(sessionId = "other"))))
        assertFalse(suggestion.isCurrent(initial, snapshot(chat.copy(active = true, executionId = "new"))))
        assertFalse(suggestion.isCurrent(initial, snapshot(chat.copy(completedSpeechExecution = "different"))))
        draft = "Typed text"
        assertFalse(suggestion.isCurrent(initial, snapshot()))
    }

    @Test fun unfinishedErroredUnattendedAndImportingStatesCannotPredict() {
        chat = completed()
        val current = snapshot()
        assertTrue(current.canPredict())
        for (state in listOf(chat.copy(pending = true), chat.copy(pendingUnattended = true),
            chat.copy(error = 1), chat.copy(loading = true), chat.copy(compacting = true),
            chat.copy(showingOlder = true), chat.copy(result = RunResult(RunState.PAUSED, "stop", 1, 0))))
            assertFalse(current.copy(chat = state).canPredict())
        assertFalse(current.copy(draft = current.draft.copy(importing = true)).canPredict())
        assertFalse(current.copy(draft = current.draft.copy(reviewing = true)).canPredict())
        assertFalse(current.copy(recoveryMode = true).canPredict())
    }
}
