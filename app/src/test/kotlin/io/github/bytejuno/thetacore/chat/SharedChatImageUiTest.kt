package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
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
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharedChatImageUiTest {
    @get:Rule val rule = createEmptyComposeRule()
    @Test fun sharedImageAndPreviewInEnglish() = image(false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun sharedImageAndPreviewInChineseLargeText() = image(true)

    private fun image(zh: Boolean) {
        val root = Files.createTempDirectory("shared-chat-image").toFile()
        val budget = PluginExecutionBudget()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try { AndroidAgentStore.open(root, BundledSQLiteDriver()).use { store ->
            val service = runBlocking { HostToolBridgeRoot(budget).initialize { store } }
            val bitmap = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                drawColor(Color.rgb(45, 90, 180))
                drawCircle(45f, 45f, 25f, Paint().apply { color = Color.YELLOW })
                drawRect(85f, 25f, 140f, 80f, Paint().apply { color = Color.WHITE })
            }
            val bytes = ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
            val ref = runBlocking { HostBlobStore({ service }).putBytes("image/png", bytes) }
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val draft = ChatComposerDraft("keep this question")
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (zh) 1.6f else 1f)) {
                    ThetaTheme(systemDark = zh) { Surface {
                        UserChatImage(SdkProtocolBridge.toProtoBlob(ref), "s", attach = { load ->
                            runBlocking { draft.attachHistoryImage({ true }, load) }
                        }) { session, id -> readChatMedia(service, session, id) }
                    } }
                }
            }
            val description = activity.getString(R.string.chat_image_user_description)
            rule.waitUntil(10000) { rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription(description).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_image_unavailable)).assertDoesNotExist()
            rule.onNodeWithContentDescription(description).performClick()
            rule.onNode(isDialog()).assertIsDisplayed()
            val close = rule.onNodeWithText(activity.getString(R.string.chat_close))
            close.assertIsDisplayed()
            System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                File(dir, if (zh) "shared-image-zh-dark-large.png" else "shared-image-en-light.png").outputStream().use {
                    check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            close.performClick()
            rule.onNode(isDialog()).assertDoesNotExist()
            assertTrue(draft.images.isEmpty())
            rule.onNodeWithContentDescription(description).performClick()
            rule.onNodeWithText(activity.getString(R.string.chat_image_attach_again)).assertIsDisplayed().performClick()
            rule.onNode(isDialog()).assertDoesNotExist()
            assertEquals("keep this question", draft.input)
            assertArrayEquals(bytes, draft.images.single().bytes)
            assertNotEquals(ref.id, draft.images.single().localId)
            assertFalse(draft.importing)
            runBlocking {
                var active = true
                draft.attachHistoryImage({ active }) { active = false; bytes }
                assertEquals(1, draft.images.size)
                assertNull(draft.error)
                draft.images = List(MAX_USER_IMAGES_PER_MESSAGE) { PendingUserImage(mimeType = "image/png", bytes = bytes) }
                draft.attachHistoryImage({ true }) { error("full drafts must not load another image") }
                assertEquals(R.string.chat_image_limit, draft.error)
                assertEquals(MAX_USER_IMAGES_PER_MESSAGE, draft.images.size)
                assertFalse(draft.importing)
            }
        } } finally { controller.pause().stop().destroy(); budget.close(); root.deleteRecursively() }
    }
}
