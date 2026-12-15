package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.RequestUsage
import org.junit.Assert.*
import org.junit.Test

class ChatRequestUsageTest {
    @Test fun oneBufferedChunkDoesNotReportThousandsOfTokensPerSecond() {
        val timing = ChatModelTiming(0L)
        timing.start(20L)
        timing.observe(Events.text(0, "buffered"), 1500L)
        val usage = tokenUsage(inputTokens = 97, outputTokens = 23)
        timing.observe(Events.usage(usage), 1501L)
        timing.observe(Events.finished(FinishReason.STOP), 1501L)
        val stats = timing.finish(ChatUsageStats(), 1510L).withRequests(listOf(RequestUsage(1, true, usage)))
        assertNull(stats.tokensPerSecond)
        assertEquals(120L, stats.totalTokens)
        assertEquals(1500L, stats.lastTurnTtftMs)
    }

    @Test fun repeatedStreamingReportsCountOnceAndWaitingForToolsDoesNotSlowDownDecoding() {
        val timing = ChatModelTiming(100L)
        timing.start(120L)
        timing.observe(Events.toolStart(0, "id", "clock"), 220L)
        timing.observe(Events.usage(tokenUsage(outputTokens = 8)), 250L)
        timing.observe(Events.usage(tokenUsage(outputTokens = 12)), 300L)
        timing.observe(Events.finished(FinishReason.TOOL_CALLS), 320L)
        timing.start(10_320L)
        timing.observe(Events.text(0, "response"), 10_520L)
        timing.observe(Events.usage(tokenUsage(outputTokens = 18)), 10_710L)
        timing.observe(Events.finished(FinishReason.STOP), 10_720L)
        val stats = timing.finish(ChatUsageStats(), 10_725L)
        assertEquals(10_625L, stats.lastTurnDurationMs)
        assertEquals(600L, stats.lastTurnModelMs)
        assertEquals(120L, stats.lastTurnTtftMs)
        assertEquals(300L, stats.lastTurnDecodeMs)
        assertEquals(2, stats.lastTurnRequests)
        assertEquals(30L, stats.lastTurnOutputTokens)
        assertEquals(100.0, requireNotNull(stats.tokensPerSecond), 0.01)
    }

    @Test fun totalsIncludeAuxiliaryCostsAndKeepTheLatestChatCountsTogether() {
        val latest = RequestUsage(2, true, tokenUsage(400, 100, 50, 60, 30))
        val rows = listOf(RequestUsage(3, false, tokenUsage(600, 200, 50, 40, 20)), latest)
        val stats = ChatUsageStats().withRequests(rows)
        assertEquals(460L, stats.contextTokens)
        assertEquals(1100L, stats.totalTokens)
        assertEquals(30, stats.cacheHitPercent)
        assertEquals(100L, stats.totalCacheWriteTokens)
        assertEquals(50L, stats.totalReasoningTokens)
        assertEquals(stats, stats.withRequests(rows))
        val missing = stats.withRequests(listOf(RequestUsage(4, true, null)) + rows)
        assertNull(missing.contextTokens)
        assertNull(missing.lastOutputTokens)
        assertEquals(2, missing.steps)
        assertEquals(1100L, missing.totalTokens)
    }

    @Test fun partialMeasurementsAndLongCountersDoNotCarryOverOrOverflow() {
        val stats = ChatUsageStats().withRequests(listOf(
            RequestUsage(3, true, tokenUsage(inputTokens = 120)),
            RequestUsage(2, true, tokenUsage(inputTokens = Long.MAX_VALUE, outputTokens = 30)),
        ))
        assertEquals(120L, stats.contextTokens)
        assertNull(stats.lastOutputTokens)
        assertEquals(Long.MAX_VALUE, stats.totalTokens)
        val newer = stats.recordTurnTiming(900, 200, 700, 50).recordTurnTiming(250, 0, null, null)
        assertNull(newer.tokensPerSecond)
        assertEquals(0L, newer.lastTurnTtftMs)
    }
}
