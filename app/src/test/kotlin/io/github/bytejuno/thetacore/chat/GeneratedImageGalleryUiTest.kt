package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.StoredPrivateImage
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GeneratedImageGalleryUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun landscape(index: Int): ByteArray {
        val colors = listOf(
            listOf("#245A7E", "#F4B383", "#416586", "#203D58"),
            listOf("#13204F", "#8A7DBF", "#505399", "#262C58"),
            listOf("#44877C", "#C9E5C5", "#58948D", "#205650"),
            listOf("#AF5648", "#FFD7A0", "#DB8761", "#7B423A"),
        )[index].map(Color::parseColor)
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        Canvas(bitmap).apply {
            paint.shader = LinearGradient(0f, 0f, 0f, 385f, colors[0], colors[1], Shader.TileMode.CLAMP)
            drawRect(0f, 0f, 512f, 512f, paint)
            paint.shader = null
            paint.color = Color.rgb(255, 240, 200)
            drawCircle(138f + 70f * index, 159f, 60f, paint)
            repeat(3) { layer ->
                paint.color = colors[if (layer == 0) 2 else 3]
                paint.alpha = if (layer == 1) 125 else 255
                val height = 280f + 61 * layer
                drawPath(Path().apply {
                    moveTo(0f, height)
                    for (step in 0..10) lineTo(52f * step,
                        height + 67f * kotlin.math.sin(step * 0.73f + layer * 2f + index))
                    lineTo(512f, 512f); lineTo(0f, 512f); close()
                }, paint)
            }
        }
        return ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
    }

    private class Source(val data: List<ByteArray>) : GallerySource {
        val content = listOf("海边日落与群山", "星夜下的山谷", "雨后的青山", "沙丘上的落日").mapIndexed { i, prompt ->
            GeneratedImageGalleryItem(StoredPrivateImage("s$i", "$i", data[i].size.toLong(),
                1797235200000L - 86400000L * i, if (i < 2) "Aurora" else "Canvas"),
                if (i % 2 == 0) "旅行手记" else "插画练习", prompt)
        }.toMutableList()
        @Volatile var failList = false
        @Volatile var damaged = false
        @Volatile var failDelete = false
        @Volatile var loads = 0
        override suspend fun list(): List<GeneratedImageGalleryItem> {
            loads++
            check(!failList)
            return content.toList()
        }
        override suspend fun read(item: GeneratedImageGalleryItem) = if (damaged) byteArrayOf(1) else data[item.key.toInt()]
        override suspend fun delete(items: List<GeneratedImageGalleryItem>): Int {
            check(!failDelete)
            content.removeAll(items.toSet())
            return items.size
        }
    }
    private val source by lazy { Source(List(4, ::landscape)) }
    private val sessionId = mutableStateOf("draft")
    private var attached: ByteArray? = null
    private var opened: String? = null
    private val draft = ChatComposerDraft()
    private var configured = false
    private fun render(dark: Boolean = false, verify: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme(systemDark = dark) {
                    GeneratedImageGalleryScreen(source, {}, GalleryActions(sessionId.value, { opened = it },
                        { read -> attached = runBlocking { read() } }, draft::appendDraftText), configure = { configured = true })
                }
            } })
            rule.waitForIdle()
            verify(activity)
        } finally { controller.pause().stop().destroy() }
    }
    private fun waitFor(matcher: SemanticsMatcher) {
        rule.waitUntil(12000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun capture(name: String, dialog: Boolean = false) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(root, name).outputStream().use {
            val node = if (dialog) rule.onNode(isDialog()) else rule.onRoot()
            check(node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun preview() {
        waitFor(hasText("海边日落与群山"))
        rule.onNodeWithText("海边日落与群山").performClick()
        waitFor(hasText("1 / 4"))
    }

    @Test fun searchMatchesCombinedFieldsAndOnlyDeletesConfirmedMatches() = render { activity ->
        val alt = activity.getString(R.string.chat_image_description)
        rule.waitUntil(12000) { rule.onAllNodesWithContentDescription(alt).fetchSemanticsNodes().size >= 4 }
        capture("gallery-grid.png")
        val search = rule.onNode(hasSetTextAction())
        search.performTextInput("旅行 auROra")
        rule.onNodeWithText("海边日落与群山").assertIsDisplayed()
        rule.onNodeWithText("星夜下的山谷").assertDoesNotExist()
        capture("gallery-search.png")
        rule.onNodeWithContentDescription("删除匹配图片").performClick()
        waitFor(hasText("仅删除搜索结果中的图片？"))
        rule.onNodeWithText("仅删除搜索结果中的图片？").assertIsDisplayed()
        rule.onNodeWithText("取消").performClick()
        rule.waitUntil(12000) { rule.onAllNodesWithText("永久删除").fetchSemanticsNodes().isEmpty() }
        assertEquals(4, source.content.size)
        rule.onNodeWithContentDescription("删除匹配图片").performClick()
        waitFor(hasText("永久删除") and isEnabled())
        rule.waitForIdle()
        rule.onNodeWithText("永久删除").performClick()
        waitFor(hasText("未找到匹配的图片"))
        rule.waitUntil(12000) { rule.onAllNodesWithText("永久删除").fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("1", "2", "3"), source.content.map { it.key })
        rule.onNodeWithText("清除搜索").performClick()
        waitFor(hasText("星夜下的山谷"))
        rule.onNodeWithContentDescription("清空画廊").performClick()
        waitFor(hasText("永久删除") and isEnabled())
        rule.waitForIdle()
        rule.onNodeWithText("永久删除").performClick()
        waitFor(hasText("还没有生成图片"))
        rule.onNodeWithText("配置模型").performClick()
        assertTrue(configured)
    }

    @Test fun swipingChangesTheActualAttachmentAndSourceAndNeverSends() = render(dark = true) {
        preview()
        waitFor(hasText("加入草稿") and isEnabled())
        rule.onNode(isDialog()).performTouchInput { swipeLeft() }
        waitFor(hasText("2 / 4"))
        waitFor(hasText("加入草稿") and isEnabled())
        capture("gallery-preview.png", dialog = true)
        rule.onNodeWithText("加入草稿").performClick()
        assertArrayEquals(source.data[1], attached)
        assertNull(opened)
        preview()
        rule.onNodeWithText("查看来源").performClick()
        assertEquals("s0", opened)
        preview()
        rule.runOnIdle { draft.edit("未发送的想法") }
        rule.onNodeWithText("复用提示词").performClick()
        assertEquals("未发送的想法\n海边日落与群山", draft.input)
        preview()
        rule.runOnIdle { sessionId.value = "another" }
        rule.onNodeWithText("加入草稿").assertDoesNotExist()
        rule.onNodeWithText("复用提示词").assertDoesNotExist()
        rule.onNodeWithContentDescription("关闭").performClick()
        rule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test fun zoomedImagePansBeforePagerResumesAtFitScale() = render {
        preview()
        waitFor(hasText("分享") and isEnabled())
        val photo = rule.onNodeWithContentDescription("图片预览")
        photo.performTouchInput { doubleClick() }
        rule.waitForIdle()
        photo.performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("1 / 4").assertIsDisplayed()
        photo.performTouchInput { doubleClick() }
        rule.waitForIdle()
        photo.performTouchInput { swipeLeft() }
        waitFor(hasText("2 / 4"))
    }

    @Test fun refreshDiscardsStaleActionsAndDamagedImageStillAllowsSourceAndRemoval() {
        source.damaged = true
        render { activity ->
            waitFor(hasText("海边日落与群山"))
            source.failList = true
            rule.onNodeWithContentDescription("刷新画廊").performClick()
            waitFor(hasText("暂时无法读取画廊"))
            rule.onNodeWithContentDescription("清空画廊").assertDoesNotExist()
            source.failList = false
            rule.onNodeWithText("刷新画廊").performClick()
            preview()
            waitFor(hasText(activity.getString(R.string.chat_image_unavailable)))
            rule.onNodeWithText("保存到相册").assertIsNotEnabled()
            rule.onNodeWithText("分享").assertIsNotEnabled()
            rule.onNodeWithText("加入草稿").assertIsNotEnabled()
            rule.onNodeWithText("查看来源").assertIsEnabled()
            source.failDelete = true
            rule.onNode(hasContentDescription("删除图片") and hasAnyAncestor(isDialog())).performClick()
            rule.onNodeWithText("永久删除").performClick()
            rule.waitUntil(12000) { source.loads >= 4 }
            waitFor(hasText("海边日落与群山"))
            assertEquals(4, source.content.size)
        }
    }

    @Test fun shareExportsOnlyTheChosenPngWithReadAccessAndExpiresItsCache() = render { activity ->
        preview()
        waitFor(hasText("分享") and isEnabled())
        rule.onNodeWithText("分享").performClick()
        var started: Intent? = null
        rule.waitUntil(12000) { started = shadowOf(activity).nextStartedActivity; started != null }
        val chooser = requireNotNull(started)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val payload = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, payload.action)
        assertEquals("image/png", payload.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, payload.flags and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        val uri = requireNotNull(payload.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(uri, payload.clipData!!.getItemAt(0).uri)
        assertArrayEquals(source.data[0], activity.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        val file = File(activity.cacheDir, "gallery-share/").resolve(uri.lastPathSegment!!)
        assertTrue(file.exists())
        val resolver = activity.contentResolver
        assertEquals("image/png", resolver.getType(uri))
        resolver.query(uri, arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals(source.data[0].size.toLong(), it.getLong(0))
            assertEquals(file.name, it.getString(1))
        }
        assertThrows(java.io.FileNotFoundException::class.java) { resolver.openFileDescriptor(uri, "w")?.close() }
        assertTrue(file.setLastModified(System.currentTimeMillis() - 3605000L))
        assertNull(resolver.getType(uri))
        pruneGalleryShares(activity)
        assertFalse(file.exists())
    }
}
