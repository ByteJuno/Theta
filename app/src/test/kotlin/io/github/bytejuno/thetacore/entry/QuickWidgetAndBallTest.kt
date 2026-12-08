package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.overlay.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class QuickWidgetAndBallTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = QuickWorkflowPresets(app)

    @Before fun reset() {
        app.getSharedPreferences(QuickWorkflowPresets.FILE, 0).edit().clear().commit()
        app.getSharedPreferences("quick_floating_ball", 0).edit().clear().commit()
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test fun defaultsAndCrudSurviveNewStoreAndNotifyWidgets() {
        val defaults = store.read()
        assertEquals(3, defaults.size)
        assertEquals(listOf(true, true, false), defaults.map { it.attachScreenshot })
        assertTrue(defaults.take(2).all { it.prompt.isNotBlank() })
        assertTrue(defaults.last().prompt.isEmpty())
        val added = store.add("Custom", "Explain", false).last()
        assertEquals(added, store.read().last())
        val edited = added.copy(title = "Changed", prompt = "Summarize", attachScreenshot = true)
        store.edit(edited)
        store.pin(edited.id)
        assertEquals(edited, store.read().first())
        store.remove(edited.id)
        assertEquals(defaults, store.read())
        val updates = shadowOf(app).broadcastIntents.filter { it.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE }
        assertEquals(4, updates.size)
        updates.forEach {
            assertEquals(ComponentName(app, ThetaQuickWidgetProvider::class.java), it.component)
            assertNotNull(it.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS))
        }
        defaults.forEach { store.remove(it.id) }
        assertTrue(store.read().isEmpty()) // Deleting every preset must not restore defaults.
    }

    @Test fun boundariesRejectWithoutChangingStoredData() {
        val original = store.read()
        fun rejected(action: () -> Unit) {
            assertThrows(IllegalArgumentException::class.java, action)
            assertEquals(original, store.read())
        }
        rejected { store.add(" ", "", false) }
        rejected { store.add("x".repeat(49), "", false) }
        rejected { store.add("Valid", "x".repeat(4001), false) }
        rejected { store.edit(original.first().copy(id = "missing")) }
        rejected { store.remove("missing") }
        assertThrows(IllegalArgumentException::class.java) { QuickWorkflowPresets.validate(original + original.first()) }
        assertThrows(IllegalArgumentException::class.java) {
            QuickWorkflowPresets.validate(listOf(original.first().copy(id = "x".repeat(65))))
        }
        store.add("x".repeat(48), "x".repeat(4000), false)
        repeat(4) { store.add("Item $it", "", false) }
        val full = store.read()
        assertEquals(8, full.size)
        assertThrows(IllegalArgumentException::class.java) { store.add("Overflow", "", false) }
        assertEquals(full, store.read())
    }

    @Test fun malformedStorageFallsBackToValidDefaults() {
        app.getSharedPreferences(QuickWorkflowPresets.FILE, 0).edit().putString(QuickWorkflowPresets.KEY, "not json").commit()
        assertEquals(store.defaults(), store.read())
    }

    @Test fun immutableExplicitPendingIntentsHaveIndependentActionsAndUpdatePreset() {
        val provider = ThetaQuickWidgetProvider()
        val preset = store.read().first()
        val requests = (0..2).map { provider.pending(app, it, preset) }
        assertEquals(3, requests.toSet().size)
        requests.forEachIndexed { index, pending ->
            assertTrue(pending.isImmutable)
            assertEquals(PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, shadowOf(pending).flags)
            val intent = shadowOf(pending).savedIntent
            assertEquals(ComponentName(app, QuickAskActivity::class.java), intent.component)
            assertEquals(QuickEntryContract.ACTION_INTERNAL, intent.action)
            assertEquals(index != 0, QuickEntryContract.wantsScreenshot(intent))
            assertEquals(if (index == 2) preset.prompt else null, intent.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
            assertFalse(intent.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, false))
        }
        val updated = provider.pending(app, 2, preset.copy(prompt = "Updated", attachScreenshot = false))
        assertEquals(requests[2], updated)
        assertEquals("Updated", shadowOf(updated).savedIntent.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
        assertFalse(QuickEntryContract.wantsScreenshot(shadowOf(updated).savedIntent))
        assertTrue(QuickEntryContract.wantsScreenshot(shadowOf(requests[1]).savedIntent))
    }

    @Test fun remoteViewsInflateAndAllButtonsDeliverTheirIntents() {
        val provider = ThetaQuickWidgetProvider()
        val view = provider.buildViews(app).apply(app, FrameLayout(app))
        assertEquals(store.read().first().title, view.findViewById<TextView>(R.id.quick_widget_workflow).text.toString())
        listOf(R.id.quick_widget_ask, R.id.quick_widget_capture, R.id.quick_widget_workflow).forEachIndexed { index, id ->
            assertTrue(view.findViewById<View>(id).performClick())
            val intent = shadowOf(app).nextStartedActivity
            assertEquals(ComponentName(app, QuickAskActivity::class.java), intent.component)
            assertEquals(index != 0, QuickEntryContract.wantsScreenshot(intent))
            assertEquals(if (index == 2) store.read().first().prompt else null,
                intent.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
        }
        store.read().forEach { store.remove(it.id) }
        val empty = provider.buildViews(app).apply(app, FrameLayout(app))
        assertEquals(View.GONE, empty.findViewById<View>(R.id.quick_widget_workflow).visibility)
    }

    @Test fun publicWakeupsCannotRequestAutomaticScreenshot() {
        val public = Intent(Intent.ACTION_ASSIST).putExtra(QuickEntryContract.EXTRA_ATTACH_SCREENSHOT, true)
        assertFalse(QuickEntryContract.wantsScreenshot(public))
        assertFalse(QuickEntryContract.wantsScreenshot(public.setAction(QuickEntryContract.ACTION_INTERNAL)))
        val private = QuickEntryContract.shortcutIntent(app, "Prompt", true)
        assertTrue(QuickEntryContract.wantsScreenshot(private))
        assertEquals("Prompt", QuickEntryContract.extractWakeupRequest(private, 1)?.initialText)
    }

    @Test fun dragSnapsClampsAndRestoresDockAcrossInstances() {
        val preferences = QuickBallPreferences(app)
        assertFalse(preferences.enabled)
        val state = QuickBallState(preferences.read(), preferences::save)
        state.availability(true, true, false)
        state.bounds(400, 800, 48, 48, 72)
        state.drag(-1000f, 1000f)
        state.release()
        assertEquals(0f, state.x, 0f)
        assertEquals(752f, state.y, 0f)
        assertEquals(QuickBallDock(true, 1f), preferences.read())
        val restored = QuickBallState(QuickBallPreferences(app).read(), preferences::save)
        restored.availability(true, true, false)
        restored.bounds(800, 400, 48, 48, 72)
        assertEquals(352f, restored.y, 0f)
        restored.drag(1000f, -1000f)
        restored.release()
        assertEquals(752f, restored.x, 0f)
        assertEquals(72f, restored.y, 0f)
        assertEquals(QuickBallDock(false, 0f), preferences.read())
        restored.bounds(20, 20, 48, 48, 72)
        restored.release()
        assertEquals(0f, restored.x, 0f)
        assertEquals(0f, restored.y, 0f)
        assertTrue(restored.dock.yFraction.isFinite())
    }

    @Test fun toggleAndVisibilityGatesAlwaysCollapseHiddenBall() {
        val state = QuickBallState(QuickBallDock(yFraction = Float.NaN))
        assertEquals(.5f, state.dock.yFraction, 0f)
        state.toggle()
        assertFalse(state.expanded)
        state.availability(true, false, false)
        assertFalse(state.visible)
        state.availability(false, true, false)
        assertFalse(state.visible)
        state.availability(true, true, false)
        state.toggle(); assertTrue(state.expanded)
        state.toggle(); assertFalse(state.expanded)
        state.toggle()
        state.availability(true, true, true)
        assertFalse(state.visible); assertFalse(state.expanded)
        state.availability(true, true, false)
        state.availability(true, true, false, obstructed = true)
        assertFalse(state.visible)
    }

    @Test fun ballTouchDragAndMenuUseSharedPresetAndHidePersistently() {
        ShadowSettings.setCanDrawOverlays(true)
        val ball = QuickFloatingBall(app, { false })
        ball.install()
        try {
            ball.setEnabled(true)
            val target = (ball.view as LinearLayout).getChildAt(0)
            fun touch(action: Int, x: Float, y: Float) {
                val event = MotionEvent.obtain(0, 0, action, x, y, 0)
                try { assertTrue(target.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 350f, 400f)
            touch(MotionEvent.ACTION_MOVE, 0f, 600f)
            touch(MotionEvent.ACTION_UP, 0f, 600f)
            assertTrue(QuickBallPreferences(app).read().dockLeft)
            assertFalse(ball.state.expanded)
            val preset = store.add("Pinned", "Explain this screen", true).last()
            store.pin(preset.id)
            fun expand(): LinearLayout {
                (ball.view as LinearLayout).getChildAt(0).performClick()
                assertTrue(ball.state.expanded)
                return ball.view as LinearLayout
            }
            val menu = expand()
            assertEquals(preset.title, (menu.getChildAt(3) as TextView).text.toString())
            menu.getChildAt(3).performClick()
            assertNull(ball.view)
            assertFalse(ball.state.expanded)
            val workflow = shadowOf(app).nextStartedActivity
            assertEquals(preset.prompt, workflow.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
            assertTrue(QuickEntryContract.wantsScreenshot(workflow))
            for (index in 1..2) {
                ball.refresh()
                expand().getChildAt(index).performClick()
                val request = shadowOf(app).nextStartedActivity
                assertEquals(ComponentName(app, QuickAskActivity::class.java), request.component)
                assertEquals(index == 2, QuickEntryContract.wantsScreenshot(request))
                assertNull(request.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
            }
            ball.refresh()
            expand().getChildAt(4).performClick()
            assertNull(ball.view)
            assertFalse(QuickBallPreferences(app).enabled)
        } finally { ball.destroy() }
    }

    @Test fun controllerRemovesWindowsOnRevocationRecoveryCaptureDisableAndDestroy() {
        var recovery = false
        var progress = false
        val ball = QuickFloatingBall(app, { recovery }, { progress })
        val manager = shadowOf(app.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl
        val initialCount = manager.views.size
        ball.install()
        try {
            assertNull(ball.view)
            ball.setEnabled(true)
            assertNull(ball.view)
            ShadowSettings.setCanDrawOverlays(true)
            ball.refresh()
            assertNotNull(ball.view)
            assertEquals(initialCount + 1, manager.views.size)
            repeat(3) { ball.refresh() }
            assertEquals(initialCount + 1, manager.views.size)
            ball.state.toggle(); ball.refresh()
            assertEquals(initialCount + 1, manager.views.size)
            ball.setCapturing(true); assertNull(ball.view)
            ball.setCapturing(true); assertNull(ball.view)
            ball.setCapturing(false); assertNull(ball.view)
            ball.setCapturing(false); assertNotNull(ball.view)
            ball.setCapturing(false); assertNotNull(ball.view)
            progress = true; ball.refresh(); assertNull(ball.view)
            progress = false; ball.refresh(); assertNotNull(ball.view)
            recovery = true; ball.refresh()
            assertNull(ball.view); assertFalse(ball.state.expanded)
            recovery = false; ball.refresh(); assertNotNull(ball.view)
            ShadowSettings.setCanDrawOverlays(false); ball.refresh(); assertNull(ball.view)
            ShadowSettings.setCanDrawOverlays(true); ball.refresh()
            ball.setEnabled(false)
            assertNull(ball.view)
            assertEquals(initialCount, manager.views.size)
            ball.setEnabled(true)
        } finally { ball.destroy() }
        assertEquals(initialCount, manager.views.size)
        ball.refresh()
        assertNull(ball.view)
    }
}
