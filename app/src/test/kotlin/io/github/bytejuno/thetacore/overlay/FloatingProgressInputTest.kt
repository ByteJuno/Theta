package io.github.bytejuno.thetacore.overlay

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import androidx.test.platform.app.InstrumentationRegistry
import io.github.bytejuno.thetacore.chat.OutputTaskProgress
import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FloatingProgressInputTest {
    @Test fun screenshotThenToolTapMustReachUnderlyingTarget() = runBlocking {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val app = RuntimeEnvironment.getApplication()
        var targetClicks = 0
        var stops = 0
        val target = Button(activity.get()).apply {
            text = "Target"
            setOnClickListener { targetClicks++ }
        }
        activity.get().setContentView(target)
        val window = FloatingProgressWindow(app, { stops++ }, {})
        val state = FloatingProgressState(window::render)
        state.enabled(true); state.permission(true)
        state.foreground(true)
        state.present(OutputTaskProgress("run", TaskPhase.TOOL, "screen_capture"), ControlTarget.MAIN)
        shadowOf(Looper.getMainLooper()).idle()
        val manager = shadowOf(app.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl
        val overlay = manager.views.filterIsInstance<FloatingProgressView>().single()
        val location = IntArray(2)
        overlay.stopButton.getLocationOnScreen(location)
        val x = location[0] + overlay.stopButton.width / 2f
        val y = location[1] + overlay.stopButton.height / 2f
        var hiddenDuringCapture = false
        var visibleDuringTap = false
        val backend = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply {
                if (action.name == "screen_capture") {
                    hiddenDuringCapture = manager.views.none { it is FloatingProgressView }
                } else {
                    visibleDuringTap = manager.views.any { it is FloatingProgressView }
                    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                    val now = SystemClock.uptimeMillis()
                    for (actionCode in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(now, now, actionCode, x, y, 0)
                        try { assertTrue(automation.injectInputEvent(event, true)) } finally { event.recycle() }
                    }
                    shadowOf(Looper.getMainLooper()).idle()
                }
                return ScreenReply(ToolResult("done"))
            }
        }
        val hook = object : ScreenCaptureVisibilityHook {
            override suspend fun beforeCapture() = state.beforeCapture()
            override suspend fun afterCapture() = state.afterCapture()
        }
        val controller = ScreenController(backend, backend, { "unavailable" }, hook)
        try {
            controller.execute(ScreenAction("screen_capture", buildJsonObject {}))
            shadowOf(Looper.getMainLooper()).idle()
            controller.execute(ScreenAction("screen_tap", buildJsonObject { put("x", x.toInt()); put("y", y.toInt()) }))
            assertTrue(hiddenDuringCapture)
            assertFalse(visibleDuringTap)
            assertTrue(manager.views.any { it is FloatingProgressView })
            assertEquals("Tool input must not activate the overlay's Stop button", 0, stops)
            assertEquals("The captured target should receive the tool tap", 1, targetClicks)
        } finally {
            window.render(null)
            activity.pause().stop().destroy()
        }
    }
}
