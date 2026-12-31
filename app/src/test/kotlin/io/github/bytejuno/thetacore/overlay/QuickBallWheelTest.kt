package io.github.bytejuno.thetacore.overlay

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.chat.ChatState
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.ui.theme.THETA_MASCOT_CYCLE_MS
import io.github.bytejuno.thetacore.ui.theme.thetaMascotPose
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w400dp-h800dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuickBallWheelTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())
    private fun advance(ms: Long) = main.idleFor(Duration.ofMillis(ms))
    private fun event(view: View, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
        try { view.dispatchTouchEvent(e) } finally { e.recycle() }
    }
    private val QuickFloatingBall.face get() = (view as LinearLayout).getChildAt(0)

    @Before fun reset() {
        app.getSharedPreferences("quick_floating_ball", 0).edit().clear().commit()
        ShadowSettings.setCanDrawOverlays(true)
    }

    private fun withBall(block: QuickFloatingBall.() -> Unit) {
        val ball = QuickFloatingBall(app, { false })
        ball.install()
        try {
            ball.setEnabled(true)
            advance(300)
            ball.block()
        } finally { ball.destroy() }
    }

    @Test fun sectorsMirrorAndCancelOutsideTheFan() {
        for (left in listOf(true, false)) for (size in 5..8) {
            val arc = BallArc(left, size, BallArc.radiusDp(size).toFloat(), 160f, 200f)
            for (i in 0 until size) {
                assertEquals(i, arc.picked(arc.x(i), arc.y(i)))
                assertTrue((arc.x(i) > arc.centerX) == left)
                assertEquals(-1, arc.picked(arc.x(i, 36f), arc.y(i, 36f)))
                assertEquals(-1, arc.picked(arc.x(i, 300f), arc.y(i, 300f)))
            }
            assertEquals(-1, arc.picked(if (left) 42f else 278f, 200f))
        }
    }

    @Test fun wheelFollowsTheFingerContinuouslyButKeepsTheSelectedSectorNearItsBoundary() {
        for (left in listOf(true, false)) {
            var picked: BallCommand? = null
            val menu = QuickBallWheel(app, resolveOverlayThemePalette(app), BallCommand.entries, left,
                app.dp(360), app.dp(500), app.dp(if (left) 28 else 332), app.dp(250)) { picked = it }
            val arc = menu.arc
            val first = menu.getChildAt(4)
            val next = menu.getChildAt(6)
            event(menu, MotionEvent.ACTION_DOWN, arc.x(2), arc.y(2))
            assertEquals(1.13f, first.scaleX, .001f)
            assertEquals(1f, next.scaleX, .001f)
            val x = (arc.x(2) + arc.x(3)) / 2
            val y = (arc.y(2) + arc.y(3)) / 2
            event(menu, MotionEvent.ACTION_MOVE, x, y)
            assertTrue(first.scaleX in 1.05f..1.08f)
            assertEquals(first.scaleX, next.scaleX, .001f)
            event(menu, MotionEvent.ACTION_UP, x, y)
            assertEquals(BallCommand.ASK, picked)
        }
    }

    @Test fun originalLongPressSlidesToScreenshotOrCancelsWithoutATap() = withBall {
        val origin = face
        fun hold(): QuickBallWheel {
            event(origin, MotionEvent.ACTION_DOWN, 740f, 820f)
            advance(ViewConfiguration.getLongPressTimeout() + 240L)
            return requireNotNull(wheel).also { assertFalse(it.listMode) }
        }
        fun slide(menu: QuickBallWheel, action: Int) {
            val location = IntArray(2)
            menu.getLocationOnScreen(location)
            val i = menu.commands.indexOf(BallCommand.CAPTURE)
            event(origin, action, location[0] + menu.arc.x(i), location[1] + menu.arc.y(i))
        }
        for (cancel in listOf(MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP)) {
            val menu = hold()
            slide(menu, MotionEvent.ACTION_MOVE)
            val location = IntArray(2)
            menu.getLocationOnScreen(location)
            event(origin, cancel, location[0] + menu.arc.centerX, location[1] + menu.arc.centerY)
            assertNull(wheel)
            assertFalse(state.expanded)
            assertNull(shadowOf(app).nextStartedActivity)
        }
        val menu = hold()
        slide(menu, MotionEvent.ACTION_MOVE)
        slide(menu, MotionEvent.ACTION_UP)
        assertNull(wheel)
        assertNull(view)
        val intent = shadowOf(app).nextStartedActivity
        assertTrue(QuickEntryContract.wantsScreenshot(intent))
        assertFalse(intent.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, false))
        advance(500)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun restingReleaseLeavesArcForSecondTapAndStaleWheelCannotFire() = withBall {
        val v = face
        event(v, MotionEvent.ACTION_DOWN, 750f, 820f)
        advance(800)
        event(v, MotionEvent.ACTION_UP, 750f, 820f)
        val menu = requireNotNull(wheel)
        advance(7900)
        assertSame(menu, wheel)
        advance(200)
        assertNull(wheel)
        assertFalse(state.expanded)
        v.performLongClick()
        val stale = requireNotNull(wheel)
        setCapturing(true)
        stale.getChildAt(0).performClick()
        assertNull(wheel)
        assertNull(shadowOf(app).nextStartedActivity)
        setCapturing(false)
        face.performLongClick()
        val active = requireNotNull(wheel)
        val i = active.commands.indexOf(BallCommand.ASK)
        event(active, MotionEvent.ACTION_DOWN, active.arc.x(i), active.arc.y(i))
        event(active, MotionEvent.ACTION_UP, active.arc.x(i), active.arc.y(i))
        assertNull(wheel)
        assertEquals(QuickEntryContract.ACTION_INTERNAL, shadowOf(app).nextStartedActivity.action)
    }

    @Test fun directCaptureDoubleTapAndIdleRestoreAreExclusive() = withBall {
        applyOptions(BallOptions(tap = BallOptions.CAPTURE, idleOpacity = 40, tuck = true))
        val params = view!!.layoutParams as WindowManager.LayoutParams
        advance(9_500)
        assertEquals(1f, view!!.alpha, .02f)
        advance(1_000)
        assertEquals(.40f, view!!.alpha, .02f)
        assertEquals(state.x.toInt(), params.x)
        advance(20_000)
        assertTrue(params.x > state.x)
        val tuckedX = params.x
        advance(12_000)
        assertTrue(params.x < tuckedX && params.x > state.x)
        advance(1_200)
        assertEquals(tuckedX, params.x)
        val v = face
        repeat(2) {
            event(v, MotionEvent.ACTION_DOWN, 770f, 820f)
            assertEquals(1f, view!!.alpha, 0f)
            assertEquals(state.x.toInt(), params.x)
            event(v, MotionEvent.ACTION_UP, 770f, 820f)
            advance(75)
        }
        advance(350)
        val resume = shadowOf(app).nextStartedActivity
        assertEquals(QuickEntryContract.ACTION_FULL_CHAT, resume.action)
        assertFalse(resume.hasExtra(QuickEntryContract.START_NEW))
        assertNull(shadowOf(app).nextStartedActivity)
        v.performClick()
        assertTrue(QuickEntryContract.wantsScreenshot(shadowOf(app).nextStartedActivity))
    }

    @Test fun wheelNewChatCarriesItsOwnDestinationEvenIfThePanelIsClearedBeforeLaunch() = withBall {
        fun choose(action: BallCommand): android.content.Intent {
            face.performLongClick()
            val menu = requireNotNull(wheel)
            menu.getChildAt(menu.commands.indexOf(action) * 2).performClick()
            return requireNotNull(shadowOf(app).nextStartedActivity)
        }
        repeat(2) {
            val fresh = choose(BallCommand.NEW)
            assertEquals(QuickEntryContract.ACTION_FULL_CHAT, fresh.action)
            assertTrue(fresh.getBooleanExtra(QuickEntryContract.START_NEW, false))
            assertNull(panel.value)
            assertNull(QuickEntryContract.extractWakeupRequest(fresh, it))
            assertNull(shadowOf(app).nextStartedActivity)
        }
        val settings = choose(BallCommand.SETTINGS)
        assertFalse(settings.hasExtra(QuickEntryContract.START_NEW))
        assertEquals(BallCommand.SETTINGS, panel.value)
    }

    @Test fun doubleTapFindsBackgroundMonitorsButPrefersTheCurrentRequestAndActiveExecutions() {
        val state = ChatState(sessionId = "current", monitoringSessionIds = setOf("old", "recent"),
            sessions = listOf(SessionPreview("old", null, updatedAtMillis = 1L),
                SessionPreview("recent", null, updatedAtMillis = 2L)))
        assertEquals("recent", state.ballSession())
        assertEquals("current", state.copy(pending = true).ballSession())
        assertEquals("current", state.copy(active = true).ballSession())
        assertEquals("work", state.copy(activeSessionIds = setOf("work")).ballSession())
        assertNull(ChatState().ballSession())
    }

    @Test fun temporaryHidePersistsWithoutDisablingAndCanBeUndone() = withBall {
        face.performLongClick()
        val menu = requireNotNull(wheel)
        menu.getChildAt(menu.commands.indexOf(BallCommand.LATER) * 2).performClick()
        assertTrue(enabled.value)
        assertTrue(hidden.value)
        assertNull(view)
        assertTrue(QuickBallPreferences(app).hiddenUntil > System.currentTimeMillis())
        refresh()
        assertNull(view)
        setEnabled(true)
        assertNotNull(view)
        assertFalse(hidden.value)
        assertEquals(0, QuickBallPreferences(app).hiddenUntil)
    }

    @Test fun pinnedActionIsRevalidatedAndDoesNotSend() = withBall {
        val store = io.github.bytejuno.thetacore.entry.QuickWorkflowPresets(app)
        fun choose(menu: QuickBallWheel) {
            menu.getChildAt(menu.commands.indexOf(BallCommand.WORKFLOW) * 2).performClick()
        }
        face.performLongClick()
        val first = requireNotNull(wheel)
        val updated = store.read()[1]
        store.pin(updated.id)
        choose(first)
        assertNull(shadowOf(app).nextStartedActivity)
        face.performLongClick()
        choose(requireNotNull(wheel))
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(updated.prompt, intent.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
        assertFalse(intent.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, false))
    }

    @Test fun droppingOverTheBottomTargetOnlyHidesUntilTomorrow() = withBall {
        val target = face
        val wm = app.getSystemService(WindowManager::class.java)
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars() or
            android.view.WindowInsets.Type.displayCutout())
        val x = (metrics.bounds.width() - insets.left - insets.right) / 2f
        val y = metrics.bounds.height() - insets.bottom - insets.top - app.dp(52).toFloat()
        val originalX = state.x + app.dp(28)
        val originalY = state.y + app.dp(28)
        event(target, MotionEvent.ACTION_DOWN, originalX, originalY)
        event(target, MotionEvent.ACTION_MOVE, x, y)
        event(target, MotionEvent.ACTION_UP, x, y)
        assertTrue(enabled.value)
        assertTrue(hidden.value)
        assertNull(view)
        assertNull(shadowOf(app).nextStartedActivity)
        hideToday(java.time.ZonedDateTime.now().minusDays(1))
        assertFalse(hidden.value)
        assertNotNull(view)
    }

    @Test fun defaultWheel() = render(false, "default", 6)
    @Test fun minimalWheel() = render(true, "minimal", 5)
    @Test fun animatedFaceHasNoBackdropAndKeepsItsTouchBounds() {
        val palette = resolveOverlayThemePalette(app)
        val prefs = QuickBallPreferences(app)
        assertTrue(prefs.options().animated)
        assertFalse(prefs.options().tuck)
        prefs.saveOptions(BallOptions(animated = false))
        assertFalse(prefs.options().animated)
        val face = QuickBallFace(app)
        face.bind(BallOptions(), palette)
        val side = app.dp(48)
        face.layout(0, 0, side, side)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun sample(t: Float): IntArray {
            bitmap.eraseColor(Color.TRANSPARENT)
            face.drawPose(canvas, thetaMascotPose(t))
            // Inside the former disk but clear of the moving antenna.
            assertEquals(0, Color.alpha(bitmap.getPixel(side / 4, side / 7)))
            assertEquals(0, Color.alpha(bitmap.getPixel(3 * side / 4, side / 7)))
            assertEquals(0, Color.alpha(bitmap.getPixel(0, side / 2)))
            assertEquals(0, Color.alpha(bitmap.getPixel(side / 2, side - 2)))
            assertTrue(Color.alpha(bitmap.getPixel(side / 2, side * 2 / 3)) > 230)
            return IntArray(side * side).also { bitmap.getPixels(it, 0, side, 0, 0, side, side) }
        }
        val rest = sample(0f)
        assertFalse(rest.contentEquals(sample(228f)))
        assertFalse(rest.contentEquals(sample(1430f)))
        assertArrayEquals(rest, sample(THETA_MASCOT_CYCLE_MS.toFloat()))
        val (pokedPose, pokedTilt) = pokeMascotPose(0.25f, 1f)
        bitmap.eraseColor(Color.TRANSPARENT)
        face.drawPose(canvas, pokedPose, tiltDeg = pokedTilt)
        assertFalse(rest.contentEquals(IntArray(side * side).also { bitmap.getPixels(it, 0, side, 0, 0, side, side) }))
        assertEquals(0, face.pokeCount)
        face.poke()
        assertEquals(1, face.pokeCount)
        face.bind(prefs.options(), palette)
        advance(POKE_DURATION_MS + 20L)
        bitmap.eraseColor(Color.TRANSPARENT)
        face.draw(canvas)
        assertArrayEquals(rest, IntArray(side * side).also { bitmap.getPixels(it, 0, side, 0, 0, side, side) })
        assertEquals(side, face.width)
        assertEquals(side, face.height)
        val output = System.getenv("THETA_UI_EVIDENCE")
        if (output != null) {
            val dir = File(output, "frames").apply { mkdirs() }
            for (i in 0 until THETA_MASCOT_CYCLE_MS / 20) {
                sample(i * 20f)
                File(dir, "face-" + i.toString().padStart(3, '0') + ".png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
        bitmap.recycle()
    }

    @Test fun rightHandedWheel() = render(false, "light")
    @Test @Config(qualifiers = "zh-w400dp-h800dp-night-xhdpi")
    fun leftHandedWheel() = render(true, "dark")
    @Test @Config(qualifiers = "en-w400dp-h800dp-xhdpi")
    fun englishWheel() = render(false, "en")

    private fun render(left: Boolean, name: String, size: Int = 8) {
        val palette = resolveOverlayThemePalette(app)
        val w = app.dp(360)
        val h = app.dp(498)
        val x = if (left) app.dp(28) else w - app.dp(28)
        val all = BallCommand.entries.filter {
            when (it) {
                BallCommand.SWITCH, BallCommand.STOP -> size >= 7
                BallCommand.WORKFLOW -> size == 6 || size == 8
                else -> true
            }
        }
        val menu = QuickBallWheel(app, palette, all, left, w, h, x, h / 2) {}
        assertFalse(menu.listMode)
        val compact = QuickBallWheel(app, palette, all, left, w, app.dp(280), x, app.dp(24)) {}
        assertTrue(compact.listMode)
        assertTrue(compact.panelHeight <= app.dp(280))
        fun layout(v: View, width: Int, height: Int) {
            v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, width, height)
        }
        layout(menu, menu.panelWidth, menu.panelHeight)
        val ball = QuickBallFace(app).apply { bind(BallOptions(), palette) }
        layout(ball, app.dp(48), app.dp(48))
        event(menu, MotionEvent.ACTION_DOWN, menu.arc.x(2), menu.arc.y(2))
        for (i in 0 until menu.childCount) {
            val item = menu.getChildAt(i)
            assertTrue(item.top >= 0 && item.bottom <= menu.height && item.left >= 0 && item.right <= menu.width)
        }
        for (i in all.indices) {
            val caption = menu.getChildAt(2 * i + 1)
            val cx = menu.arc.x(i, menu.arc.radius * 1.055f)
            val cy = menu.arc.y(i, menu.arc.radius * 1.055f)
            val distance = kotlin.math.hypot(cx - cx.coerceIn(caption.left.toFloat(), caption.right.toFloat()),
                cy - cy.coerceIn(caption.top.toFloat(), caption.bottom.toFloat()))
            assertTrue("Selected icon overlaps " + all[i], distance >= app.dp(30))
        }
        System.getenv("THETA_UI_EVIDENCE")?.let { output ->
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(if (palette.dark) Color.rgb(56, 61, 78) else Color.rgb(195, 210, 229))
            canvas.save()
            canvas.translate(menu.panelX.toFloat(), menu.panelY.toFloat())
            menu.draw(canvas)
            canvas.restore()
            canvas.translate(x - ball.width / 2f, (h - ball.height) / 2f)
            ball.draw(canvas)
            File(output, "wheel-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
