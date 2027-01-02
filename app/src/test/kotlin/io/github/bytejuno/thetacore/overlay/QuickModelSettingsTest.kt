package io.github.bytejuno.thetacore.overlay

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.settings.chooseSetting
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.entry.*
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.subagent.*
import io.github.bytejuno.thetacore.ui.theme.*
import java.io.File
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuickModelSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun settle() { rule.mainClock.advanceTimeBy(800); rule.waitForIdle() }
    private fun text(label: String) = rule.onNodeWithText(label)
    private fun capture(name: String, sheet: Boolean = false) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "assistant-" + name + ".png").outputStream().use {
            val target = if (sheet) rule.modalCaptureTarget() else rule.onRoot()
            check(target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    @Test fun settingsFollowSessionAndRestoreConfiguredEffortWhenSwitchingModels() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val quick = QuickChatModels(activity)
            val sessions = SessionChatModels(activity)
            sessions.set("s", primary)
            val base = sessions.catalog("s", sampleCatalog)
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme(systemDark = true) {
                    SettingsPage(activity.getString(R.string.floating_progress_title), {}) {
                        QuickModelSettings(quick, base, false, {}, { fail() })
                    }
                }
            } })
            settle()
            rule.chooseSetting("推理强度", "高")
            rule.waitUntil(5000) { quick.choice.value.effort == "high" }
            settle()
            text("助手模型").performClick()
            settle()
            text("跟随对话模型").assertIsDisplayed()
            text("disabled").assertDoesNotExist()
            text("image").assertDoesNotExist()
            capture("picker", true)
            text("Compact").performClick()
            rule.waitUntil(5000) { quick.choice.value.model == secondary }
            settle()
            text("沿用模型设置").performScrollTo().assertIsDisplayed()
            assertEquals(QuickModelChoice.CONFIGURED, quick.choice.value.effort)
            text("高").assertDoesNotExist()
            rule.chooseSetting("推理强度", "中")
            rule.waitUntil(5000) { quick.choice.value.effort == "medium" }
            settle()
            capture("dark")
            assertEquals(QuickModelChoice(secondary, "medium"), QuickChatModels(activity).choice.value)
            assertEquals(primary, sessions.get("s"))
            text("助手模型").performClick()
            settle()
            text("跟随对话模型").performClick()
            rule.waitUntil(5000) { quick.choice.value.model == null }
            settle()
            rule.chooseSetting("推理强度", "模型默认")
            rule.waitUntil(5000) { quick.choice.value.effort == null }
            assertEquals(QuickModelChoice(null, null), QuickChatModels(activity).choice.value)
            assertEquals(primary, quick.choice.value.catalog(base).bindings.activeChatModelRef)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun ballSheetSupportsWorkflowSelectionOnlyAfterExplicitSaveAndCanResetDock() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val items = QuickWorkflowPresets(activity).defaults()
            var result: Pair<BallOptions, Boolean>? = null
            var dismissals = 0
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme(systemDark = true) {
                    BallOptionsSheet(BallOptions(), items, { dismissals++ }) { value, reset ->
                        result = value to reset
                        true
                    }
                }
            } })
            settle()
            text("动一下").assertIsSelected()
            text("小号").performClick()
            text("启动工作流").performClick()
            settle()
            text("保存").assertIsNotEnabled()
            text("截屏翻译").performScrollTo().performClick()
            settle()
            text("截屏翻译").assertIsSelected()
                .assert(hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)))
            capture("ball-workflow", true)
            rule.onNodeWithContentDescription("恢复默认位置").performScrollTo().performClick()
            assertNull(result)
            text("保存").performClick()
            assertEquals(BallOptions(36, 100, BallOptions.action(items[1])) to true, result)
            assertEquals(0, dismissals)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun ballCancelPreservesValuesAndControlsStayReachableAtLargeFontScale() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var dismissed = false
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.45f)) {
                    ThetaTheme {
                        BallOptionsSheet(BallOptions(60, 65, BallOptions.ASK), emptyList(), { dismissed = true }) { _, _ ->
                            fail("Cancel must not save")
                            false
                        }
                    }
                }
            } })
            settle()
            text("Opacity 65%").assertExists()
            text("Small").performScrollTo().performClick()
            text("Wake assistant").performScrollTo().assertIsSelected()
            text("Start workflow").assertIsNotEnabled()
            text("Save").assertIsDisplayed()
            capture("ball-compact", true)
            rule.onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            assertTrue(dismissed)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun wakeSettingsExplainTheScreenAndOnlyLaunchOnTap() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var launches = 0
            val store = WakeupPreferencesStore(activity.noBackupFilesDir)
            store.save(WakeupPreference(autoStartVoice = true))
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme(systemDark = false) {
                    SettingsPage(activity.getString(R.string.floating_progress_title), {}) {
                        val current by store.state.collectAsState()
                        AssistantWakeSettings(current.destination, { choice ->
                            store.update { it.copy(destination = choice) }
                        }) { launches++ }
                    }
                }
            } })
            settle()
            text("助手入口").assertIsDisplayed()
            text(activity.getString(R.string.quick_open_hint)).assertIsDisplayed()
            text(activity.getString(R.string.quick_open_permission)).assertIsDisplayed()
            capture("wake-settings")
            assertEquals(0, launches)
            text("透明助手页").assertIsSelected()
            text("主页面").performClick()
            text("主页面").assertIsSelected()
            assertEquals(WakeupPreference(WakeupDestination.FULL_CHAT, true), WakeupPreferencesStore(activity.noBackupFilesDir).read())
            assertEquals(0, launches)
            text("试用当前设置").performClick()
            assertEquals(1, launches)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun systemShortcutsWaitForATapAndPreserveTheManualFallback() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var widgets = 0
            var installed = 0
            var tiles = 0
            var finish: ((Int) -> Unit)? = null
            activity.setContentView(ComposeView(activity).apply { setContent {
                ThetaTheme(systemDark = true) {
                    SettingsPage(activity.getString(R.string.floating_progress_title), {}) {
                        QuickSystemSettings({ installed }, { ++widgets > 1 }, { tiles++; finish = it })
                    }
                }
            } })
            settle()
            assertEquals(0, tiles); assertEquals(0, widgets)
            val tile = text(activity.getString(R.string.quick_tile_add))
            tile.performClick()
            tile.assertIsNotEnabled()
            val old = requireNotNull(finish)
            rule.runOnIdle { old(R.string.quick_tile_cancelled) }
            text(activity.getString(R.string.quick_tile_cancelled)).assertIsDisplayed()
            tile.performClick()
            rule.runOnIdle { old(R.string.quick_tile_added) }
            tile.assertIsNotEnabled()
            rule.runOnIdle { requireNotNull(finish)(R.string.quick_tile_existing) }
            text(activity.getString(R.string.quick_tile_existing)).assertIsDisplayed()
            val widget = text(activity.getString(R.string.quick_widget_add))
            widget.performClick()
            text(activity.getString(R.string.quick_widget_manual)).assertIsDisplayed()
            capture("shortcuts")
            widget.performClick()
            text(activity.getString(R.string.quick_widget_requested)).assertIsDisplayed()
            rule.runOnIdle { installed = 1 }
            settle()
            text(activity.getString(R.string.quick_widget_count, 1)).assertIsDisplayed()
            assertEquals(2, tiles); assertEquals(2, widgets)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "en-w320dp-h480dp-mdpi")
    fun compactWindowShowsTheActualModelAndCanReturnToFollowing() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val quick = QuickChatModels(activity)
            quick.update { QuickModelChoice(secondary, "low") }
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                followChatModel = { quick.update { it.select(null, sampleCatalog) } })
            activity.setContentView(ComposeView(activity).apply { setContent {
                val choice by quick.choice.collectAsState()
                val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "s"), ModelSelectionState(choice.catalog(sampleCatalog)),
                    ChatApprovalSettings(), ChatPersonaState(busy = false), "", ChatDraftSnapshot("Plan my weekend", emptyList(), null), 0,
                    quickChoice = choice)
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                    ThetaTheme(systemDark = false) { QuickEntrySurface(snapshot, actions, QuickEntryControls({}, {}, {}, false)) }
                }
            } })
            settle()
            capture("compact")
            text("Compact").assertIsDisplayed().performClick()
            settle()
            text(activity.getString(R.string.subagents_follow)).performScrollTo().assertIsEnabled().performClick()
            settle()
            text(activity.getString(R.string.chat_model_effort)).performScrollTo().assertIsDisplayed()
            rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog()))
                .performScrollTo().performClick()
            settle()
            text("Standard").assertIsDisplayed()
            assertNull(quick.choice.value.model)
        } finally { controller.pause().stop().destroy() }
    }
}
