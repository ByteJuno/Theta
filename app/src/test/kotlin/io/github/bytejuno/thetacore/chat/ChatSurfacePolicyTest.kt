package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.ui.theme.*
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class ChatSurfacePolicyTest {
    @Test fun themeUsesBrandLightDarkAndRejectsMalformedColors() {
        val light = thetaBrandScheme(false)
        val dark = thetaBrandScheme(true)
        assertEquals(0xFF2554C7.toInt(), light.primary.toArgb())
        assertEquals(0xFFF7F8FA.toInt(), light.surface.toArgb())
        assertEquals(0xFF0E1015.toInt(), dark.surface.toArgb())
        assertEquals(0xFFFFC94D.toInt(), thetaTokens(dark).brandAccent.toArgb())
        assertEquals(light.primaryContainer, thetaTokens(light).userBubbleContainer)
        assertNotEquals(thetaTokens(light).composerContainer, thetaTokens(dark).composerContainer)
        assertEquals(brandColor("#aAbBcC"), brandColor("#AABBCC"))
        for (invalid in listOf("red", "#123", "#11223344", "112233", "#GG1234"))
            assertThrows(IllegalArgumentException::class.java) { brandColor(invalid) }
    }

    @Test fun groupingUsesLocalDatesAcrossDstAndSearchPreservesOrder() {
        val zone = ZoneId.of("America/New_York")
        val today = LocalDate.of(2026, 11, 1)
        fun entry(date: LocalDate, text: String) = SessionPreview("${date.atStartOfDay(zone).toInstant().toEpochMilli()}-id", text)
        val current = entry(today, "你好 World")
        val yesterday = entry(today.minusDays(1), "old world")
        val earlier = SessionPreview("legacy-uuid", "Earlier")
        val groups = groupedSessions(listOf(current, yesterday, earlier), "", today, zone)
        assertEquals(listOf(SessionDay.TODAY, SessionDay.YESTERDAY, SessionDay.EARLIER), groups.keys.toList())
        assertEquals(listOf(current, yesterday), groupedSessions(listOf(current, yesterday, earlier), " WORLD ", today, zone).values.flatten())
        assertEquals(listOf(current), groupedSessions(listOf(current, yesterday), "你好", today, zone).values.flatten())
        assertTrue(groupedSessions(listOf(current), "missing", today, zone).isEmpty())
        assertEquals(SessionDay.EARLIER, sessionDay("invalid", today, zone))
        assertEquals(SessionDay.EARLIER, sessionDay("9999999999999999999999-x", today, zone))
    }

    private fun record() = InvocationRecord(2, 1,
        InvocationInput(BindingValue.copyOf(callBinding("test", "request", "response", 0, "wire")), "chain", "session", "run", "step", 0, "{}", null, false, Risk.READ, modelName = "tool"),
        null, Status.SUCCEEDED, Risk.READ, null, null, emptyList(), null,
        LogicalResult(Status.SUCCEEDED, Effect.NONE, "done", false), emptyList(), null, false, false)

    @Test fun routineToolStatesStartCollapsedWithAttentionStatesExpanded() {
        val done = record()
        // Main's compact-tool policy keeps ordinary progress in the pill and its
        // progress row; failures and decisions still expand without user action.
        assertFalse(forceToolExpanded(null))
        assertFalse(forceToolExpanded(done))
        for (status in listOf(Status.RECEIVED, Status.READY, Status.RUNNING, Status.CANCELLED)) {
            assertFalse(status.name, forceToolExpanded(done.copy(state = status)))
        }
        for (status in listOf(Status.FAILED, Status.TIMED_OUT, Status.LOST, Status.REJECTED)) {
            assertTrue(status.name, forceToolExpanded(done.copy(state = status)))
        }
    }

    @Test fun approvalUnknownRecoveryAndInputCannotBeCollapsed() {
        val done = record()
        assertTrue(forceToolExpanded(null, inputRequired = true))
        val approval = ApprovalRequest("request", "call", "digest", "version", 1, Risk.WRITE, emptyList(), false)
        // Attention must win over the compact presentation in every invocation
        // state, including unattended approval and already terminal records.
        for (status in Status.entries) {
            val current = done.copy(state = status)
            assertTrue(status.name, forceToolExpanded(current, inputRequired = true))
            assertTrue(status.name, forceToolExpanded(current.copy(result = done.result!!.copy(effect = Effect.UNKNOWN))))
            assertTrue(status.name, forceToolExpanded(current.copy(recoveryPending = true)))
            val pending = current.copy(pending = approval)
            assertTrue(status.name, forceToolExpanded(pending))
            assertTrue(status.name, forceToolExpanded(pending.copy(input = pending.input.copy(unattended = true))))
        }
    }

    @Test fun runIndicatorDoesNotRepeatVisibleToolStatus() {
        val done = record()
        val call = toolCallPart(done.input.binding, "tool", "{}")
        val state = ChatState(active = true, messages = listOf(message(Role.ASSISTANT, call)),
            records = mapOf(done.callId to done))
        assertEquals(io.github.bytejuno.thetacore.R.string.chat_running, chatRunIndicatorLabel(state))
        assertNull(chatRunIndicatorLabel(state.copy(active = false)))
        assertNull(chatRunIndicatorLabel(state.copy(records = emptyMap())))
        Status.entries.filterNot { it.terminal }.forEach { status ->
            assertNull(chatRunIndicatorLabel(state.copy(records = mapOf(done.callId to done.copy(state = status)))))
        }
        val pending = done.copy(pending = ApprovalRequest("request", "call", "digest", "version", 1, Risk.WRITE, emptyList(), false))
        assertNull(chatRunIndicatorLabel(state.copy(records = mapOf(done.callId to pending))))
        assertEquals(io.github.bytejuno.thetacore.R.string.chat_tool_approval,
            chatRunIndicatorLabel(state.copy(messages = emptyList(), records = mapOf(done.callId to pending))))
    }

    @Test fun successfulImageResultIsNeverCollapsed() {
        val done = record()
        val definition = FrozenDefinition(IMAGE_TOOL_KEY, "image", "Image", "Generate image", "{}", Risk.READ,
            Source.FIRST_PARTY, "host", "1", 1, false, null, false, null)
        assertTrue(forceToolExpanded(done.copy(input = done.input.copy(definition = definition, modelName = definition.modelName))))
    }
}
