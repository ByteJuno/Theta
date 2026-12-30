package io.github.bytejuno.thetacore.overlay

import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.LocaleList
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.sdk.TaskPhase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FloatingProgressViewTest {
    @Test fun monitoringShowsOpenAndDockButNoExecutionActions() {
        val app = RuntimeEnvironment.getApplication()
        val manager = Shadows.shadowOf(app.getSystemService(WindowManager::class.java)) as org.robolectric.shadows.ShadowWindowManagerImpl
        val window = FloatingProgressWindow(app, { fail("no stop") }, {}, { fail("no supplement") })
        try {
            window.render(FloatingTask("watch", TaskPhase.TOOL, null, monitoring = true, canSupplement = false))
            val view = manager.views.filterIsInstance<FloatingProgressView>().single()
            view.setExpanded(true)
            assertEquals(app.getString(io.github.bytejuno.thetacore.R.string.chat_wakeup_codex_watching), view.status.text.toString())
            assertEquals(View.GONE, view.stopButton.visibility)
            assertEquals(View.GONE, view.supplementButton.visibility)
            assertEquals(View.VISIBLE, view.openButton.visibility)
            assertEquals(View.VISIBLE, view.dockButton.visibility)
            window.render(FloatingTask("run", TaskPhase.MODEL, null))
            assertEquals(View.VISIBLE, view.stopButton.visibility)
        } finally { window.render(null) }
    }

    @Test fun captureKeepsAnUnsentDraftOnlyForItsOwnTask() {
        val app = RuntimeEnvironment.getApplication()
        val manager = Shadows.shadowOf(app.getSystemService(WindowManager::class.java)) as org.robolectric.shadows.ShadowWindowManagerImpl
        fun view() = manager.views.filterIsInstance<FloatingProgressView>().single()
        val task = FloatingTask("original", TaskPhase.TOOL, null, control = ControlTarget.MAIN)
        val window = FloatingProgressWindow(app, {}, {}, { fail("Restoring must never send a draft") })
        try {
            window.render(task)
            view().setSupplementMode(true)
            view().supplementInput.setText("draft")
            for (id in listOf("original", "replacement")) {
                window.prepareForCapture(task.taskId)
                window.render(null)
                window.render(task.copy(taskId = id))
                window.prepareForCapture(null)
                assertEquals(id == task.taskId, view().supplementMode)
                assertEquals(if (id == task.taskId) "draft" else "", view().supplementInput.text.toString())
            }
        } finally { window.render(null) }
    }

    @Test fun dockAndReturnAreScopedToOneTaskAndRapidReversalsSettle() {
        val app = RuntimeEnvironment.getApplication()
        val manager = Shadows.shadowOf(app.getSystemService(WindowManager::class.java)) as org.robolectric.shadows.ShadowWindowManagerImpl
        fun view() = manager.views.filterIsInstance<FloatingProgressView>().single()
        val task = FloatingTask("original", TaskPhase.MODEL, null)
        val window = FloatingProgressWindow(app, {}, {})
        val main = Shadows.shadowOf(Looper.getMainLooper())
        fun advance(ms: Long = 650) = main.idleFor(java.time.Duration.ofMillis(ms))
        try {
            window.render(task)
            advance()
            val initialHeight = view().height
            view().setExpanded(true)
            advance(60)
            view().setExpanded(false)
            advance(45)
            view().setExpanded(true)
            advance()
            assertTrue(view().height > initialHeight)
            assertTrue(view().stopButton.isShown)
            view().dockButton.performClick()
            advance()
            assertTrue(view().docked)
            assertFalse(view().expanded)
            assertEquals(app.dp(48), view().width)
            assertTrue(window.params.x > 0)
            view().setExpanded(true)
            advance()
            view().dockButton.performClick()
            advance()
            assertFalse(view().docked)
            assertEquals(0, window.params.x)
            assertEquals(initialHeight, view().height)
            view().setExpanded(true)
            view().dockButton.performClick()
            window.render(task.copy(taskId = "replacement"))
            advance()
            assertFalse(view().docked)
            assertEquals(0, window.params.x)
        } finally { window.render(null) }
    }

    @Test fun rebindingTaskCancelsHeldPressAndPostedClickButAllowsFreshStop() {
        val app = RuntimeEnvironment.getApplication()
        val manager = Shadows.shadowOf(app.getSystemService(WindowManager::class.java)) as org.robolectric.shadows.ShadowWindowManagerImpl
        for (rebindBeforeUp in listOf(true, false)) {
            val stopped = mutableListOf<FloatingTask>()
            val window = FloatingProgressWindow(app, { stopped += it }, {})
            try {
                val original = FloatingTask("original", TaskPhase.APPROVAL, null)
                val replacement = FloatingTask("replacement", TaskPhase.RECOVERY, null)
                window.render(original)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val view = manager.views.single() as FloatingProgressView
                fun touch(action: Int) {
                    val event = MotionEvent.obtain(1, 10, action, 5f, 5f, 0)
                    try { view.stopButton.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN)
                if (rebindBeforeUp) window.render(replacement)
                touch(MotionEvent.ACTION_UP)
                if (!rebindBeforeUp) window.render(replacement)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                assertTrue("A previous task's gesture must not stop its replacement", stopped.isEmpty())

                touch(MotionEvent.ACTION_DOWN)
                touch(MotionEvent.ACTION_UP)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf(replacement), stopped)

                // Progress changes within one execution must keep its stop gesture usable.
                touch(MotionEvent.ACTION_DOWN)
                val progressed = replacement.copy(phase = TaskPhase.TOOL, toolName = "screen_tap")
                window.render(progressed)
                touch(MotionEvent.ACTION_UP)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf(replacement, progressed), stopped)
                view.stopButton.performClick()
                assertEquals(listOf(replacement, progressed, progressed), stopped)
            } finally { window.render(null) }
        }
    }

    @Test fun windowActuallyDetachesDuringCaptureAndWhenIdleOrPermissionIsRevoked() {
        val app = RuntimeEnvironment.getApplication()
        val manager = Shadows.shadowOf(app.getSystemService(WindowManager::class.java)) as org.robolectric.shadows.ShadowWindowManagerImpl
        val window = FloatingProgressWindow(app, {}, {})
        val state = FloatingProgressState(window::render)
        state.enabled(true)
        state.present(io.github.bytejuno.thetacore.chat.OutputTaskProgress("run", TaskPhase.MODEL, null))
        assertTrue(manager.views.isEmpty())
        state.permission(true); assertEquals(1, manager.views.size)
        val first = manager.views.single()
        state.beforeCapture(); assertTrue(manager.views.isEmpty())
        state.afterCapture(); assertEquals(1, manager.views.size); assertNotSame(first, manager.views.single())
        state.permission(false); assertTrue(manager.views.isEmpty())
        state.permission(true); assertEquals(1, manager.views.size)
        state.enabled(false); assertTrue(manager.views.isEmpty())
        state.enabled(true); state.present(null); assertTrue(manager.views.isEmpty())
    }

    @Test fun repeatedCaptureKeepsStopExpandedOnlyForTheSameExecution() {
        val app = RuntimeEnvironment.getApplication()
        val manager = Shadows.shadowOf(app.getSystemService(WindowManager::class.java)) as org.robolectric.shadows.ShadowWindowManagerImpl
        val window = FloatingProgressWindow(app, {}, {})
        fun view() = manager.views.filterIsInstance<FloatingProgressView>().single()
        val task = FloatingTask("old", TaskPhase.TOOL, null, control = ControlTarget.MAIN)
        try {
            window.render(task)
            view().setExpanded(true)
            for (id in listOf("old", "old", "new")) {
                window.prepareForCapture(task.taskId)
                window.render(null)
                window.render(task.copy(taskId = id))
                window.prepareForCapture(null)
                assertEquals(id == task.taskId, view().expanded)
                if (id == task.taskId) assertEquals(1f, view().alpha, 0f)
            }
        } finally { window.render(null) }
    }

    @Test fun bilingualSmallScreenLargeTextKeepsStopReachableAndAttentionOpensHost() {
        val app = RuntimeEnvironment.getApplication()
        for (language in listOf("en", "zh")) for (night in listOf(false, true)) {
            val configuration = Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(language)); fontScale = 2f; screenWidthDp = 320
                uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val context = app.createConfigurationContext(configuration)
            var stopped: FloatingTask? = null; var opened = 0
            val view = FloatingProgressView(context, { stopped = it }, { opened++ })
            val task = FloatingTask("run", TaskPhase.APPROVAL, null)
            view.bind(task)
            view.measure(View.MeasureSpec.makeMeasureSpec(context.dp(320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(context.dp(640), View.MeasureSpec.AT_MOST))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            assertTrue(view.stopButton.width >= context.dp(48))
            assertTrue(view.stopButton.height >= context.dp(48))
            assertTrue(view.stopButton.right <= view.width)
            assertTrue(view.status.width > 0)
            assertTrue(view.status.height >= context.dp(48))
            assertFalse(view.status.text.isBlank()); assertFalse(view.stopButton.contentDescription.isBlank())
            assertEquals(0, view.status.layout.getEllipsisCount(view.status.layout.lineCount - 1))
            view.stopButton.performClick(); assertEquals(task, stopped)
            view.status.performClick(); assertEquals(1, opened)
            view.bind(task.copy(phase = TaskPhase.RECOVERY)); view.status.performClick(); assertEquals(2, opened)
            val intent = floatingTaskIntent(app)
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        }
    }

    @Test fun draggingStatusSnapsWithoutExpandingOrStoppingAndTapTogglesControlsAndSupplement() {
        val app = RuntimeEnvironment.getApplication()
        var opens = 0; var stops = 0
        val supplements = mutableListOf<FloatingSupplement>()
        val focusStates = mutableListOf<Boolean>()
        val moves = mutableListOf<Triple<Int, Int, Boolean>>()
        val view = FloatingProgressView(app, { stops++ }, { opens++ }, { supplements += it })
        view.onFocusableChanged = { focusStates += it }
        view.bind(FloatingTask("run", TaskPhase.MODEL, null, subtitle = "checking login button"))
        assertEquals(View.VISIBLE, view.subtitle.visibility)
        assertEquals("checking login button", view.subtitle.text.toString())
        view.drag = { x, y, snap -> moves += Triple(x, y, snap) }
        fun touch(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(0, 10, action, x, y, 0)
            try { view.status.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, 0f, 0f); touch(MotionEvent.ACTION_MOVE, 100f, 200f); touch(MotionEvent.ACTION_UP, 100f, 200f)
        assertEquals(listOf(Triple(100, 200, false), Triple(0, 0, true)), moves)
        assertFalse(view.expanded); assertEquals(0, opens); assertEquals(0, stops)

        // Tap header expands Eta-style control drawer.
        touch(MotionEvent.ACTION_DOWN, 0f, 0f); touch(MotionEvent.ACTION_UP, 0f, 0f)
        assertTrue(view.expanded)
        view.openButton.performClick()
        assertEquals(1, opens)
        assertFalse(view.expanded)

        // Expand again and send inline supplement instruction.
        view.status.performClick()
        assertTrue(view.expanded)
        view.supplementButton.performClick()
        assertTrue(view.supplementMode)
        assertEquals(listOf(true), focusStates)
        view.supplementInput.setText("use account B")
        view.sendSupplementButton.performClick()
        assertEquals("run", supplements.single().executionId)
        assertEquals("use account B", supplements.single().text)
        assertFalse(view.supplementMode)
        assertFalse(view.expanded)
        assertEquals(listOf(true, false), focusStates)
    }

    @Test fun retiredWindowCannotSubmitAnOldDraftAfterReplacement() {
        val app = RuntimeEnvironment.getApplication()
        val manager = Shadows.shadowOf(app.getSystemService(WindowManager::class.java)) as org.robolectric.shadows.ShadowWindowManagerImpl
        val sent = mutableListOf<FloatingSupplement>()
        val window = FloatingProgressWindow(app, {}, {}, { sent += it })
        fun view() = manager.views.filterIsInstance<FloatingProgressView>().single()
        try {
            window.render(FloatingTask("one", TaskPhase.MODEL, null))
            val old = view()
            old.setSupplementMode(true)
            old.supplementInput.setText("old draft")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            window.render(null)
            window.render(FloatingTask("two", TaskPhase.MODEL, null))
            old.supplementButton.performClick()
            assertFalse(old.supplementMode)
            old.sendSupplementButton.performClick()
            assertTrue(sent.isEmpty())
            assertTrue(old.supplementInput.text.isNullOrEmpty())
            val current = view()
            current.setSupplementMode(true)
            current.supplementInput.setText("new draft")
            window.render(FloatingTask("two", TaskPhase.APPROVAL, null, canSupplement = false))
            current.sendSupplementButton.performClick()
            assertTrue(sent.isEmpty())
            assertFalse(current.supplementMode)
        } finally { window.render(null) }
    }

    @Test fun onlyPrimaryDisplayActivitiesSuppressLiveUpdates() {
        assertFalse(hasPrimaryActivity(emptyList()))
        assertFalse(hasPrimaryActivity(listOf(4, 7, null)))
        assertTrue(hasPrimaryActivity(listOf(4, android.view.Display.DEFAULT_DISPLAY)))
    }

    @Test fun longResultKeepsOpenVisibleAndClickableBeforeCopy() {
        val app = RuntimeEnvironment.getApplication()
        val payload = OverlayResultPayload("target", "Finished", "Long reply\n".repeat(500), false)
        var opened = false
        val card = OverlayResultCardView(app, payload, {}, { opened = true })
        card.measure(View.MeasureSpec.makeMeasureSpec(app.dp(320), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(app.dp(360), View.MeasureSpec.AT_MOST))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val footer = card.openButton.parent as View
        assertTrue(card.openButton.height > 0)
        assertTrue(footer.top + card.openButton.bottom <= card.height - card.paddingBottom)
        card.openButton.performClick()
        assertTrue(opened)
        val intent = floatingTaskIntent(app, payload.sessionId)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(payload.sessionId, intent.getStringExtra(io.github.bytejuno.thetacore.automation.AUTOMATION_SESSION))
    }

    @Test fun resultCardSupportsCopyDismissAndOpen() {
        val app = RuntimeEnvironment.getApplication()
        var dismissed = 0; var opened = 0
        val payload = OverlayResultPayload("s-1", "Task completed", "All checks passed.", failed = false)
        val card = OverlayResultCardView(app, payload, { dismissed++ }, { opened++ })
        assertEquals("Task completed", card.titleView.text.toString())
        assertEquals("All checks passed.", card.bodyView.text.toString())
        card.copyButton.performClick()
        assertEquals(app.getString(io.github.bytejuno.thetacore.R.string.floating_result_copied), card.copyButton.text.toString())
        card.doneButton.performClick(); assertEquals(1, dismissed)
        card.openButton.performClick(); assertEquals(1, opened)
    }

    @Test fun controlTargetsStayDistinctAndNeverEchoInputOrAllowCrossSessionSupplements() {
        val app = RuntimeEnvironment.getApplication()
        val view = FloatingProgressView(app, {}, {}, {})
        for (target in ControlTarget.entries) {
            val task = FloatingTask("run", TaskPhase.TOOL, "host_screen_input_text", "host/screen_input_text",
                subtitle = "private typed text", control = target, canSupplement = false)
            view.bind(task)
            assertEquals(app.getString(target.label), view.status.text.toString())
            assertFalse(view.subtitle.text.contains("private typed text"))
            assertEquals(View.GONE, view.supplementButton.visibility)
            view.bind(task.copy(phase = TaskPhase.MODEL, subtitle = "private thought"))
            assertEquals(app.getString(target.label), view.status.text.toString())
            assertEquals(View.GONE, view.subtitle.visibility)
        }
    }

    @Test fun defaultsToCenteredTopCapsuleWithCompactWidthAndLocalizedToolTitle() {
        val app = RuntimeEnvironment.getApplication()
        val window = FloatingProgressWindow(app, {}, {})
        assertEquals(android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL, window.params.gravity)
        assertEquals(0, window.params.x)
        assertEquals(app.dp(6), window.params.y)

        val view = FloatingProgressView(app, {}, {})
        view.bind(FloatingTask("run", TaskPhase.TOOL, "host_screen_tap", "host/screen_tap"))
        assertEquals(app.getString(io.github.bytejuno.thetacore.R.string.chat_builtin_screen_tap), view.status.text.toString())
        view.measure(
            View.MeasureSpec.makeMeasureSpec(app.dp(400), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(app.dp(200), View.MeasureSpec.AT_MOST),
        )
        assertTrue("Expected compact centered capsule width <= 264dp, got ${view.measuredWidth}", view.measuredWidth <= app.dp(264))
        view.bind(FloatingTask("run", TaskPhase.TOOL, "i_i_i"))
        view.measure(View.MeasureSpec.makeMeasureSpec(app.dp(320), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(app.dp(640), View.MeasureSpec.AT_MOST))
        assertTrue(view.status.measuredWidth >= app.dp(48))
    }

    @Test fun expandedControlButtonsAlignOnExactSameHorizontalLineInZhAndEn() {
        val app = RuntimeEnvironment.getApplication()
        for (language in listOf("zh", "en")) {
            val configuration = Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(language))
                screenWidthDp = 400
            }
            val context = app.createConfigurationContext(configuration)
            val view = FloatingProgressView(context, {}, {}, {})
            view.bind(FloatingTask("run", TaskPhase.MODEL, null))
            view.setExpanded(true)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(context.dp(400), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(context.dp(400), View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val buttons = listOf(view.supplementButton, view.openButton, view.dockButton, view.stopButton)
            buttons.forEach { btn ->
                assertEquals(View.VISIBLE, btn.visibility)
                assertFalse(btn.contentDescription.isNullOrBlank())
                assertEquals(buttons.first().top, btn.top)
                assertEquals(buttons.first().bottom, btn.bottom)
                assertTrue(btn.height >= context.dp(48))
                assertTrue(btn.width >= context.dp(48))
            }
        }
    }

    @Test fun largeFontAllowsWrappingWithoutLosingTheResultActions() {
        val app = RuntimeEnvironment.getApplication()
        val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("en"))
            fontScale = 1.5f
            screenWidthDp = 280
        })
        val card = OverlayResultCardView(context, OverlayResultPayload("target", "Done", "Result ".repeat(300), false), {}, {})
        card.measure(View.MeasureSpec.makeMeasureSpec(context.dp(256), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(context.dp(400), View.MeasureSpec.AT_MOST))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        for (button in listOf(card.doneButton, card.openButton)) {
            assertEquals(2, button.maxLines)
            assertTrue(button.height >= context.dp(48))
            assertTrue((button.parent as View).top + button.bottom <= card.height - card.paddingBottom)
        }
    }
}
