package io.github.bytejuno.thetacore.entry

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.chat.ValidatedUserImage
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.screen.*
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QuickScreenAttachmentTest {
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
