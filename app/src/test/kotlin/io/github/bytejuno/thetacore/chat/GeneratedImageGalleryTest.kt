package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class GeneratedImageGalleryTest {
    private val definition = FrozenDefinition(IMAGE_TOOL_KEY, "generate_image", "generate_image", "Generate image",
        "{}", Risk.WRITE, Source.FIRST_PARTY, "host", "1", 1, false, null, false, null)

    private fun generated(sessionId: String, prompt: String, status: Status = Status.SUCCEEDED,
        text: String = IMAGE_COMPLETE, effect: Effect = Effect.APPLIED): InvocationRecord {
        val callId = UUID.randomUUID().toString()
        val args = "{\"prompt\":\"$prompt\"}"
        val input = InvocationInput(BindingValue("openai", "request", null, 0, "wire-$callId", callId),
            "chain-$callId", sessionId, "run-$callId", "step", 0, args, definition, false, Risk.WRITE)
        val instance = ExecutionInstance(UUID.randomUUID().toString(), "epoch", InstanceState.EXIT_CONFIRMED, definition.builtinToolKey)
        return InvocationRecord(2, 1, input, definition.digest, status, Risk.WRITE, args, null, emptyList(), instance,
            if (status.terminal) LogicalResult(status, effect, text, false) else null, emptyList(), null, false, false)
    }

    @Test fun galleryShowsOnlyCompletedGeneratedImagesAndKeepsNewestFirst() {
        val older = generated("old-session", "mountain")
        val failed = generated("failed-session", "unfinished", Status.FAILED, "failed", Effect.NONE)
        val newest = generated("new-session", "blue fox")
        val stored = listOf(older, failed, newest).map { StoredPrivateImage(it.input.sessionId, it.callId, 2048) } +
            StoredPrivateImage("unrelated", UUID.randomUUID().toString(), 1024)
        val titles = mapOf("old-session" to "Old trip", "new-session" to "Sketches")

        val records = listOf(older, failed, newest).associateBy { it.callId }
        val result = generatedImageGalleryItems(stored.asReversed(), records::get) { titles[it] }

        assertEquals(listOf(newest.callId, older.callId), result.map { it.key })
        assertEquals("blue fox", result.first().prompt)
        assertEquals("Sketches", result.first().sessionTitle)
        assertEquals(4096L, result.sumOf { it.image.sizeBytes })
        assertEquals(listOf(result.first()), result.matchingImages(" fOx  SKETCH "))
        assertTrue(result.matchingImages("mountain Sketches").isEmpty())
    }

    @Test fun galleryRequiresTheOriginalHostToolAndStoredImageBytes() {
        val done = generated("session", "a lake")
        val userTool = done.copy(input = done.input.copy(definition = definition.copy(owner = "plugin")))
        val noImage = generated("session", "missing")

        val records = listOf(userTool, noImage).associateBy { it.callId }
        val result = generatedImageGalleryItems(listOf(StoredPrivateImage("session", userTool.callId, 100),
            StoredPrivateImage("fork", noImage.callId, 100)), records::get) { error("unexpected title read") }

        assertTrue(result.isEmpty())
    }
}
