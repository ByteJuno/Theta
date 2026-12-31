package io.github.bytejuno.thetacore.chat

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.ledger.DocumentLimits
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ComposerTextReviewTest {
    @get:Rule val temp = TemporaryFolder()
    private val exact = "a".repeat(31_998) + "😀"
    private val pasted = exact + "尾"
    private val ready = ChatState(loading = false, sessionId = "s")

    @Test fun reviewingBlocksTheOldMessageAndSpeechButDoesNotDisableStop() {
        val draft = ChatComposerDraft()
        val before = draft.textVersion
        assertTrue(canDeliverAssistantSpeech("s", ready.acceptedMessages, before, ready, draft))
        draft.edit(pasted)
        assertFalse(canDeliverAssistantSpeech("s", ready.acceptedMessages, before, ready, draft))
        val first = requireNotNull(draft.review)
        draft.dismissReview(first)
        draft.edit(exact)
        assertEquals(32_000, draft.input.length)
        assertNull(draft.review)
        val version = draft.textVersion
        draft.edit(pasted)
        val review = requireNotNull(draft.review)
        assertEquals(pasted, review.text)
        assertEquals(exact, draft.input)
        assertEquals(version, draft.textVersion)
        assertFalse(chatComposerAvailability(ready, false, draft).send)
        assertTrue(chatComposerAvailability(ready.copy(active = true), false, draft).stop)
        draft.dismissReview(first)
        assertSame(review, draft.review)
        assertFalse(draft.applyReview(review, false))
        review.change("改后")
        assertTrue(draft.applyReview(review, false))
        assertEquals("改后", draft.input)
        assertNotEquals(version, draft.textVersion)
        assertFalse(draft.applyReview(review, true))
        assertTrue(chatComposerAvailability(ready, false, draft).send)
    }

    @Test fun documentConversionChecksLatestQuotaUnicodeAndImportState() {
        val draft = ChatComposerDraft("keep")
        draft.edit(pasted)
        val review = requireNotNull(draft.review)
        val upper = "😀".repeat(DocumentLimits.CHARACTERS / 2)
        review.change(upper)
        assertTrue(review.canApplyTo(draft, true))
        assertFalse(review.canApplyTo(draft, false))
        review.change(upper + "x")
        assertTrue(review.rejected)
        assertFalse(draft.applyReview(review, true))
        for (invalid in listOf(" ", "bad\u0000text", "\ud83d", "\ude00")) {
            review.change(invalid)
            assertFalse(draft.applyReview(review, true))
            assertFalse(draft.applyReview(review, false))
        }
        review.change(pasted)
        draft.documents = List(DocumentLimits.PER_MESSAGE) { ComposerDocument("id$it", "note", "text/plain", 1, "n") }
        assertFalse(draft.applyReview(review, true))
        assertEquals("keep", draft.input)
        draft.documents = draft.documents.dropLast(1)
        draft.importing = true
        assertFalse(draft.applyReview(review, true))
        draft.importing = false
        assertTrue(draft.applyReview(review, true))
        assertEquals("", draft.input)
        assertEquals(DocumentLimits.PER_MESSAGE, draft.documents.size)
        val document = draft.documents.last()
        assertEquals(pasted, document.text)
        assertEquals(pasted.toByteArray().size.toLong(), document.size)
        assertEquals("text/plain", document.mime)
        assertEquals("paste.txt", document.name)
    }

    @Test fun draftSwitchCheckpointOldReceiptAndEvictionNeverApplyUnreviewedText() {
        AndroidAgentStore.open(temp.newFolder(), BundledSQLiteDriver()).use { store ->
            val drafts = ChatComposerDrafts { store.composerDrafts }
            val id = store.sessionMetadata.newComposer(quick = false)
            val other = store.sessionMetadata.newComposer(quick = true)
            val draft = drafts[id]
            draft.edit("old")
            draft.edit(pasted)
            val pending = requireNotNull(draft.review)
            drafts[other].edit("unrelated")
            assertFalse(drafts[other].applyReview(pending, true))
            assertSame(pending, drafts[id].review)
            drafts.checkpoint()
            val onDisk = ChatComposerDrafts { store.composerDrafts }[id]
            assertNull(onDisk.review)
            assertEquals("old", onDisk.input)
            assertTrue(onDisk.documents.isEmpty())
            draft.acknowledge(ChatDraftReceipt(id, draft.textVersion, emptySet()))
            assertEquals("", draft.input)
            assertFalse(draft.applyReview(pending, true))
            draft.dismissReview(pending)
            draft.edit("new")
            draft.edit(pasted)
            val newer = requireNotNull(draft.review)
            draft.edit("changed elsewhere")
            draft.edit("new")
            assertFalse(draft.applyReview(newer, true))
            drafts.evict(id)
            assertNull(draft.review)
            assertFalse(draft.applyReview(newer, true))
            assertEquals("unrelated", drafts[other].input)
        }
    }

    @Test fun onlyConfirmedDocumentAndExistingAttachmentsSurviveReopening() {
        AndroidAgentStore.open(temp.newFolder(), BundledSQLiteDriver()).use { store ->
            val drafts = ChatComposerDrafts { store.composerDrafts }
            val id = store.sessionMetadata.newComposer(quick = true)
            val draft = drafts[id]
            draft.edit(pasted)
            drafts.retain(id, draft).close()
            assertSame(draft, drafts[id])
            draft.images = listOf(PendingUserImage("pic", "image/png", byteArrayOf(1, 2)))
            assertTrue(draft.applyReview(requireNotNull(draft.review), true))
            drafts.checkpoint()
            val restored = ChatComposerDrafts { store.composerDrafts }[id]
            assertEquals(pasted, restored.documents.single().text)
            assertArrayEquals(byteArrayOf(1, 2), restored.images.single().bytes)
            assertEquals("", restored.input)
            assertNull(restored.review)
            assertTrue(chatComposerAvailability(ready.copy(sessionId = id), false, restored).send)
        }
    }
}
