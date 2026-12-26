package io.github.bytejuno.thetacore.entry

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test

class SharedSendOrderingTest {
    @Test fun sendValidationRejectsShareThenRetryKeepsOnlyIncomingText() = checkOrdering(false, false)
    @Test fun newEditAndShareSurviveOldSendValidationAndReceipt() = checkOrdering(true, false)
    @Test fun failedSendReleasesReservationAndKeepsWholeDraftRetryable() = checkOrdering(false, true)

    private fun checkOrdering(edit: Boolean, failConfiguration: Boolean) = runBlocking {
        val root = Files.createTempDirectory("share-send-order").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val provider = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                emit(Events.started("response", "model")); emit(Events.text(0, "ok")); emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        try {
            val service = HostToolBridgeRoot(budget).initialize { store }
            val owner = ChatSessionOwner(scope, { service }, {
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                check(!failConfiguration) { "Configuration unavailable" }
                OpenAiRunSnapshot(OpenAiProviderSettings("chat", "https://example.invalid/v1", "model"), NoAuthCredentials)
            }, diagnostic = { failures += it }, targetForRun = { ModelTarget("chat", provider, NoAuthCredentials) })
            owner.open().join()
            val id = requireNotNull(owner.state.value.sessionId)
            val drafts = owner.composerDrafts
            val draft = drafts[id]
            draft.edit("already submitted"); drafts.checkpoint()
            val receipt = drafts.receipt(id)
            val send = owner.send(draft.input, draft = receipt)
            withTimeout(5_000) { entered.await() }
            if (edit) draft.edit("new unsent edit")
            val content = SharedContent("incoming", emptyList())
            if (edit) importSharedContentOnce(content, drafts, id, "request") { error("No IO") }
            else {
                try {
                    importSharedContentOnce(content, drafts, id, "request") { error("No IO") }
                    fail("In-flight send must prevent replacement of its source version")
                } catch (_: IllegalStateException) { }
                assertNull(drafts.sharedImportSession("request"))
                assertEquals("already submitted", draft.input)
                assertEquals(draft.input, store.composerDrafts.read(id).text)
            }
            release.countDown(); send.join()
            withTimeout(5_000) { while (owner.state.value.active) delay(10) }
            drafts.reconcile(id, if (failConfiguration) null else receipt)
            if (!edit) importSharedContentOnce(content, drafts, id, "request") { error("No IO") }
            val expected = when { edit -> "new unsent edit\nincoming"; failConfiguration -> "already submitted\nincoming"; else -> "incoming" }
            assertEquals(expected, draft.input)
            assertEquals(expected, store.composerDrafts.read(id).text)
            assertEquals(id, drafts.sharedImportSession("request"))
            assertEquals(if (failConfiguration) 0L else 1L, owner.state.value.acceptedMessages)
            assertEquals(if (failConfiguration) 1 else 0, failures.size)
            // Replaying the original submitted snapshot cannot append a second message.
            owner.send("already submitted", draft = receipt).join()
            assertEquals(if (failConfiguration) 0L else 1L, owner.state.value.acceptedMessages)
            assertEquals(expected, store.composerDrafts.read(id).text)
        } finally { release.countDown(); scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close(); root.deleteRecursively() }
    }

    @Test fun shareCommittedAfterSnapshotButBeforeSendAdmissionRejectsStaleSend() = runBlocking {
        val root = Files.createTempDirectory("share-before-send").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val owner = ChatSessionOwner(scope, { HostToolBridgeRoot(budget).initialize { store } }, { error("Stale send must not validate") })
            owner.open().join()
            val id = requireNotNull(owner.state.value.sessionId)
            val drafts = owner.composerDrafts
            drafts[id].edit("original"); drafts.checkpoint()
            val receipt = drafts.receipt(id)
            importSharedContentOnce(SharedContent("incoming", emptyList()), drafts, id, "request") { error("No IO") }
            owner.send("original", draft = receipt).join()
            drafts.reconcile(id)
            assertEquals(0L, owner.state.value.acceptedMessages)
            assertNull(owner.state.value.error)
            assertEquals("original\nincoming", drafts[id].input)
            assertEquals(drafts[id].input, store.composerDrafts.read(id).text)
            assertEquals(id, drafts.sharedImportSession("request"))
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close(); root.deleteRecursively() }
    }

    @Test fun receiptForSendRunsBeforeSendAndStartPublishesUserMessageImmediately() = runBlocking {
        val root = Files.createTempDirectory("send-immediate-publish").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val chatEntered = CompletableDeferred<Unit>()
        val releaseChat = CountDownLatch(1)
        val provider = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow {
                events += "provider"
                chatEntered.complete(Unit)
                check(releaseChat.await(5, TimeUnit.SECONDS))
                emit(Events.started("response", "model")); emit(Events.text(0, "ok")); emit(Events.end(0))
                emit(Events.finished(FinishReason.STOP))
            }
        }
        try {
            val service = HostToolBridgeRoot(budget).initialize { store }
            val owner = ChatSessionOwner(scope, { service }, {
                events += "config"
                OpenAiRunSnapshot(OpenAiProviderSettings("chat", "https://example.invalid/v1", "model"), NoAuthCredentials)
            }, targetForRun = { ModelTarget("chat", provider, NoAuthCredentials) })
            owner.open().join()
            val id = requireNotNull(owner.state.value.sessionId)
            val drafts = owner.composerDrafts
            drafts[id].edit("instant message")
            val pendingSend = drafts.receiptForSend(id)
            assertNull(pendingSend.pendingFlush)
            val sendJob = owner.send(
                drafts[id].input,
                draft = pendingSend.receipt,
                beforeSend = { events += "beforeSend" },
            )
            withTimeout(5_000) { chatEntered.await() }
            assertEquals(listOf("beforeSend", "config", "provider"), events)
            val lastMessage = owner.state.value.messages.lastOrNull()
            assertNotNull(lastMessage)
            assertEquals(Role.USER, lastMessage!!.role)
            assertTrue(lastMessage.parts.filterIsInstance<ContentPart.Text>().any { it.text == "instant message" })
            assertEquals(1L, owner.state.value.acceptedMessages)
            assertEquals(pendingSend.receipt, owner.state.value.acceptedDraft)
            releaseChat.countDown()
            sendJob.join()
            withTimeout(5_000) { while (owner.state.value.active) delay(10) }
        } finally {
            releaseChat.countDown()
            scope.coroutineContext[Job]!!.cancelAndJoin()
            budget.close()
            store.close()
            root.deleteRecursively()
        }
    }
}
