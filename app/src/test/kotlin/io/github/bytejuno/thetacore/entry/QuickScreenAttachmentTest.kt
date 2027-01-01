package io.github.bytejuno.thetacore.entry

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.chat.readChatScreenFrame
import io.github.bytejuno.thetacore.chat.ValidatedUserImage
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.screen.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QuickScreenAttachmentTest {
    @Test fun missingScreenshotToolLeavesTheAssistantTransientAndRetryable() = runBlocking {
        val root = Files.createTempDirectory("quick-missing").toFile()
        val store = AndroidAgentStore.open(root, androidx.sqlite.driver.bundled.BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        try {
            val service = HostToolBridgeRoot(budget).initialize { store }
            store.createHistory("existing").close()
            store.sessionMetadata.selectChat("existing")
            val id = store.sessionMetadata.newComposer(quick = true)
            repeat(2) {
                try { captureQuickAttachment(service, id) { error("No image expected") }; fail("Missing capture tool") }
                catch (_: IllegalStateException) { }
                assertFalse(store.sessionMetadata.hasSession(id))
                assertTrue(store.sessionMetadata.isQuickDraft(id))
                assertTrue(store.records().isEmpty())
                assertEquals("existing", store.initialChatId())
            }
            val backend = object : ScreenControlBackend {
                override val ready = true
                override suspend fun execute(action: ScreenAction): ScreenReply {
                    check(store.sessionMetadata.hasSession(id))
                    return ScreenReply(ToolResult(effect = ToolEffect.NONE).withContent(
                        listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/png", byteArrayOf(1, 2, 3)))))
                }
            }
            service.catalog.registerHost(QuickEntryContract.CAPTURE_TOOL, "1",
                ScreenTool("screen_capture", ScreenController(backend, backend, { "unavailable" })))
            val result = captureQuickAttachment(service, id) { ValidatedUserImage("image/png", 1, 1, it) }
            assertArrayEquals(byteArrayOf(1, 2, 3), result.bytes)
            assertEquals(id, store.records().single().input.sessionId)
            assertTrue(store.sessionMetadata.isQuickDraft(id))
            assertEquals(listOf("existing"), store.sessionIds())
            assertEquals("existing", store.initialChatId())
        } finally { budget.close(); store.close(); root.deleteRecursively() }
    }

    @Test fun productionTimeoutReturnsWhileWorkerAndScreenLeaseRemainOwned() = runBlocking {
        val root = Files.createTempDirectory("quick-timeout").toFile()
        val store = AndroidAgentStore.open(root, androidx.sqlite.driver.bundled.BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var capture: Deferred<Throwable?>? = null
        try {
            val backend = object : ScreenControlBackend {
                override val ready = true
                override suspend fun execute(action: ScreenAction): ScreenReply {
                    entered.countDown()
                    while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                    return ScreenReply(ToolResult("late", effect = ToolEffect.NONE))
                }
            }
            val tool = ScreenTool("screen_capture", ScreenController(backend, backend, { "unavailable" }))
            assertEquals(30_000L, tool.spec.timeoutMs)
            val service = HostToolBridgeRoot(budget).initialize(screenTools = listOf(tool)) { store }
            store.createHistory("session").close()
            capture = async(Dispatchers.Default) {
                try { captureQuickAttachment(service, "session") { error("No late attachment") }; null }
                catch (e: Exception) { e }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(withTimeout(35_000) { capture.await() } is IllegalStateException)
            val record = store.records().single()
            assertEquals(Status.TIMED_OUT, record.state)
            assertEquals(InstanceState.UNCONFIRMED, record.instance!!.state)
            assertEquals(1, budget.occupiedSlots())
            assertNotNull(service.catalog.frozen(record.input.runId))
            release.countDown()
            withTimeout(5_000) { service.awaitObservedExit(record.callId) }
            assertEquals(0, budget.occupiedSlots())
            assertEquals(Status.TIMED_OUT, service.ledger.get(record.callId)!!.state)
            assertNull(service.catalog.frozen(record.input.runId))
        } finally {
            release.countDown(); capture?.cancelAndJoin()
            budget.close(); store.close(); root.deleteRecursively()
        }
    }

    private suspend fun fixture(backend: ScreenControlBackend, block: suspend (HostToolExecutionService) -> Unit) {
        val root = Files.createTempDirectory("quick-screen").toFile()
        val store = AndroidAgentStore.open(root, androidx.sqlite.driver.bundled.BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        try {
            val controller = ScreenController(backend, backend, { "unavailable" })
            val service = HostToolBridgeRoot(budget).initialize(screenTools = listOf(ScreenTool("screen_capture", controller))) { store }
            store.createHistory("session").close()
            block(service)
        } finally { budget.close(); store.close(); root.deleteRecursively() }
    }

    @Test fun explicitCaptureUsesLedgerThenValidatesMediaWithoutModelOrTree() = runBlocking {
        var calls = 0
        val bytes = byteArrayOf(1, 2, 3)
        val backend = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply {
                calls++; assertEquals("screen_capture", action.name)
                return ScreenReply(ToolResult(effect = ToolEffect.NONE).withContent(
                    listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/png", bytes))))
            }
        }
        fixture(backend) { service ->
            assertEquals(0, calls)
            var validations = 0
            val image = captureQuickAttachment(service, "session") {
                validations++; assertArrayEquals(bytes, it); ValidatedUserImage("image/png", 1, 1, it)
            }
            assertEquals(1, calls); assertEquals(1, validations); assertArrayEquals(bytes, image.bytes)
            assertTrue(service.ledger.pendingApprovals().isEmpty())
        }
    }

    @Test fun timelinePreviewRequiresTheCurrentSessionAndTheSameLedgerRecord() = runBlocking {
        val bytes = byteArrayOf(1, 2, 3)
        val backend = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction) = ScreenReply(ToolResult(effect = ToolEffect.NONE)
                .withContent(listOf(ToolContent.Media(ToolMediaKind.IMAGE, "image/jpeg", bytes))))
        }
        fixture(backend) { service ->
            captureQuickAttachment(service, "session") { ValidatedUserImage("image/jpeg", 1, 1, it) }
            val record = requireNotNull(service.sessionStore).records().single()
            val current = ChatState(sessionId = "session", records = mapOf(record.callId to record))
            assertArrayEquals(bytes, readChatScreenFrame(service.ledger, current, record))
            assertNull(readChatScreenFrame(service.ledger, current.copy(sessionId = "other"), record))
            assertNull(readChatScreenFrame(service.ledger, current.copy(records = emptyMap()), record))
            assertNull(readChatScreenFrame(service.ledger, current, record.copy(revision = record.revision + 1)))
        }
    }

    @Test fun unavailableCaptureNeverCreatesAnAttachment() = runBlocking {
        val backend = object : ScreenControlBackend {
            override val ready = false
            override suspend fun execute(action: ScreenAction): ScreenReply = error("Unavailable backend must not execute")
        }
        fixture(backend) { service ->
            try { captureQuickAttachment(service, "session") { error("No bytes to validate") }; fail("Must fail") }
            catch (_: IllegalStateException) { }
        }
    }
}
