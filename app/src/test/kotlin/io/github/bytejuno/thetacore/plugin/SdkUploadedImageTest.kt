package io.github.bytejuno.thetacore.plugin

import android.app.Application
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ContentPart as CorePart
import io.github.bytejuno.thetacore.agent.protocol.Role as CoreRole
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.subagentTask
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.protocol.ChatRequest
import io.github.bytejuno.thetacore.sdk.protocol.ContentPart
import io.github.bytejuno.thetacore.sdk.protocol.Credentials
import io.github.bytejuno.thetacore.sdk.protocol.FinishReason
import io.github.bytejuno.thetacore.sdk.protocol.ModelProvider
import io.github.bytejuno.thetacore.sdk.protocol.blobRef
import io.github.bytejuno.thetacore.sdk.protocol.modelEventFlow
import io.github.bytejuno.thetacore.sdk.protocol.modelInfo
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SdkUploadedImageTest {
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aMsYAAAAASUVORK5CYII=")

    @Test fun uploadedImageIsReadableByPluginAfterReopenAndInChild() = imageFlow(legacy = false)
    @Test fun existingAttachmentKeepsItsReferenceThroughReplayAndChild() = imageFlow(legacy = true)

    private fun imageFlow(legacy: Boolean): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-uploaded-image").toFile()
        var session = "legacy-session"
        var saved: BlobRef? = null
        try {
            if (legacy) AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.createHistory(session).use { history ->
                    store.privateImages.putUserImage(session, "old-upload-id", png)
                    history.append(0, listOf(message(CoreRole.USER, textPart("saved picture"),
                        mediaPart(MediaKind.IMAGE, io.github.bytejuno.thetacore.agent.protocol.blobRef("old-upload-id", "image/png", png.size.toLong())))))
                }
                saved = blobRef("old-upload-id", "image/png", png.size.toLong())
            }
            repeat(2) { pass ->
                val budget = PluginExecutionBudget()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                    val service = HostToolBridgeRoot(budget).initialize { store }
                    val blobs = HostBlobStore({ service })
                    val data = root.resolve("plugin-data").also { it.mkdirs() }
                    val host = HostPluginContext("test.upload", RuntimeEnvironment.getApplication(), data, scope, budget,
                        PluginSettingsStorage(data, androidPluginSettingsCipher("test.upload")), blobs = blobs, onFault = {})
                    val plugin: PluginContext = host
                    val reads = AtomicInteger()
                    val provider = object : ModelProvider {
                        override val id = "vision"
                        override val displayName = "Vision"
                        override suspend fun listModels(auth: Credentials) = listOf(modelInfo("vision"))
                        override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow {
                            val image = request.messages.flatMap { it.parts }.filterIsInstance<ContentPart.Media>().single().blob
                            assertArrayEquals(png, plugin.blobs.readBytes(image))
                            saved?.let { assertEquals(it.id, image.id) }
                            saved = image
                            reads.incrementAndGet()
                            started("reply-${reads.get()}", "vision"); textDelta(0, "image read"); partEnd(0); finished(FinishReason.STOP)
                        }
                    }
                    val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("plugin", "http://localhost/v1", "vision"),
                        NoAuthCredentials, protocol = "plugin", customProvider = { SdkModelProviderBridge("test.upload", provider) })
                    val failures = mutableListOf<Throwable>()
                    val owner = ChatSessionOwner(scope, { service }, { snapshot }, diagnostic = failures::add,
                        userImageValidator = { ValidatedUserImage("image/png", 1, 1, it) })
                    try {
                        owner.open().join()
                        if (pass == 0 && !legacy) {
                            session = requireNotNull(owner.state.value.sessionId)
                            owner.send("look", listOf(PendingUserImage(mimeType = "image/png", bytes = png))).join()
                        } else {
                            owner.select(session).join()
                            owner.send("continue looking").join()
                        }
                        withTimeout(10_000) { while (owner.state.value.active) delay(10) }
                        assertEquals(failures.toString(), R.string.chat_complete, owner.state.value.notice)
                        assertEquals(1, reads.get())
                        val ref = requireNotNull(saved)
                        val historyImage = owner.state.value.messages.flatMap { it.parts }.filterIsInstance<CorePart.Media>().single().blob
                        assertEquals(ref.id, historyImage.id)
                        assertArrayEquals(png, owner.userImage(session, ref.id))
                        assertTrue(runCatching { plugin.blobs.readBytes(blobRef(ref.id, "image/jpeg", ref.sizeBytes)) }.isFailure)
                        assertTrue(runCatching { plugin.blobs.readBytes(blobRef(ref.id, ref.mimeType, ref.sizeBytes + 1)) }.isFailure)
                        val child = HostSessionBridge({ service }, blobs, { _, _ -> snapshot }, { selected, reader -> selected.target(mediaReader = reader) })
                        val result = withTimeout(10_000) { child.runSubagent(subagentTask("describe the forwarded picture") {
                            parentSessionId = session; inputBlobs = listOf(ref); allowedTools = emptySet()
                        }) }
                        assertEquals(SubagentStatus.COMPLETED, result.status)
                        assertEquals(2, reads.get())
                        val run = "blob-reader-$pass"
                        val reader = service.catalog.freeze(run).values.single { it.toolKey == "host/blob_read" }
                        val reducer = ModelEventReducer("p", run).apply {
                            accept(Events.started("r", "m")); accept(Events.toolStart(0, "wire", reader.modelName))
                            accept(Events.toolDelta(0, "{\"id\":\"${ref.id}\",\"offset\":0}")); accept(Events.end(0))
                            accept(Events.finished(io.github.bytejuno.thetacore.agent.protocol.FinishReason.TOOL_CALLS))
                        }
                        val reply = service.executeStep(reducer, "c", session, run, "step")!!
                        val call = (reply.parts.single() as CorePart.ToolResult).callId
                        val record = service.ledger.get(call)!!
                        assertEquals(io.github.bytejuno.thetacore.agent.ledger.Status.SUCCEEDED, record.state)
                        assertArrayEquals(png, Base64.getDecoder().decode(Json.parseToJsonElement(record.result!!.text).jsonObject.getValue("data").jsonPrimitive.content))
                        service.finishChatRun(run)
                        assertTrue(failures.toString(), failures.isEmpty())
                    } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); host.scope.cancel() }
                } } finally { scope.cancel(); budget.close() }
            }
        } finally { root.deleteRecursively() }
    }
}
