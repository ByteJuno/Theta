package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.chat.*
import java.io.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SharedContentTest {
    private val own = "io.github.bytejuno.thetacore"
    private fun parse(intent: Intent?) = parseSharedContent(intent, own)
    private fun value(intent: Intent) = (parse(intent) as SharedContentResult.Content).value
    private fun uri(index: Int = 1) = Uri.parse("content://external.files/$index")

    @Test fun selectionTakesOnlyThePlainTextAndRejectsMissingOrOversizedInput() {
        val action = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "ignored").putExtra(Intent.EXTRA_STREAM, uri())
            .putExtra(QuickEntryContract.EXTRA_AUTO_SEND, true)
        action.clipData = ClipData.newRawUri("ignored", uri())
        assertEquals(SharedContentResult.Invalid, parse(action))
        for (bad in listOf(" ", "\u0000", "x".repeat(32_001)))
            assertEquals(SharedContentResult.Invalid, parse(action.putExtra(Intent.EXTRA_PROCESS_TEXT, bad)))
        val chosen = "划词与提问\nHello"
        assertEquals(SharedContent(chosen, emptyList()), value(action.putExtra(Intent.EXTRA_PROCESS_TEXT, chosen)))
        assertEquals(SharedContentResult.Invalid, parse(action.setType("image/png")))
    }

    @Test fun textAndLinksRemainLiteralUnsentDrafts() = runBlocking {
        for (text in listOf("你好", "https://example.com/a?b=1", "<script>untrusted</script>")) {
            val parsed = value(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text))
            val draft = ChatComposerDraft("existing")
            importSharedContent(parsed, draft) { error("No IO for text") }
            assertEquals("existing\n$text", draft.input)
            assertTrue(draft.images.isEmpty()); assertFalse(draft.importing)
        }
    }

    @Test fun singleMultipleAndClipDataStreamsAreDeduplicatedAndBounded() {
        val single = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri())
        single.clipData = ClipData.newRawUri("shared", uri())
        assertEquals(listOf(uri()), value(single).uris)
        val multi = Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM,
            arrayListOf(uri(1), uri(2)))
        assertEquals(listOf(uri(1), uri(2)), value(multi).uris)
        assertEquals(SharedContentResult.Invalid, parse(Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList((1..9).map(::uri)))))
    }

    @Test fun invalidUrisEmptyAndMalformedIntentsNeverEscape() {
        assertEquals(SharedContentResult.Empty, parse(null))
        assertEquals(SharedContentResult.Empty, parse(Intent()))
        assertEquals(SharedContentResult.Empty, parse(Intent(Intent.ACTION_SEND)))
        assertEquals(SharedContentResult.Invalid, parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "x".repeat(32001))))
        for (uri in listOf("file:///data/data/private", "https://example.com/a.png", "content://",
            "content://0@external.files/1", "content://$own.XposedService/1", "content://external.files/1#part")) {
            assertEquals(uri, SharedContentResult.Invalid, parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))))
        }
        assertEquals(SharedContentResult.Invalid, parse(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Intent())))
    }

    @Test fun mixedImagesPdfAndCodeOnlyPopulateComposer() = runBlocking {
        val draft = ChatComposerDraft()
        val payload = SharedContent("Please review", (1..4).map(::uri))
        importSharedContent(payload, draft) { source -> when (source.lastPathSegment) {
            "1", "2" -> SharedAttachment.Image(PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(1)))
            "3" -> SharedAttachment.Document(ComposerDocument("pdf", "paper.pdf", "application/pdf", 10, "PDF text"))
            else -> SharedAttachment.Document(ComposerDocument("code", "main.kt", "text/plain", 7, "fun f()"))
        } }
        assertEquals("Please review", draft.input)
        assertEquals(2, draft.images.size); assertEquals(listOf("paper.pdf", "main.kt"), draft.documents.map { it.name })
    }

    @Test fun failedOrOverCapacityShareLeavesExistingDraftIntact() = runBlocking {
        for (limit in listOf(false, true)) {
            val draft = ChatComposerDraft("keep")
            if (limit) draft.images = (1..4).map { PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(1)) }
            val initial = draft.images
            try {
                importSharedContent(SharedContent("new", listOf(uri(), uri(2))), draft) {
                    if (!limit && it == uri(2)) throw SecurityException("permission revoked")
                    SharedAttachment.Image(PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(2)))
                }
                fail("Must reject")
            } catch (_: Exception) { }
            assertEquals("keep", draft.input); assertEquals(initial, draft.images); assertFalse(draft.importing)
        }
    }

    @Test fun concurrentDraftEditIsNeverReplacedByLateImport() = runBlocking {
        val draft = ChatComposerDraft("original")
        try {
            importSharedContent(SharedContent("incoming", listOf(uri())), draft) {
                draft.edit("new edit")
                SharedAttachment.Image(PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(1)))
            }
            fail("Must preserve concurrent edit")
        } catch (_: IllegalStateException) { }
        assertEquals("new edit", draft.input); assertTrue(draft.images.isEmpty())
    }

    @Test fun pickerObserverCannotClearEntryImportBusyState() = runBlocking {
        val draft = ChatComposerDraft()
        importSharedContent(SharedContent("incoming", listOf(uri())), draft) {
            draft.importing = false // A second surface's document picker reports itself idle.
            assertTrue(draft.importing)
            assertFalse(chatComposerAvailability(ChatState(loading = false, sessionId = "id"), false, draft).send)
            SharedAttachment.Image(PendingUserImage(mimeType = "image/png", bytes = byteArrayOf(1)))
        }
        assertFalse(draft.importing)
    }

    @Test fun parserEnvelopeRejectsTruncationOversizeAndTrailingData() {
        fun encoded(size: Int, bytes: ByteArray) = ByteArrayOutputStream().also { out -> DataOutputStream(out).use {
            it.writeUTF("IMAGE"); it.writeUTF("image/png"); it.writeInt(size); it.write(bytes)
        } }.toByteArray()
        for (bytes in listOf(encoded(3, byteArrayOf(1)), encoded(Int.MAX_VALUE, byteArrayOf()), encoded(1, byteArrayOf(1, 2)))) {
            assertThrows(Exception::class.java) { readSharedAttachmentResult(DataInputStream(bytes.inputStream())) }
        }
    }
}
