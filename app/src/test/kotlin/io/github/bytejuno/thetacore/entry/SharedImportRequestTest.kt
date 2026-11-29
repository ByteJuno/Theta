package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SharedImportRequestTest {
    private val uri get() = Uri.parse("content://external.files/one")
    private fun image() = SharedAttachment.Image(PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(1)))

    @Test fun sendBeforeShareRejectsConsumedTextUntilReceiptReconciliation() = checkConsumedSource(false)

    @Test fun sendDuringParsingRejectsConsumedTextUntilReceiptReconciliation() = checkConsumedSource(true)

    private fun checkConsumedSource(duringParsing: Boolean) = runBlocking {
        val root = Files.createTempDirectory("share-send-consumption").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("session").use { history ->
                val drafts = ChatComposerDrafts { store.composerDrafts }
                val draft = drafts["session"]
                draft.edit("already sent"); drafts.checkpoint()
                val receipt = drafts.receipt("session")
                if (!duringParsing) history.appendUserInput(draft.input, emptyList(), receipt)
                val content = SharedContent("incoming", if (duringParsing) listOf(uri) else emptyList())
                try {
                    importSharedContentOnce(content, drafts, "session", "request") {
                        history.appendUserInput(draft.input, emptyList(), receipt)
                        image()
                    }
                    fail("Consumed source text must reject the whole share")
                } catch (_: IllegalStateException) { }
                assertFalse(draft.importing)
                assertNull(drafts.sharedImportSession("request"))
                assertEquals("", store.composerDrafts.read("session").text)
                assertTrue(store.composerDrafts.read("session").images.isEmpty())
                assertEquals(receipt.textVersion, draft.textVersion)
                // Delayed lifecycle checkpoints must not persist the consumed UI text either.
                drafts.checkpoint()
                assertEquals("", store.composerDrafts.read("session").text)
                drafts.reconcile("session", receipt)
                assertEquals("", draft.input)
                importSharedContentOnce(content, drafts, "session", "request") { image() }
                drafts.reconcile("session", receipt)
                assertEquals("incoming", draft.input)
                assertEquals(draft.input, store.composerDrafts.read("session").text)
                assertEquals("session", drafts.sharedImportSession("request"))
            }
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test fun unsentEditSurvivesDelayedSendReceiptAndShareCommit() = runBlocking {
        val root = Files.createTempDirectory("share-new-edit").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("session").use { history ->
                val drafts = ChatComposerDrafts { store.composerDrafts }
                val draft = drafts["session"]
                draft.edit("sent"); drafts.checkpoint()
                val receipt = drafts.receipt("session")
                history.appendUserInput(draft.input, emptyList(), receipt)
                draft.edit("new unsent edit")
                importSharedContentOnce(SharedContent("incoming", emptyList()), drafts, "session", "request") { error("No IO") }
                drafts.reconcile("session", receipt)
                assertEquals("new unsent edit\nincoming", draft.input)
                assertEquals(draft.input, store.composerDrafts.read("session").text)
            }
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test fun sameTextEditedDuringParsingIsStillANewVersionAndRemainsRetryable() = runBlocking {
        val root = Files.createTempDirectory("share-edit-identity").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("session").close()
            val drafts = ChatComposerDrafts { store.composerDrafts }
            val draft = drafts["session"]
            draft.edit("keep"); drafts.checkpoint()
            val content = SharedContent("incoming", listOf(uri))
            try {
                importSharedContentOnce(content, drafts, "session", "request") {
                    draft.edit("intervening edit"); draft.edit("keep")
                    drafts.checkpoint()
                    image()
                }
                fail("An intervening edit must not be replaced even if its text matches")
            } catch (_: IllegalStateException) { }
            assertNull(drafts.sharedImportSession("request"))
            assertEquals("keep", draft.input)
            assertEquals("keep", store.composerDrafts.read("session").text)
            importSharedContentOnce(content, drafts, "session", "request") { image() }
            assertEquals("keep\nincoming", draft.input)
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test fun pickerCompletionDuringMixedShareRejectsWholeImportAndCanRetry() = runBlocking {
        for (lateDocuments in listOf(false, true)) {
            val root = Files.createTempDirectory("share-picker-capacity").toFile()
            val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
            try {
                store.createHistory("session").close()
                val drafts = ChatComposerDrafts { store.composerDrafts }
                val draft = drafts["session"]
                draft.edit("keep"); drafts.checkpoint()
                val request = restoredShareRequestId(null)
                val loaded = CompletableDeferred<Unit>()
                val resume = CompletableDeferred<Unit>()
                val incoming = SharedContent("incoming", (1..5).map { Uri.parse("content://external.files/$it") })
                val pending = async {
                    try {
                        importSharedContentOnce(incoming, drafts, "session", request) { source ->
                            if (source.lastPathSegment == "5") {
                                loaded.complete(Unit); resume.await()
                                if (lateDocuments) image() else SharedAttachment.Document(
                                    ComposerDocument("shared-doc", "shared.txt", "text/plain", 4, "body"))
                            } else if (lateDocuments) SharedAttachment.Document(
                                ComposerDocument("shared-${source.lastPathSegment}", "shared.txt", "text/plain", 4, "body"))
                            else image()
                        }
                        fail("The full merge must reject overflow")
                    } catch (_: IllegalArgumentException) { }
                }
                loaded.await()
                // Simulate the existing picker callback while the last shared item waits on IO.
                if (lateDocuments) draft.documents = (1..4).map { ComposerDocument("picked-$it", "picked.txt", "text/plain", 4, "body") }
                else draft.images = (1..4).map { image().value }
                drafts.checkpoint()
                val pickedImages = draft.images.map { it.localId }
                val pickedDocuments = draft.documents.map { it.id }
                resume.complete(Unit); pending.await()
                assertFalse(draft.importing)
                assertEquals("keep", draft.input)
                assertNull(drafts.sharedImportSession(request))
                val restored = ChatComposerDrafts { store.composerDrafts }["session"]
                assertEquals(pickedImages, draft.images.map { it.localId })
                assertEquals(pickedImages, restored.images.map { it.localId })
                assertEquals(pickedDocuments, draft.documents.map { it.id })
                assertEquals(pickedDocuments, restored.documents.map { it.id })
                assertEquals("keep", restored.input)
                draft.images = emptyList(); draft.documents = emptyList(); drafts.checkpoint()
                importSharedContentOnce(SharedContent("incoming", listOf(uri)), drafts, "session", request) { image() }
                assertEquals("keep\nincoming", draft.input)
                assertEquals(draft.images.map { it.localId }, store.composerDrafts.read("session").images.map { it.id })
            } finally { store.close(); root.deleteRecursively() }
        }
    }

    @Test fun successfulImportPublishesOtherStoredAttachmentsToMemory() = runBlocking {
        val root = Files.createTempDirectory("share-merged-snapshot").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("session").close()
            val stale = ChatComposerDrafts { store.composerDrafts }
            stale["session"]
            val other = ChatComposerDrafts { store.composerDrafts }
            other["session"].images = listOf(image().value)
            other.checkpoint()
            importSharedContentOnce(SharedContent("incoming", listOf(uri)), stale, "session", restoredShareRequestId(null)) { image() }
            assertEquals(2, stale["session"].images.size)
            assertEquals(store.composerDrafts.read("session").images.map { it.id }, stale["session"].images.map { it.localId })
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test fun completionAfterSavedStateSurvivesDatabaseReopenAndRepeatedRecreation() = runBlocking {
        val root = Files.createTempDirectory("share-recreate").toFile()
        var store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("first").close()
            store.createHistory("other").close()
            val request = restoredShareRequestId(null)
            val saved = Bundle().apply { putString("share_request_id", request) }
            val drafts = ChatComposerDrafts { store.composerDrafts }
            drafts["first"].edit("existing")
            val content = SharedContent("shared once", listOf(uri))
            importSharedContentOnce(content, drafts, "first", request) { image() }
            store.close()
            store = AndroidAgentStore.open(root, BundledSQLiteDriver())
            repeat(2) {
                val restored = ChatComposerDrafts { store.composerDrafts }
                // The saved Activity had no session yet; another surface has since selected one.
                importSharedContentOnce(content, restored, "other", restoredShareRequestId(saved)) { error("Already consumed") }
                assertEquals("existing\nshared once", restored["first"].input)
                assertEquals(1, restored["first"].images.size)
                assertEquals("", restored["other"].input)
            }
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test fun interruptedImportHasNoReceiptAndResumesAfterRotation() = runBlocking {
        val root = Files.createTempDirectory("share-pending").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("session").close()
            val drafts = ChatComposerDrafts { store.composerDrafts }
            val request = restoredShareRequestId(null)
            val saved = Bundle().apply { putString("share_request_id", request) }
            val entered = CompletableDeferred<Unit>()
            val content = SharedContent("once", listOf(uri))
            val pending = launch {
                importSharedContentOnce(content, drafts, "session", request) { entered.complete(Unit); awaitCancellation() }
            }
            entered.await()
            assertNull(drafts.sharedImportSession(request))
            drafts.checkpoint()
            pending.cancelAndJoin()
            assertFalse(drafts["session"].importing)
            assertEquals("", store.composerDrafts.read("session").text)
            val restored = ChatComposerDrafts { store.composerDrafts }
            importSharedContentOnce(content, restored, "session", restoredShareRequestId(saved)) { image() }
            assertEquals("once", restored["session"].input)
            assertEquals(1, restored["session"].images.size)
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test fun separateIdenticalSharesBothAppendButRepeatedDeliveryDoesNot() = runBlocking {
        val root = Files.createTempDirectory("share-identities").toFile()
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("session").close()
            val drafts = ChatComposerDrafts { store.composerDrafts }
            val first = restoredShareRequestId(null)
            val second = restoredShareRequestId(null)
            assertNotEquals(first, second)
            val content = SharedContent("same", emptyList())
            for (request in listOf(first, first, second, second))
                importSharedContentOnce(content, drafts, "session", request) { error("No IO") }
            assertEquals("same\nsame", drafts["session"].input)
            // Editing away content does not erase its delivery receipt.
            drafts["session"].edit(""); drafts.checkpoint()
            importSharedContentOnce(content, ChatComposerDrafts { store.composerDrafts }, "session", first) { error("No IO") }
            assertEquals("", store.composerDrafts.read("session").text)
        } finally { store.close(); root.deleteRecursively() }
    }

    @Test fun failedTransactionRollsBackDraftAndReceiptWithoutPublishingInMemory() = runBlocking {
        val root = Files.createTempDirectory("share-rollback").toFile()
        var store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        try {
            store.createHistory("session").close()
            val drafts = ChatComposerDrafts { store.composerDrafts }
            drafts["session"].edit("keep"); drafts.checkpoint()
            val request = restoredShareRequestId(null)
            try {
                importSharedContentOnce(SharedContent("new", listOf(uri)), drafts, "session", request) {
                    SharedAttachment.Document(ComposerDocument("invalid", "", "text/plain", 1, "body"))
                }
                fail("Invalid document must roll back the SQLite transaction")
            } catch (_: IllegalArgumentException) { }
            assertEquals("keep", drafts["session"].input)
            assertTrue(drafts["session"].documents.isEmpty())
            store.close(); store = AndroidAgentStore.open(root, BundledSQLiteDriver())
            assertNull(store.composerDrafts.sharedImportSession(request))
            assertEquals("keep", store.composerDrafts.read("session").text)
        } finally { store.close(); root.deleteRecursively() }
    }
}
