package io.github.bytejuno.thetacore.mcp

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class McpCallsTest {
    @Test fun onlyMetadataIsKeptWithMonotonicTimingBoundedCountAndExpiry() = runBlocking {
        var wall = 100L
        var nanos = 1000L
        val history = McpCalls({ wall }, { nanos })
        val source = history.connect("server")
        val value = history.record(source, "notes", { false }) {
            assertEquals(CallOutcome.RUNNING, history.rows.value.single().outcome)
            wall += 5000
            nanos += 6_350_000
            "private payload"
        }
        assertEquals("private payload", value)
        assertEquals(McpCallRow(1, "server", "notes", 100, CallOutcome.OK, 6), history.rows.value.single())
        repeat(250) { history.record<Boolean>(null, "host/read", { it }) { true } }
        assertEquals(200, history.rows.value.size)
        assertEquals(251L, history.rows.value.first().sequence)
        assertTrue(history.rows.value.all { it.outcome == CallOutcome.ERROR })
        wall += McpCalls.DAY
        history.expire()
        assertTrue(history.rows.value.isEmpty())
    }

    @Test fun clearAndConnectionDeletionCannotResurrectInFlightOrStaleCalls() = runBlocking {
        val history = McpCalls()
        val source = history.connect("server")
        val release = CompletableDeferred<Unit>()
        val running = launch(start = CoroutineStart.UNDISPATCHED) {
            history.record(source, "running", { false }) { release.await() }
        }
        history.clear()
        release.complete(Unit)
        running.join()
        assertTrue(history.rows.value.isEmpty())
        history.record(null, null, { true }) { Unit }
        history.record(source, "out", { false }) { history.disconnect("server", forget = true) }
        val newer = history.connect("server")
        assertEquals(5, history.record(source, "stale", { false }) { 5 })
        history.record(newer, "new", { false }) { Unit }
        assertEquals(listOf("new", null), history.rows.value.map { it.tool })
    }

    @Test fun cancellationAndLostResponseRemainDistinctAndArePropagated() = runBlocking {
        val history = McpCalls()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            history.record<Unit>(null, "first", { false }) { awaitCancellation() }
        }
        val failure = IOException("not for display")
        val error = runCatching { history.record<Unit>(null, "second", { false }) { throw failure } }.exceptionOrNull()
        assertSame(failure, error)
        first.cancelAndJoin()
        assertTrue(first.isCancelled)
        assertEquals(listOf(CallOutcome.UNKNOWN, CallOutcome.CANCELLED), history.rows.value.map { it.outcome })
        assertFalse(history.rows.value.toString().contains("not for display"))
    }
}
