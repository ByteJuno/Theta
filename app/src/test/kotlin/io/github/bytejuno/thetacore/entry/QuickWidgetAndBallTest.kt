package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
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

    @Test fun localeBroadcastRefreshesWidgetLabelsAndPreservesCustomWorkflowText() {
        val provider = ComponentName(app, ThetaQuickWidgetProvider::class.java)
        val localeChange = Intent(Intent.ACTION_LOCALE_CHANGED).setPackage(app.packageName)
        assertTrue(app.packageManager.queryBroadcastReceivers(localeChange, 0)
            .any { it.activityInfo.name == provider.className && !it.activityInfo.exported })
        val custom = store.add("Custom workflow", "Custom prompt", false).last()
        store.setWidgetExtra(custom.id)
        val manager = AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(ThetaQuickWidgetProvider::class.java, R.layout.theta_quick_widget)
        val previous = RuntimeEnvironment.getQualifiers()
        try {
            RuntimeEnvironment.setQualifiers("zh-w400dp-h800dp-mdpi")
            ThetaQuickWidgetProvider().onReceive(app, localeChange)
            val widget = shadowOf(manager).getViewFor(id)
            assertEquals("问 Theta", widget.findViewById<TextView>(R.id.quick_widget_ask_label).text.toString())
            assertEquals("截屏提问", widget.findViewById<TextView>(R.id.quick_widget_capture_label).text.toString())
            assertEquals(custom, store.widgetExtra())
        } finally { RuntimeEnvironment.setQualifiers(previous) }
    }

    @Test fun secondWidgetWorkflowIsExplicitAndClearedWhenPinnedOrDeleted() {
        val (pinned, next, third) = store.read()
        assertNull(store.widgetExtra())
        assertThrows(IllegalArgumentException::class.java) { store.setWidgetExtra(pinned.id) }
        assertThrows(IllegalArgumentException::class.java) { store.setWidgetExtra("missing") }
        store.setWidgetExtra(next.id)
        assertEquals(next, store.widgetExtra())
        store.edit(next.copy(title = "Edited"))
        assertEquals("Edited", store.widgetExtra()?.title)
        store.setWidgetExtra(third.id)
        store.pin(third.id)
        store.pin(pinned.id)
        assertNull(store.widgetExtra())
        store.setWidgetExtra(next.id)
        store.remove(next.id)
        assertNull(store.widgetExtra())
        store.setWidgetExtra(third.id)
        store.setWidgetExtra(null)
        assertNull(store.widgetExtra())
    }

    @Test fun widgetResizesWithoutSharingPendingActionsOrExposingRemovedTitles() {
        val provider = ThetaQuickWidgetProvider()
        val (first, second) = store.read()
        val extra = second.copy(prompt = "Check this", attachScreenshot = false)
        val small = provider.buildViews(app, first)
        val large = provider.buildViews(app, first, extra)
        val view = small.apply(app, FrameLayout(app))
        val secondary = view.findViewById<TextView>(R.id.quick_widget_secondary)
        assertEquals(View.GONE, secondary.visibility)
        large.reapply(app, view)
        assertEquals(View.VISIBLE, secondary.visibility)
        assertEquals(second.title, secondary.text.toString())
        assertTrue(secondary.performClick())
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(extra.prompt, intent.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
        assertFalse(QuickEntryContract.wantsScreenshot(intent))
        assertFalse(intent.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, false))
        assertTrue(view.findViewById<View>(R.id.quick_widget_workflow).performClick())
        assertEquals(first.prompt, shadowOf(app).nextStartedActivity.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
        small.reapply(app, view)
        assertEquals(View.GONE, secondary.visibility)
        assertEquals("", secondary.text.toString())
        assertFalse(secondary.performClick())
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

    @Test fun ballOptionsPersistKeepTouchBoundsAndRestoreTheDefaultDockWithoutChangingWidgets() {
        ShadowSettings.setCanDrawOverlays(true)
        val ball = QuickFloatingBall(app, { false })
        val original = store.widgetActions()
        val direct = store.add("Favorite", "Summarize this", false).last()
        val style = BallOptions(36, 45, BallOptions.action(direct))
        assertEquals(BallOptions(), ball.options.value)
        ball.install()
        try {
            ball.setEnabled(true)
            ball.state.drag(-1000f, 1000f)
            ball.state.release()
            assertTrue(ball.state.dock.dockLeft)
            ball.editingOptions(true)
            assertNull(ball.view)
            ball.applyOptions(style, resetPosition = true)
            assertNull(ball.view)
            ball.editingOptions(false)
            assertEquals(QuickBallDock(), QuickBallPreferences(app).read())
            assertEquals(style, QuickBallPreferences(app).options())
            assertEquals(style, QuickFloatingBall(app, { false }).options.value)
            val orb = ball.view as LinearLayout
            assertEquals(.45f, (orb.layoutParams as WindowManager.LayoutParams).alpha, .001f)
            assertEquals(app.dp(48), orb.getChildAt(0).layoutParams.width)
            assertEquals(direct.title, orb.getChildAt(0).contentDescription)
            orb.getChildAt(0).performClick()
            assertEquals(direct.prompt, shadowOf(app).nextStartedActivity.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
            assertEquals(original, store.widgetActions())
            ball.refresh()
            val updated = direct.copy(title = "New title", prompt = "New prompt")
            store.edit(updated)
            ball.refresh()
            assertEquals(updated.title, (ball.view as LinearLayout).getChildAt(0).contentDescription)
            store.remove(direct.id)
            (ball.view as LinearLayout).getChildAt(0).performClick()
            assertTrue(ball.state.expanded)
            assertNull(shadowOf(app).nextStartedActivity)
            assertEquals(BallOptions.MENU, QuickBallPreferences(app).options().tap)
            assertEquals(1f, (ball.view!!.layoutParams as WindowManager.LayoutParams).alpha, .001f)
        } finally { ball.destroy() }
    }

    @Test fun holdAndDragNeverAlsoPerformTheTapActionAndRevocationClearsPendingTouch() {
        ShadowSettings.setCanDrawOverlays(true)
        val ball = QuickFloatingBall(app, { false })
        ball.install()
        try {
            ball.applyOptions(BallOptions(60, 55, BallOptions.ASK))
            ball.setEnabled(true)
            fun target() = (ball.view as LinearLayout).getChildAt(0)
            fun touch(target: View, action: Int, x: Float = 350f) {
                val event = MotionEvent.obtain(0, 0, action, x, 400f, 0)
                try { target.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            fun hold() = shadowOf(android.os.Looper.getMainLooper()).idleFor(
                android.view.ViewConfiguration.getLongPressTimeout() + 50L, java.util.concurrent.TimeUnit.MILLISECONDS)
            val orb = target()
            assertEquals(app.dp(60), orb.layoutParams.width)
            touch(orb, MotionEvent.ACTION_DOWN)
            touch(orb, MotionEvent.ACTION_MOVE, 20f)
            hold()
            touch(orb, MotionEvent.ACTION_UP, 20f)
            assertFalse(ball.state.expanded)
            assertTrue(ball.state.dock.dockLeft)
            touch(orb, MotionEvent.ACTION_DOWN)
            hold()
            touch(orb, MotionEvent.ACTION_UP)
            assertTrue(ball.state.expanded)
            assertNull(shadowOf(app).nextStartedActivity)
            target().performClick()
            val hidden = target()
            touch(hidden, MotionEvent.ACTION_DOWN)
            ShadowSettings.setCanDrawOverlays(false)
            ball.refresh()
            hold()
            touch(hidden, MotionEvent.ACTION_UP)
            assertNull(ball.view)
            assertNull(shadowOf(app).nextStartedActivity)
            ShadowSettings.setCanDrawOverlays(true)
            ball.refresh()
            target().performClick()
            val launch = shadowOf(app).nextStartedActivity
            assertFalse(QuickEntryContract.wantsScreenshot(launch))
            assertNull(launch.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
        } finally { ball.destroy() }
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

    @Test fun outsideTouchCollapsesPopoverAndPreservesOrbHeaderAndActionIcons() {
        ShadowSettings.setCanDrawOverlays(true)
        val ball = QuickFloatingBall(app, { false })
        ball.install()
        try {
            ball.setEnabled(true)
            fun assertOrb(): LinearLayout {
                val content = ball.view as LinearLayout
                val params = content.layoutParams as WindowManager.LayoutParams
                assertEquals(LinearLayout.VERTICAL, content.orientation)
                assertEquals(1, content.childCount)
                assertTrue(params.width in 1..app.dp(56))
                assertTrue(params.height in 1..app.dp(56))
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH != 0)
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED != 0)
                val orb = content.getChildAt(0) as ImageButton
                assertEquals(app.dp(48), orb.layoutParams.width)
                assertEquals(app.dp(48), orb.layoutParams.height)
                assertEquals(app.getString(R.string.quick_ball_title), orb.contentDescription)
                assertEquals(R.drawable.theta_mascot_blue, shadowOf(orb.drawable).createdFromResId)
                assertNull(orb.imageTintList)
                assertEquals(ImageView.ScaleType.FIT_CENTER, orb.scaleType)
                assertTrue(orb.background is RippleDrawable)
                return content
            }
            for (withPreset in listOf(true, false)) {
                if (!withPreset) store.read().forEach { store.remove(it.id) }
                ball.refresh()
                assertTrue(assertOrb().getChildAt(0).performClick())
                assertTrue(ball.state.expanded)
                val menu = ball.view as LinearLayout
                assertEquals(LinearLayout.VERTICAL, menu.orientation)
                assertEquals(if (withPreset) 5 else 4, menu.childCount)
                val params = menu.layoutParams as WindowManager.LayoutParams
                assertEquals(app.dp(224), params.width)
                assertEquals(app.dp(if (withPreset) 260 else 212), params.height)
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH != 0)
                val header = menu.getChildAt(0) as LinearLayout
                assertEquals(app.getString(R.string.quick_ball_collapse), header.contentDescription)
                assertEquals(LinearLayout.HORIZONTAL, header.orientation)
                assertEquals(app.dp(48), header.layoutParams.height)
                assertEquals(app.dp(8), header.paddingLeft)
                assertEquals(app.dp(8), header.paddingRight)
                assertEquals(app.dp(4), header.paddingBottom)
                assertEquals(3, header.childCount)
                assertEquals(R.drawable.theta_mascot_blue, shadowOf((header.getChildAt(0) as ImageView).drawable).createdFromResId)
                assertNull((header.getChildAt(0) as ImageView).imageTintList)
                assertEquals(app.getString(R.string.app_name), (header.getChildAt(1) as TextView).text.toString())
                assertEquals(R.drawable.ic_chat_remove_image, shadowOf((header.getChildAt(2) as ImageView).drawable).createdFromResId)
                assertTrue(header.background is LayerDrawable)
                val rows = mutableListOf(
                    app.getString(R.string.quick_widget_ask) to R.drawable.ic_chat_new,
                    app.getString(R.string.quick_widget_capture) to R.drawable.ic_chat_camera,
                )
                if (withPreset) rows += store.read().first().title to R.drawable.ic_settings_automation
                rows += app.getString(R.string.quick_ball_hide) to R.drawable.ic_chat_remove_image
                rows.forEachIndexed { index, (title, iconResource) ->
                    val row = menu.getChildAt(index + 1) as TextView
                    assertEquals(TextView::class.java, row.javaClass)
                    assertEquals(title, row.text.toString())
                    assertEquals(app.dp(10), row.paddingLeft)
                    assertEquals(app.dp(10), row.paddingRight)
                    assertEquals(app.dp(48), row.layoutParams.height)
                    val icon = row.compoundDrawablesRelative[0]
                    assertNotNull(icon)
                    assertEquals(iconResource, shadowOf(icon).createdFromResId)
                    val size = app.dp(if (index == rows.lastIndex) 16 else 18)
                    assertEquals(size, icon.bounds.width())
                    assertEquals(size, icon.bounds.height())
                }
                assertTrue(menu.getChildAt(menu.childCount - 1).background is LayerDrawable)
                fun touchHeader(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(0, 0, action, x, y, 0)
                    try { assertTrue(header.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                touchHeader(MotionEvent.ACTION_DOWN, 200f, 300f)
                touchHeader(MotionEvent.ACTION_MOVE, -200f, 500f)
                touchHeader(MotionEvent.ACTION_UP, -200f, 500f)
                assertTrue(QuickBallPreferences(app).read().dockLeft)
                assertTrue(ball.state.expanded)
                val outside = MotionEvent.obtain(0, 0, MotionEvent.ACTION_OUTSIDE, -1f, -1f, 0)
                try { assertTrue(menu.dispatchTouchEvent(outside)) } finally { outside.recycle() }
                assertFalse(ball.state.expanded)
                assertTrue(ball.enabled.value)
                assertTrue(assertOrb().getChildAt(0).performClick())
                assertTrue((ball.view as LinearLayout).getChildAt(0).performClick())
                assertFalse(ball.state.expanded)
                assertOrb()
                assertNull(shadowOf(app).nextStartedActivity)
            }
        } finally { ball.destroy() }
    }

    @Test fun themeChangesRebuildOrbAndPopoverWithoutChangingExpansion() {
        ShadowSettings.setCanDrawOverlays(true)
        val ball = QuickFloatingBall(app, { false })
        val originalQualifiers = RuntimeEnvironment.getQualifiers()
        ball.install()
        try {
            ball.setEnabled(true)
            for (expanded in listOf(false, true)) {
                if (expanded) (ball.view as LinearLayout).getChildAt(0).performClick()
                for (dark in listOf(false, true, false)) {
                    RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
                    ball.refresh()
                    assertEquals(expanded, ball.state.expanded)
                    val content = ball.view as LinearLayout
                    if (expanded) {
                        assertEquals(if (dark) Color.argb(242, 27, 30, 38) else Color.argb(247, 255, 255, 255),
                            (content.background as GradientDrawable).color!!.defaultColor)
                        assertEquals(Color.parseColor(if (dark) "#F3F5FA" else "#111827"),
                            (content.getChildAt(1) as TextView).currentTextColor)
                    } else {
                        val background = content.getChildAt(0).background as RippleDrawable
                        assertEquals(if (dark) Color.argb(232, 28, 32, 41) else Color.argb(245, 255, 255, 255),
                            (background.getDrawable(0) as GradientDrawable).color!!.defaultColor)
                    }
                    ball.refresh()
                    assertSame(content, ball.view)
                }
            }
        } finally {
            ball.destroy()
            RuntimeEnvironment.setQualifiers(originalQualifiers)
        }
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
