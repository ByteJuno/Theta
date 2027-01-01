package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.voice.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h720dp-mdpi")
class SpeechEditsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val draft = ChatComposerDraft("提醒我\n")
    private val words = DictatedText("  明天去公园  ", "明天去公园。")
    private var session by mutableStateOf("chat")
    private var accepted by mutableLongStateOf(0L)
    private var writable by mutableStateOf(true)
    private lateinit var actions: SpeechEdits

    private fun withDraft(block: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent { actions = rememberSpeechEdits(draft, session, accepted) { writable } }
            rule.runOnIdle { actions.append(words) }
            rule.runOnIdle { assertNotNull(actions.restore) }
            block()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun onlyLastCorrectionIsRevertedWithoutChangingAttachments() = withDraft {
        val image = PendingUserImage("a", "image/png", byteArrayOf(1))
        val document = ComposerDocument("b", "note.txt", "text/plain", 1L, "x")
        val first = requireNotNull(actions.restore)
        rule.runOnIdle {
            draft.images = listOf(image)
            draft.documents = listOf(document)
            actions.append(DictatedText("再去车站", "再去车站。"))
            first()
            assertEquals("提醒我\n明天去公园。 再去车站。", draft.input)
        }
        rule.runOnIdle {
            val last = requireNotNull(actions.restore)
            val version = draft.textVersion
            last()
            assertNotEquals(version, draft.textVersion)
            val restored = draft.textVersion
            last()
            assertEquals(restored, draft.textVersion)
            assertEquals("提醒我\n明天去公园。 再去车站", draft.input)
            assertSame(image, draft.images.single())
            assertSame(document, draft.documents.single())
        }
        rule.runOnIdle { assertNull(actions.restore) }
    }

    @Test fun typingEvenTheSameTextBackInvalidatesOldAction() = withDraft {
        val stale = requireNotNull(actions.restore)
        rule.runOnIdle {
            val inserted = draft.input
            draft.edit("改好了")
            stale()
            assertEquals("改好了", draft.input)
            draft.edit(inserted)
            stale()
            assertEquals(inserted, draft.input)
        }
        rule.runOnIdle { assertNull(actions.restore) }
    }

    @Test fun sameLengthPrefixEditInvalidatesOldAction() = withDraft {
        val stale = requireNotNull(actions.restore)
        rule.runOnIdle {
            draft.edit("提醒我" + Char(10) + "明天去商场。")
            stale()
            assertEquals("提醒我" + Char(10) + "明天去商场。", draft.input)
        }
        rule.runOnIdle { assertNull(actions.restore) }
    }

    @Test fun unchangedOrManuallyReviewedTextDoesNotOfferRestore() = withDraft {
        rule.runOnIdle { actions.append(DictatedText("  备注 ", "备注")) }
        rule.runOnIdle {
            assertNull(actions.restore)
            actions.append(DictatedText("预览已确认"))
        }
        rule.runOnIdle { assertNull(actions.restore) }
    }

    @Test fun sentReceiptBeforeVersionRefreshCannotResurrectWords() = withDraft {
        rule.runOnIdle {
            val stale = requireNotNull(actions.restore)
            draft.acknowledge(ChatDraftReceipt(session, draft.textVersion, emptySet()))
            stale()
            assertEquals("", draft.input)
        }
        rule.runOnIdle { assertNull(actions.restore) }
    }

    @Test fun changingWindowsOrAcceptingMessageInvalidatesEvenCapturedCallbacks() = withDraft {
        val original = actions
        rule.runOnIdle { session = "other" }
        rule.runOnIdle { session = "chat" }
        rule.runOnIdle {
            original.append(words)
            requireNotNull(original.restore)()
            assertEquals("提醒我\n明天去公园。", draft.input)
            assertNull(actions.restore)
            actions.append(words)
        }
        val second = rule.runOnIdle { requireNotNull(actions.restore).also { accepted++ } }
        rule.runOnIdle {
            second()
            assertEquals("提醒我\n明天去公园。 明天去公园。", draft.input)
            assertNull(actions.restore)
        }
    }

    @Test fun permissionsAndPasteReviewAreCheckedAgainOnClick() = withDraft {
        val original = requireNotNull(actions.restore)
        rule.runOnIdle {
            writable = false
            original()
            actions.append(words)
            assertEquals("提醒我\n明天去公园。", draft.input)
        }
        rule.runOnIdle { assertNull(actions.restore); writable = true }
        rule.runOnIdle {
            draft.edit("x".repeat(COMPOSER_TEXT_LIMIT + 1))
            original()
            assertNotNull(draft.review)
            assertEquals("提醒我\n明天去公园。", draft.input)
        }
        rule.runOnIdle { assertNull(actions.restore) }
    }

    @Test fun remoteCorrectionWaitsForReviewAndCannotAppendBehindTheDialog() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val appended = mutableListOf<DictatedText>()
        lateinit var voice: SpeechReviewActions
        try {
            activity.setContent {
                ThetaTheme {
                    voice = rememberSpeechReview(true, "remote", { appended.add(it) }, reviewCorrections = true)
                }
            }
            rule.runOnIdle {
                voice.recognized(DictatedText("原文", "校对结果"))
                voice.recognized(DictatedText("第二条"))
            }
            rule.mainClock.advanceTimeBy(850)
            rule.onNode(hasSetTextAction()).assertTextContains("校对结果")
            rule.onNodeWithText(activity.getString(R.string.file_voice_restore)).performClick()
            rule.runOnIdle { assertTrue(appended.isEmpty()) }
            rule.onNodeWithText(activity.getString(R.string.file_voice_insert)).performClick()
            rule.runOnIdle { assertEquals(listOf(DictatedText("原文")), appended) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun insufficientSpaceForEitherVariantOpensReviewBeforeInsertion() {
        val prefix = "x".repeat(COMPOSER_TEXT_LIMIT - 4)
        assertTrue(DictatedText("太长了呀", "短句").needsSpaceReview(prefix))
        assertTrue(DictatedText("短句", "太长了呀").needsSpaceReview(prefix))
        assertFalse(DictatedText("短句", "短句。").needsSpaceReview(prefix))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun materialComposerRestoresFromRecognizedPair() = exercise(UiStyle.MATERIAL3, 1f)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun narrowHyperComposerRestoresFromRecognizedPair() = exercise(UiStyle.HYPER, 1.45f)

    private fun exercise(style: UiStyle, scale: Float) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            lateinit var voice: SpeechReviewActions
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        val edits = rememberSpeechEdits(draft, session, accepted) { writable }
                        voice = rememberSpeechReview(true, draft.input, edits.append)
                        val ui = ChatUiSnapshot(ChatState(loading = false, sessionId = session), ModelSelectionState(),
                            ChatApprovalSettings(), ChatPersonaState(busy = false), "", ChatDraftSnapshot(draft.input, emptyList(), null), 0)
                        val callbacks = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, draft::edit, {}, {}, {},
                            { fail("Unexpected send") }, {}, {}, {}, {}, {}, {}, {}, { _, _, _ -> }, { _, _, _ -> },
                            { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null }, speechEdits = edits)
                        Column(Modifier.fillMaxSize()) {
                            Spacer(Modifier.weight(1f))
                            ChatComposerSurface(false, ui, callbacks)
                        }
                    }
                }
            }
            fun undo() = rule.onNodeWithText(activity.getString(R.string.file_voice_restore))
            undo().assertDoesNotExist()
            rule.runOnIdle { voice.recognized(words) }
            rule.mainClock.advanceTimeBy(800)
            undo().assertIsDisplayed()
            rule.onNode(hasSetTextAction()).assertTextContains("提醒我\n明天去公园。")
            System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                val file = File(dir, "dictation-restore-$style.png")
                file.parentFile.mkdirs()
                file.outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            undo().performClick()
            rule.onNode(hasSetTextAction()).assertTextContains("提醒我\n明天去公园")
            undo().assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
