package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.CompactionStatus
import io.github.bytejuno.thetacore.agent.run.CompactionStatusRecord
import io.github.bytejuno.thetacore.agent.run.ContextSummary
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
class ContextInsightsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val success = CompactionStatusRecord(CompactionStatus.SUCCEEDED, beforeEstimatedTokens = 600,
        afterEstimatedTokens = 200, summarizedMessages = 8)

    @Test fun noSavingsForUnknownOrUnsuccessfulEstimates() {
        assertEquals(400L, success.estimatedReduction())
        for (record in listOf(success.copy(afterEstimatedTokens = null), success.copy(beforeEstimatedTokens = null),
            success.copy(afterEstimatedTokens = 700), success.copy(afterEstimatedTokens = -1),
            success.copy(status = CompactionStatus.FAILED), success.copy(status = CompactionStatus.RUNNING))) {
            assertNull(record.estimatedReduction())
        }
        val old = ChatState(compactionStatus = success.copy(status = CompactionStatus.RUNNING))
        assertEquals(R.string.context_status_unconfirmed, old.compactionLabel())
        assertEquals(R.string.compaction_status_running, old.copy(compacting = true).compactionLabel())
        assertNull(ChatState().compactionLabel())
    }

    @Test fun inspectorDoesNotCountEstimatesAsUsageAndReadsSummaryOnlyOnDemand() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val state = mutableStateOf(ChatState(loading = false, sessionId = "s", compactionStatus = success))
            val calls = mutableListOf<String>()
            val callbacks = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                readSummary = { session ->
                    calls.add(session)
                    ContextSummary("Verified digest ${calls.size}", 8, 2, 600, 200)
                })
            activity.setContentView(ComposeView(activity).apply { setContent {
                val snapshot = ChatUiSnapshot(state.value, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                    "", ChatDraftSnapshot("", emptyList(), null), 0)
                ThetaTheme { SessionInspector(snapshot, callbacks, {}) {} }
            } })
            rule.onNodeWithText("No usage reported yet").assertExists()
            rule.onNodeWithText("Last reported usage").assertDoesNotExist()
            assertTrue(calls.isEmpty())
            rule.onNodeWithText("About 400 fewer tokens", substring = true).performClick()
            rule.waitUntil(5_000) { calls.size == 1 }
            rule.waitForIdle()
            assertEquals(listOf("s"), calls)
            state.value = state.value.copy(compactionStatus = success.copy(timestampMs = 10, summarizedMessages = 9))
            rule.waitUntil(5_000) { calls.size == 2 }
            rule.waitForIdle()
            assertEquals(listOf("s", "s"), calls)
        } finally { controller.pause().stop().destroy() }
    }
}
