package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class InputPredictionsTest {
    private val initial = PredictionPreferences(enabled = true)
    private val history = listOf(message(Role.USER, textPart("Plan a short walk")),
        message(Role.ASSISTANT, textPart("We can visit the riverside.")))
    private fun model(window: Long? = null, limit: Int? = null) = OpenAiRunSnapshot(
        OpenAiProviderSettings("one", "https://example.invalid", "predict",
            parameters = OpenAiParameters(maxOutputTokens = limit), systemPrompt = "not for predictions"),
        NoAuthCredentials, contextWindowTokens = window)

    @Test fun defaultsOffAndDoesNotRequestUntilEnabled() = runBlocking {
        var requests = 0
        val runtime = InputPredictions(PredictionPreferences(), {}) { _, _, _ -> requests++; "Where next?" }
        assertNull(runtime.suggest("s", history, runtime.preferences.value))
        assertEquals(0, requests)
        runtime.save(initial)
        assertEquals("Where next?", runtime.suggest("s", history, runtime.preferences.value))
        assertEquals(1, requests)
    }

    @Test fun preservesWholeTurnsAndNeverSendsToolsOrHiddenReasoning() {
        val call = toolCallPart(callBinding("p", "r", null, 0, "wire"), "tool", "{\"private\":1}")
        val messages = listOf(history.first(), message(Role.ASSISTANT, reasoningPart("private thought", null), call),
            message(Role.TOOL, toolResultPart(call.binding.callId, "private result")), history.last())
        val request = requireNotNull(predictionRequest(messages, model(), null))
        val text = (request.messages.single().parts.single() as ContentPart.Text).text
        assertTrue(text.contains("Plan a short walk"))
        assertTrue(text.contains("riverside"))
        assertFalse(text.contains("private"))
        assertFalse(request.system.orEmpty().contains("not for predictions"))
        assertTrue(request.tools.isEmpty())
        assertEquals(ToolChoice.None, request.toolChoice)
    }

    @Test fun dropsOldestCompleteTurnsAndSkipsAnOversizedLatestTurn() {
        val old = listOf(message(Role.USER, textPart("old".repeat(1000))),
            message(Role.ASSISTANT, textPart("old reply")))
        val request = requireNotNull(predictionRequest(old + history, model(), "high"))
        assertFalse((request.messages.single().parts.single() as ContentPart.Text).text.contains("old reply"))
        assertNull(predictionRequest(history + old, model(), null))
        assertNull(predictionRequest(history, model(window = 128), null))
        assertEquals(4096, request.maxOutputTokens)
        assertEquals(96, predictionRequest(history, model(window = 2048, limit = 96), null)?.maxOutputTokens)
    }

    @Test fun neverUsesHostContinuationAsHumanInput() {
        val event = message(Role.USER, textPart("host event"), taskEventId = "wakeup")
        assertNull(predictionRequest(listOf(event, history.last()), model(), null))
        assertNull(predictionRequest(emptyList(), model(), null))
        assertNull(predictionRequest(listOf(history.first()), model(), null))
    }

    @Test fun cleansPlainDraftsAndRejectsCommandsMarkupAndSecrets() {
        assertEquals("下一步呢？", cleanPrediction(" “下一步呢？” "))
        for (raw in listOf("", "/stop", "／停止", "@file", "```draft```", "line\nbreak", "a".repeat(241),
            "api_key=" + "a".repeat(32)))
            assertNull(raw, cleanPrediction(raw))
    }

    @Test fun changingModelsPreservesEffortButResolvesUnsupportedLevels() {
        val ref = ModelRef("one", "chat")
        val prediction = ModelRef("one", "predict")
        val catalog = ProviderCatalog(listOf(ConfiguredProvider(ProviderConnection("one", "One", "https://example.invalid"),
            listOf(EnabledModel("chat", reasoningLevels = listOf("high", "medium"),
                parameters = OpenAiParameters(reasoningLevel = "high")),
                EnabledModel("predict", reasoningLevels = listOf("low"),
                    parameters = OpenAiParameters(reasoningLevel = "low"))))), ModelBindings(ref))
        val config = initial.copy(model = prediction, effort = "high")
        assertEquals("low", config.route(catalog)?.reasoning)
        assertEquals("high", config.effort)
        assertEquals("high", config.copy(model = ref).route(catalog)?.reasoning)
        assertEquals("low", initial.copy(model = prediction).route(catalog)?.reasoning)
        assertNull(initial.copy(model = ModelRef("missing", "gone")).route(catalog))
        assertEquals(ref, catalog.bindings.activeChatModelRef)
    }

    @Test fun disablingCancelsActiveProviderAndDoesNotResurrectTheResult() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val runtime = InputPredictions(initial, {}) { _, _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        val job = async { runtime.suggest("s", history, initial) }
        withTimeout(5000) { started.await() }
        runtime.save(PredictionPreferences())
        withTimeout(5000) { cancelled.await() }
        assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
        runtime.save(initial)
        assertNotSame(initial, runtime.preferences.value)
    }

    @Test fun lateNonCooperativeCompletionCannotSurviveDisableAndReenable() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runtime = InputPredictions(initial, {}) { _, _, _ ->
            started.complete(Unit)
            withContext(NonCancellable) { release.await() }
            "Late prediction"
        }
        val job = async { runtime.suggest("s", history, initial) }
        withTimeout(5000) { started.await() }
        try {
            runtime.save(PredictionPreferences())
            runtime.save(initial)
        } finally { release.complete(Unit) }
        assertNull(runCatching { job.await() }.getOrNull())
        assertNotSame(initial, runtime.preferences.value)
    }

    @Test fun failedSaveKeepsThePreviousConfiguration() = runBlocking {
        val runtime = InputPredictions(PredictionPreferences(), { error("disk full") }) { _, _, _ -> "Unexpected" }
        assertTrue(runCatching { runtime.save(initial) }.isFailure)
        assertFalse(runtime.preferences.value.enabled)
    }

    @Test fun providerFailureDoesNotAffectTheConversation() = runBlocking {
        val runtime = InputPredictions(initial, {}) { _, _, _ -> error("offline") }
        assertNull(runtime.suggest("s", history, initial))
    }
}
