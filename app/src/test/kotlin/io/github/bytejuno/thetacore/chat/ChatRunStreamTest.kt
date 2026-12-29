package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ChatRunStreamTest {
    @Test fun longStreamsReuseEachUnchangedFieldAcrossAllReaders() {
        val stream = ChatRunStream()
        stream.observe("run", Events.text(0, "a".repeat(64_000)))
        val answer = stream.previewText()
        assertSame(answer, stream.frame().text)
        stream.observe("run", Events.reasoning(1, "b".repeat(32_000)))
        val reasoning = stream.liveReasoningText()
        assertSame(answer, stream.frame().text)
        assertSame(reasoning, stream.frame().reasoning)
        repeat(9_000) { stream.observe("run", Events.reasoning(1, "z")) }
        assertEquals("b".repeat(23_000) + "z".repeat(9_000), stream.frame().reasoning)
        assertSame(answer, stream.previewText())
        repeat(9_000) { stream.observe("run", Events.text(0, "x")) }
        assertEquals(ChatStreamFrame("a".repeat(55_000) + "x".repeat(9_000)), stream.frame())
        assertEquals("b".repeat(32_000), reasoning)
    }

    @Test fun tailClippingAndSplitDeltasDoNotExposeHalfAnEmojiInFrames() {
        val stream = ChatRunStream()
        stream.observe("a", Events.text(0, "😀" + "a".repeat(63_999)))
        assertEquals("a".repeat(63_999), stream.previewText())
        stream.observe("a", Events.reasoning(1, "😀" + "b".repeat(31_998)))
        stream.observe("a", Events.reasoning(1, "!"))
        assertEquals("b".repeat(31_998) + "!", stream.frame().reasoning)
        assertEquals("hi", stream.observe("b", Events.text(0, "hi\ud83d")))
        assertEquals("hi", stream.liveThought)
        assertEquals("hi", stream.frame().text)
        stream.observe("b", Events.text(0, "\ude00"))
        assertEquals("hi😀", stream.frame().text)
        assertEquals("hi😀", stream.liveThought)
        stream.close()
        assertEquals(ChatStreamFrame(), stream.frame())
    }

    @Test fun displayFrameIsReusedUntilContentChangesAndCannotMixRequests() {
        val stream = ChatRunStream()
        stream.observe("one", Events.reasoning(0, "thinking"))
        val thinking = stream.frame()
        stream.observe("one", Events.keepAlive())
        assertSame(thinking, stream.frame())
        stream.observe("one", Events.text(1, "answer"))
        assertEquals(ChatStreamFrame("answer", ""), stream.frame())
        assertEquals(ChatStreamFrame("", "thinking"), thinking)
        stream.observe("two", Events.started(null, null))
        assertEquals(ChatStreamFrame(), stream.frame())
        stream.observe("one", Events.text(2, "late"))
        assertEquals(ChatStreamFrame(), stream.frame())
        stream.observe("two", Events.text(0, "new"))
        stream.close()
        assertEquals(ChatStreamFrame(), stream.frame())
    }

    @Test fun textAndReasoningHaveSeparatePreviewAndSharedNormalizedTail() {
        val stream = ChatRunStream()
        assertEquals("", stream.observe("a", Events.started(null, null)))
        assertEquals("thinking ", stream.observe("a", Events.reasoning(0, "  thinking\n")))
        assertEquals("thinking answer", stream.observe("a", Events.text(1, "\tanswer")))
        assertEquals("\tanswer", stream.previewText())
        assertEquals("thinking answer", stream.liveThought)
        assertNull(stream.observe("a", Events.keepAlive()))
    }

    @Test fun requestSwitchClearsTailEvenBeforeFirstText() {
        val stream = ChatRunStream()
        stream.observe("a", Events.text(0, "old answer"))
        assertEquals("", stream.observe("b", Events.started(null, null)))
        assertEquals("", stream.liveThought)
        assertEquals("", stream.previewText())
        assertEquals("new answer", stream.observe("b", Events.text(0, "new answer")))
    }

    @Test fun retiredRequestCannotOverwriteSuccessor() {
        val stream = ChatRunStream()
        stream.observe("a", Events.text(0, "old"))
        stream.observe("b", Events.text(0, "new"))
        assertNull(stream.observe("a", Events.text(0, "late")))
        assertNull(stream.observe("a", Events.finished(FinishReason.STOP)))
        assertEquals("new", stream.previewText())
        assertEquals("new", stream.liveThought)
    }

    @Test fun finishClearsBuffersRejectsLateDeltasButAllowsNextRequest() {
        val stream = ChatRunStream()
        stream.observe("a", Events.text(0, "answer"))
        assertEquals("", stream.observe("a", Events.finished(FinishReason.STOP)))
        assertEquals("", stream.previewText())
        assertEquals("", stream.liveThought)
        assertNull(stream.observe("a", Events.reasoning(0, "late")))
        assertEquals("next", stream.observe("b", Events.text(0, "next")))
    }

    @Test fun failureClearsBuffersAndRetiresRequest() {
        val stream = ChatRunStream()
        stream.observe("a", Events.text(0, "partial"))
        val error = modelError(ModelErrorCode.PROTOCOL, "test failure")
        assertEquals("", stream.observe("a", Events.failed(error)))
        assertEquals("", stream.previewText())
        assertEquals("", stream.liveThought)
        assertNull(stream.observe("a", Events.text(0, "late")))
    }

    @Test fun closeIsIdempotentAndCannotBeReopened() {
        val stream = ChatRunStream()
        stream.observe("a", Events.text(0, "answer"))
        stream.close()
        stream.close()
        assertNull(stream.observe("a", Events.text(0, "late")))
        assertNull(stream.observe("b", Events.started(null, null)))
        assertNull(stream.observe("b", Events.text(0, "new")))
        assertEquals("", stream.previewText())
        assertEquals("", stream.liveThought)
    }

    @Test fun sessionsDoNotShareBuffersOrRequestLifecycle() {
        val first = ChatRunStream()
        val second = ChatRunStream()
        first.observe("same-id", Events.text(0, "first"))
        second.observe("same-id", Events.text(0, "second"))
        first.close()
        assertEquals("second!", second.observe("same-id", Events.text(0, "!")))
        assertEquals("second!", second.previewText())
        assertEquals("", first.previewText())
    }

    @Test fun previewsAndThoughtTailsStayBoundedAcrossLargeAndSmallDeltas() {
        val stream = ChatRunStream()
        stream.observe("a", Events.text(0, "x".repeat(100_000)))
        assertEquals("x".repeat(64_000), stream.previewText())
        assertEquals("x".repeat(96), stream.liveThought)
        stream.observe("a", Events.text(0, "end"))
        assertEquals("x".repeat(63_997) + "end", stream.previewText())
        assertEquals("x".repeat(93) + "end", stream.liveThought)
        stream.observe("a", Events.reasoning(1, "y".repeat(200)))
        assertEquals("y".repeat(96), stream.liveThought)
        assertEquals(64_000, stream.previewText().length)
    }

    @Test fun concurrentCloseAndCallbacksCannotResurrectBuffers() {
        val stream = ChatRunStream()
        val pool = Executors.newFixedThreadPool(3)
        try {
            val tasks = listOf(
                Callable { repeat(1_000) { stream.observe("a", Events.text(0, "delta")) } },
                Callable { repeat(1_000) { stream.previewText(); stream.liveThought }; Unit },
                Callable { stream.close() },
            )
            val futures = tasks.map { pool.submit(it) }
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals("", stream.previewText())
            assertEquals("", stream.liveThought)
            assertNull(stream.observe("b", Events.text(0, "late")))
        } finally {
            pool.shutdownNow()
        }
    }
}
