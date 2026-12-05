package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.ContentPart as CorePart
import io.github.bytejuno.thetacore.agent.protocol.Role as CoreRole
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.chat.ChatSessionOwner
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SdkMediaPersistenceTest {
    @Test fun oversizedSharedImageInputLeavesReadableHistory() = subagentImage(output = false)
    @Test fun oversizedModelImageBecomesProtocolFailureWithReadableJournal() = subagentImage(output = true)

    private fun subagentImage(output: Boolean): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-media-persistence").toFile()
        val budget = PluginExecutionBudget()
        try {
            var session = ""
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                val service = HostToolBridgeRoot(budget).initialize { store }
                val blobs = HostBlobStore({ service })
                val bytes = largeBmp()
                val blob = blobs.putBytes("image/bmp", bytes)
                val provider = object : ModelProvider {
                    override val id = "large-image"
                    override val displayName = id
                    override suspend fun listModels(auth: Credentials) = listOf(modelInfo("m"))
                    override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                    override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow {
                        started("r", "m")
                        if (output) mediaPart(0, MediaKind.IMAGE, blob) else textDelta(0, "done")
                        partEnd(0); finished(FinishReason.STOP)
                    }
                }
                val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("local", "http://localhost/v1", "m"),
                    NoAuthCredentials, protocol = "plugin", customProvider = { SdkModelProviderBridge("p", provider) })
                val bridge = HostSessionBridge({ service }, blobs, { _, _ -> snapshot },
                    { selected, reader -> selected.target(mediaReader = reader) })
                val result = runCatching { bridge.runSubagent(subagentTask("handle image") {
                    allowedTools = emptySet()
                    if (!output) inputBlobs = listOf(blob)
                }) }
                if (output) assertEquals(SubagentStatus.FAILED, result.getOrThrow().status)
                else assertTrue(result.exceptionOrNull() is IllegalArgumentException)
                session = store.sessionPreviews().single().sessionId
                // Shared bytes remain available independently of message attachment limits.
                assertArrayEquals(bytes, blobs.readBytes(blob))
            }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.openHistory(session).use { history ->
                    assertEquals(if (output) listOf(CoreRole.USER) else emptyList<CoreRole>(),
                        history.snapshot().messages.map { it.role })
                    if (output) {
                        val replies = history.journalPage().replies
                        // Generation-only protocol errors follow the existing single-retry policy.
                        assertEquals(2, replies.size)
                        replies.forEach { reply ->
                            assertEquals("PROTOCOL", reply.reason)
                            assertTrue(reply.partial.parts.isEmpty())
                        }
                    } else assertTrue(history.journalPage().replies.isEmpty())
                }
            }
        } finally { budget.close(); root.deleteRecursively() }
    }

    @Test fun oversizedSdkMessagePreservesExistingConversation(): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-message-size").toFile()
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.createHistory("existing").use { history ->
                    history.append(0, listOf(io.github.bytejuno.thetacore.agent.protocol.message(CoreRole.USER,
                        io.github.bytejuno.thetacore.agent.protocol.textPart("keep this message"))))
                }
                val service = HostToolBridgeRoot(budget).initialize { store }
                val blob = HostBlobStore({ service }).putBytes("image/bmp", largeBmp())
                val owner = ChatSessionOwner(scope, { service }, { error("Invalid attachment must fail before model selection") })
                owner.open().join()
                val failure = runCatching { owner.sdkSessions.send("existing", "oversized", listOf(blob)) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
                assertFalse(owner.state.value.active)
                assertEquals("keep this message", (owner.state.value.messages.single().parts.single() as CorePart.Text).text)
                scope.coroutineContext[Job]!!.cancelAndJoin()
            }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.openHistory("existing").use { history ->
                    assertEquals("keep this message", (history.snapshot().messages.single().parts.single() as CorePart.Text).text)
                }
            }
        } finally { scope.cancel(); budget.close(); root.deleteRecursively() }
    }

    /** Valid 2048 x 1536 24-bit BMP, within shared storage's 16 MiB limit and above image admission's 8 MiB. */
    private fun largeBmp(): ByteArray {
        val width = 2048
        val height = 1536
        val size = 54 + width * height * 3
        return ByteArray(size).also { data ->
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
                put('B'.code.toByte()); put('M'.code.toByte()); putInt(size); putInt(0); putInt(54)
                putInt(40); putInt(width); putInt(height); putShort(1); putShort(24)
                putInt(0); putInt(width * height * 3); putInt(0); putInt(0); putInt(0); putInt(0)
            }
        }
    }
}
