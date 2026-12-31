package io.github.bytejuno.thetacore.overlay

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import android.view.ViewGroup
import android.view.WindowManager
import io.github.bytejuno.thetacore.screen.virtualdisplay.CaptureFrame
import io.github.bytejuno.thetacore.sdk.TaskPhase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h800dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingCapsuleRenderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val capture = FloatingTask("exec", TaskPhase.TOOL, "host_screen_tap", "host/screen_tap", control = ControlTarget.MAIN)

    @Test @Config(qualifiers = "zh-w360dp-h800dp-xhdpi")
    fun animatedBoundsProgressWithoutReplayingWhenRebound() {
        val manager = shadowOf(app.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl
        val window = FloatingProgressWindow(app, {}, {}, {})
        val main = shadowOf(Looper.getMainLooper())
        val output = System.getenv("THETA_CAPSULE_FRAMES")?.let { File(it).apply { mkdirs() } }
        val heights = mutableListOf<Int>()
        // Step vsync explicitly. The default Robolectric clock drains all frames on idle.
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            assertTrue(window.render(capture))
            val view = manager.views.filterIsInstance<FloatingProgressView>().single()
            for (frame in 0 until 110) {
                when (frame) {
                    17 -> view.setExpanded(true)
                    19 -> window.render(capture)
                    36 -> window.render(capture.copy(control = ControlTarget.SELF))
                    52 -> view.dockButton.performClick()
                    70 -> view.setExpanded(true)
                    90 -> view.dockButton.performClick()
                }
                main.idleFor(Duration.ofMillis(32))
                heights += view.height
                if (output != null) {
                    val bitmap = Bitmap.createBitmap(app.dp(360), app.dp(132), Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.rgb(181, 194, 211))
                    canvas.translate((bitmap.width - view.width) / 2f + window.params.x, app.dp(10).toFloat())
                    canvas.concat(view.matrix)
                    canvas.saveLayerAlpha(0f, 0f, view.width.toFloat(), view.height.toFloat(), (255 * view.alpha).toInt())
                    view.draw(canvas)
                    canvas.restore()
                    File(output, "$frame.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
            }
            val collapsed = heights[16]
            val expanded = heights[35]
            assertTrue("Unexpected heights $heights", expanded > collapsed)
            assertTrue("No intermediate bounds $heights", heights.subList(17, 35).any { it in (collapsed + 1) until expanded })
            assertEquals(collapsed, heights.last())
            assertEquals(0, window.params.x)
        } finally {
            window.render(null)
            ShadowChoreographer.setFrameDelay(delay)
            ShadowChoreographer.setPaused(paused)
        }
    }

    private fun render(view: FloatingProgressView, name: String, height: Int = 720) {
        val context = view.context
        view.measure(View.MeasureSpec.makeMeasureSpec(context.dp(360), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(context.dp(height), View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        if (view.expanded && !view.supplementMode) {
            val button = listOf(view.pauseButton, view.stopButton).single { it.visibility == View.VISIBLE }
            val rect = Rect(0, 0, button.width, button.height)
            view.offsetDescendantRectToMyCoords(button, rect)
            assertTrue("$name $rect outside "+view.height, rect.bottom <= view.height && rect.top >= 0)
            assertTrue(rect.height() >= context.dp(48))
        }
        System.getenv("THETA_UI_EVIDENCE")?.let { output ->
            val pad = context.dp(12)
            val rendered = Bitmap.createBitmap(view.width + 2 * pad, view.height + 2 * pad, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(rendered)
                canvas.drawColor(Color.rgb(181, 194, 211))
                canvas.translate(pad.toFloat(), pad.toFloat())
                view.draw(canvas)
                File(output, "capsule-$name.png").outputStream().use { rendered.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally { rendered.recycle() }
        }
    }

    @Test fun outsideClicksDoNotPauseAndOnlyPhysicalTasksOfferPause() {
        val toggles = mutableListOf<FloatingTask>()
        val stops = mutableListOf<FloatingTask>()
        val window = FloatingProgressWindow(app, {}, {})
        assertEquals(0, window.params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        val view = FloatingProgressView(app, { stops += it }, {}, {}, { toggles += it })
        view.bind(capture)
        view.setExpanded(true)
        render(view, "pause-action")
        assertEquals(View.VISIBLE, view.pauseButton.visibility)
        assertTrue(view.pauseButton.left >= 0 && view.pauseButton.width >= app.dp(48))
        assertTrue(view.pauseButton.right <= view.width)
        assertEquals(View.GONE, view.stopButton.visibility)
        repeat(3) {
            val outside = MotionEvent.obtain(0L, 1L, MotionEvent.ACTION_OUTSIDE, -5f, -5f, 0)
            try { view.dispatchTouchEvent(outside) } finally { outside.recycle() }
        }
        assertTrue(toggles.isEmpty() && stops.isEmpty())
        view.pauseButton.performClick()
        assertEquals(listOf(capture), toggles)
        view.bind(capture.copy(pause = ScreenPause.PAUSING))
        assertFalse(view.pauseButton.isEnabled)
        view.pauseButton.performClick()
        assertEquals(1, toggles.size)
        val paused = capture.copy(pause = ScreenPause.PAUSED)
        view.bind(paused)
        render(view, "paused")
        assertEquals(app.getString(R.string.main_screen_paused), view.status.text.toString())
        assertEquals(app.getString(R.string.main_screen_resume), view.pauseButton.contentDescription)
        view.pauseButton.performClick()
        assertEquals(listOf(capture, paused), toggles)
        assertTrue(stops.isEmpty())
        assertEquals(View.GONE, view.stopButton.visibility)
        view.stopButton.performClick()
        assertTrue(stops.isEmpty())
        val virtual = capture.copy(control = ControlTarget.VIRTUAL)
        view.bind(virtual)
        assertEquals(View.VISIBLE, view.stopButton.visibility)
        view.stopButton.performClick()
        assertEquals(listOf(virtual), stops)
        assertEquals(View.GONE, view.pauseButton.visibility)
        view.bind(capture.copy(control = null))
        assertEquals(View.GONE, view.pauseButton.visibility)
        view.bind(capture.copy(control = ControlTarget.SELF))
        assertEquals(View.VISIBLE, view.pauseButton.visibility)
    }

    @Test fun layoutsStayStableAcrossToolChangesAndPreserveActions() {
        val view = FloatingProgressView(app, {}, {}, {})
        view.bind(capture)
        render(view, "main")
        assertEquals(app.dp(248), view.width)
        val height = view.height
        view.bind(capture.copy(phase = TaskPhase.MODEL, control = ControlTarget.SELF))
        render(view, "self")
        assertEquals(height, view.height)
        view.setExpanded(true)
        render(view, "expanded")
        view.setSupplementMode(true)
        render(view, "input")
        view.supplementInput.setText("不要在新任务里显示")
        view.bind(capture.copy(taskId = "another", canSupplement = false))
        assertFalse(view.supplementMode)
        assertTrue(view.supplementInput.text.isEmpty())
        view.setExpanded(false)
        view.setDocked(true)
        render(view, "orb")
        assertEquals(app.dp(48), view.width)
        assertEquals(app.dp(48), view.height)
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-night-xxhdpi")
    fun largeEnglishAndAttention() {
        val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply { fontScale = 1.75f })
        val view = FloatingProgressView(context, {}, {}, {})
        view.bind(capture)
        view.setExpanded(true)
        render(view, "english-dark-large")
        assertEquals(0, view.status.layout.getEllipsisCount(view.status.lineCount - 1))
        view.bind(FloatingTask("exec", TaskPhase.RECOVERY, null))
        render(view, "attention")
        assertEquals(0, view.status.layout.getEllipsisCount(view.status.lineCount - 1))
    }

    @Test @Config(qualifiers = "zh-w360dp-h800dp-night-xxhdpi")
    fun virtualPreviewRetainsAspectAndClearsPixelsOnHandoff() {
        val view = FloatingProgressView(app, {}, {}, {})
        view.bind(capture.copy(control = ControlTarget.VIRTUAL))
        val panel = (view.getChildAt(1) as ViewGroup).getChildAt(0) as VirtualDisplayPreviewPanel
        // Synthetic frame, no user screen data.
        val source = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        canvas.drawColor(Color.rgb(246, 248, 252))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(48, 54, 71); textSize = 32f }
        canvas.drawText("工作清单", 26f, 98f, paint)
        for ((index, title) in listOf("核对日程", "整理资料", "查看待办").withIndex()) {
            val y = 142f + 88f * index
            paint.color = Color.WHITE
            canvas.drawRoundRect(18f, y, 342f, y + 76f, 22f, 22f, paint)
            paint.color = Color.rgb(47, 110, 215)
            canvas.drawCircle(50f, y + 38f, 9f, paint)
            paint.textSize = 22f
            paint.color = Color.rgb(48, 54, 71)
            canvas.drawText(title, 76f, y + 46f, paint)
        }
        val frame = CaptureFrame(ByteArrayOutputStream().also { source.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray(), 360, 800, false)
        source.recycle()
        panel.showFrame(frame)
        render(view, "virtual")
        assertEquals(app.dp(264), view.width)
        view.setExpanded(true)
        panel.visibility = View.VISIBLE
        panel.takeover.isEnabled = true
        panel.showFrame(frame)
        render(view, "preview")
        assertEquals(app.dp(296), view.width)
        assertEquals(0.45, panel.image.width.toDouble() / panel.image.height, 0.01)
        render(view, "landscape", 280)
        assertEquals(0.45, panel.image.width.toDouble() / panel.image.height, 0.01)
        view.setExpanded(false)
        view.setDocked(true)
        panel.showFrame(frame)
        render(view, "pip")
        assertEquals(app.dp(86), view.height)
        view.bind(capture)
        assertNull(panel.image.drawable)
    }
}
