package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.Credentials as CoreCredentials
import io.github.bytejuno.thetacore.agent.protocol.Role as CoreRole
import io.github.bytejuno.thetacore.agent.protocol.chatRequest as coreRequest
import io.github.bytejuno.thetacore.agent.protocol.message as coreMessage
import io.github.bytejuno.thetacore.agent.protocol.textPart as coreText
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.sdk.AgentHook
import io.github.bytejuno.thetacore.sdk.ModelRequestHookContext
import io.github.bytejuno.thetacore.sdk.modelRequestPatch
import io.github.bytejuno.thetacore.sdk.protocol.*
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SdkReplayAdmissionTest {
    @Test fun incompatibleTextReplayPausesBeforeSubmission() = exercise(withMedia = false, accepts = false)
    @Test fun incompatibleMediaReplayPausesBeforeSubmission() = exercise(withMedia = true, accepts = false)
    @Test fun supportedTextReplayReachesProviderUnchanged() = exercise(withMedia = false, accepts = true)
    @Test fun supportedMediaReplayReachesProviderUnchanged() = exercise(withMedia = true, accepts = true)

    private fun exercise(withMedia: Boolean, accepts: Boolean): Unit = runBlocking {
        val root = Files.createTempDirectory("sdk-replay-admission").toFile()
        val budget = PluginExecutionBudget()
        val replay = replayData("plugin-format", "m", "required-state")
        val tailReplay = replayData("plugin-format", "m", "tail-state")
        val checked = mutableListOf<String>()
        val submitted = mutableListOf<ChatRequest>()
        val hookErrors = mutableListOf<Throwable>()
        val provider = object : ModelProvider {
            override val id = "provider"
            override val displayName = id
            override suspend fun listModels(auth: Credentials) = listOf(modelInfo("m"))
            override fun canReplay(data: ReplayData, targetModel: String): Boolean {
                checked += data.payload
                return accepts && data.protocol == replay.protocol && data.model == targetModel
            }
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = modelEventFlow {
                submitted += request
                started("response", "m"); textDelta(0, "done"); partEnd(0); finished(FinishReason.STOP)
            }
        }
        val id = UUID.randomUUID().toString()
        val child = if (withMedia) mediaPart(MediaKind.IMAGE, blobRef("img", "image/png", 10), replay)
            else textPart("result", replay)
        val patch = modelRequestPatch { messages = listOf(
            message(Role.USER, textPart("prior goal")),
            message(Role.ASSISTANT, toolCallPart(id, "tool", "{}")),
            message(Role.TOOL, toolResultPart(id, "tool",
                listOf(textPart("prefix"), child, textPart("tail", tailReplay)))),
            message(Role.USER, textPart("continue"))) }
        try {
            // Restore plugin-supplied context through the public Hook after a real database reopen.
            // The active run's ledger remains separate from the plugin's request-only call/result pair.
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                store.createHistory("saved-context").use {
                    it.append(0, SdkProtocolBridge.applyPatch(coreRequest("m"), patch).messages)
                }
            }
            AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
                val service = HostToolBridgeRoot(budget).initialize { store }
                val saved = store.openHistory("saved-context").use { it.snapshot().messages }
                val hooks = HostAgentHookRegistry({ listOf(BoundAgentHook("plugin", object : AgentHook {
                    override val id = "restore-context"
                    override suspend fun beforeModelRequest(ctx: ModelRequestHookContext) = modelRequestPatch {
                        messages = saved.map { SdkProtocolBridge.toSdkMessage(it) }
                    }
                })) }, onHookError = { _, _, error -> hookErrors += error })
                store.createHistory("session").use { history ->
                    history.append(0, listOf(coreMessage(CoreRole.USER, coreText("continue"))))
                    val result = AgentRunLoop(RunIdentity("chain", "session", "run"),
                        ModelTarget("plugin", SdkModelProviderBridge("plugin", provider), CoreCredentials { "" }),
                        coreRequest("m"), history,
                        LedgerToolExecutor(service.ledger, service.catalog.gate, emptyList(), service.runBridge()),
                        hooks = hooks).run()
                    assertTrue(hookErrors.toString(), hookErrors.isEmpty())
                    assertTrue("Nested replay must reach canReplay", replay.payload in checked)
                    if (accepts) {
                        assertEquals(RunState.COMPLETED, result.state)
                        assertTrue(tailReplay.payload in checked)
                        val content = (submitted.single().messages[2].parts.single() as ContentPart.ToolResult).content
                        assertEquals(replay.payload, content[1].replay!!.payload)
                        assertEquals(replay.protocol, content[1].replay!!.protocol)
                        assertEquals(replay.model, content[1].replay!!.model)
                        assertEquals(tailReplay.payload, content[2].replay!!.payload)
                        if (withMedia) assertEquals("img", (content[1] as ContentPart.Media).blob.id)
                        else assertEquals("result", (content[1] as ContentPart.Text).text)
                    } else {
                        assertEquals(RunState.PAUSED, result.state)
                        assertTrue(result.reason.orEmpty().contains("Replay incompatible"))
                        assertTrue("Incompatible context must not be submitted", submitted.isEmpty())
                    }
                    assertTrue(service.sessionStore!!.records().isEmpty())
                }
                store.openHistory("saved-context").use {
                    val restored = SdkProtocolBridge.toSdkMessage(it.snapshot().messages[2]).parts.single() as ContentPart.ToolResult
                    assertEquals(replay.payload, restored.content[1].replay!!.payload)
                    assertEquals(tailReplay.payload, restored.content[2].replay!!.payload)
                }
            }
        } finally { budget.close(); root.deleteRecursively() }
    }
}
