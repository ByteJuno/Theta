package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HyperComponentsExpressiveTest {
    private var durationScale = 1f

    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createEmptyComposeRule(effectContext = object : androidx.compose.ui.MotionDurationScale {
        override val scaleFactor: Float get() = durationScale
    })

    private fun screen(style: UiStyle, dark: Boolean, content: @Composable () -> Unit, check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking {
                themePreferenceStore(activity).setUiStyle(style)
                themePreferenceStore(activity).setMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
            }
            activity.setContentView(ComposeView(activity).apply { setContent { ThetaTheme(content = content) } })
            rule.waitForIdle()
            check(activity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    fun segmentedTabsExposeSelectedTabAndDispatchInAllShells() {
        for (style in UiStyle.entries) for (dark in listOf(false, true)) {
            var selected by mutableIntStateOf(0)
            screen(style, dark, {
                ThetaSegmentedTabs(
                    labels = listOf("Overview", "Details"),
                    selectedIndex = selected,
                    onSelect = { selected = it },
                )
            }) {
                rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertCountEquals(2)
                rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and isSelected()).assertIsDisplayed()
                rule.onNodeWithText("Details").performClick()
                rule.runOnIdle { assertEquals(1, selected) }
                rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and isSelected()).assertIsDisplayed()
            }
        }
    }

    @Test
    fun progressControlsRenderAtZeroAndNormalMotionInAllShells() {
        for (scale in listOf(0f, 1f)) {
            durationScale = scale
            for (style in UiStyle.entries) for (dark in listOf(false, true)) {
                screen(style, dark, {
                    Column {
                        ThetaLinearProgress(Modifier.testTag("linear-progress"), progress = { 0.5f })
                        Spacer(Modifier.height(12.dp))
                        ThetaCircularProgress(Modifier.testTag("circular-progress"))
                    }
                }) {
                    rule.onNodeWithTag("linear-progress").assertIsDisplayed()
                    rule.onNodeWithTag("circular-progress").assertIsDisplayed()
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun sheetCommandsBalancePeersAndStackLongLabelsWithoutLosingActions() {
        for (style in UiStyle.entries) {
            var clicked = ""
            screen(style, dark = style == UiStyle.MATERIAL3, {
                Column {
                    ThetaSheetHeader("Tasks", { clicked = "close" }, navigationLabel = "Dismiss")
                    ThetaActionGroup {
                        for (label in listOf("Edit", "Copy", "Move", "Stop")) {
                            ThetaTextButton({ clicked = label }, enabled = label != "Stop") { Text(label) }
                        }
                    }
                    CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                        ThetaActionGroup {
                            ThetaTextButton({ clicked = "save" }) { Text("Save as a separate draft") }
                            ThetaTextButton({ clicked = "cancel" }) { Text("Cancel") }
                        }
                    }
                }
            }) {
                fun bounds(label: String) = rule.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val edit = bounds("Edit")
                val copy = bounds("Copy")
                val move = bounds("Move")
                val stop = bounds("Stop")
                assertEquals(edit.width, copy.width, 1f)
                assertTrue(edit.right < copy.left && edit.bottom < move.top && move.right < stop.left)
                assertEquals(edit.left, move.left, 1f)
                rule.onNodeWithText("Stop").assertIsNotEnabled()
                val save = bounds("Save as a separate draft")
                val cancel = bounds("Cancel")
                assertTrue(save.bottom < cancel.top && save.width > edit.width)
                assertEquals(save.width, cancel.width, 1f)
                rule.onNodeWithText("Save as a separate draft").performClick()
                rule.runOnIdle { assertEquals("save", clicked) }
                rule.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
                rule.runOnIdle { assertEquals("close", clicked) }
            }
        }
    }

    @Test
    fun primaryButtonAndBottomSheetDisplayInAllShells() {
        for (style in UiStyle.entries) for (dark in listOf(false, true)) {
            var clicks = 0
            screen(style, dark, {
                ThetaPrimaryButton(onClick = { clicks++ }) { Text("Primary action") }
            }) {
                rule.onNodeWithText("Primary action").assertIsDisplayed().performClick()
                rule.runOnIdle { assertEquals(1, clicks) }
            }

            screen(style, dark, {
                ThetaBottomSheet(onDismissRequest = {}) { Text("Sheet content") }
            }) {
                rule.onNodeWithText("Sheet content").assertIsDisplayed()
                assertTrue(rule.onNodeWithText("Sheet content").fetchSemanticsNode().boundsInRoot.height > 0f)
            }
        }
    }

    @Test
    fun settingsActionsHaveOneOwnerAndDoNotRepeatTheTitle() {
        for (style in UiStyle.entries) {
            val events = mutableListOf<HapticFeedbackType>()
            val feedback = object : HapticFeedback {
                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                    events += hapticFeedbackType
                }
            }
            var checked by mutableStateOf(false)
            var tab by mutableIntStateOf(0)
            screen(style, false, {
                CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                    Column {
                        SettingsLink("Account", " Account ") {}
                        SettingsSwitchRow("Enabled", checked, { checked = it })
                        SettingsSwitchRow("Disabled", false, { error("Disabled") }, enabled = false)
                        ThetaSegmentedTabs(listOf("First", "Second"), tab, { tab = it })
                    }
                }
            }) {
                rule.onNodeWithText(" Account ").assertDoesNotExist()
                rule.onNodeWithText("Account").assertHasClickAction()
                rule.onNodeWithText("Disabled").assertIsNotEnabled()
                rule.onNodeWithText("Enabled").performClick().assertIsOn()
                rule.onNodeWithText("Enabled").performClick().assertIsOff()
                rule.onNodeWithText("Second").performClick()
                rule.onNodeWithText("Second").performClick()
                rule.runOnIdle {
                    assertEquals(listOf(HapticFeedbackType.ToggleOn, HapticFeedbackType.ToggleOff,
                        HapticFeedbackType.TextHandleMove), events)
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h560dp-mdpi")
    fun longConfirmationKeepsBothActionsWhileTheMessageScrolls() {
        for (style in UiStyle.entries) {
            var dismissed = 0
            val warning = "Keep the rollback files. ".repeat(90)
            val cancel = "Return to settings"
            val confirm = "Delete selected files"
            screen(style, false, {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.4f)) {
                    ThetaConfirmDialog(
                        "Remove files", warning, confirm, cancel, confirmEnabled = false,
                        destructive = true, onConfirm = { error("Disabled") }, onDismiss = { dismissed++ },
                    )
                }
            }) {
                rule.onNodeWithText(warning).assertIsDisplayed()
                rule.onNodeWithText(confirm).assertIsDisplayed().assertIsNotEnabled()
                val primary = rule.onNodeWithText(confirm).fetchSemanticsNode().boundsInRoot
                val secondary = rule.onNodeWithText(cancel).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue("$style $primary $secondary", primary.height >= 48f && secondary.height >= 48f)
                if (style == UiStyle.HYPER) assertTrue(secondary.bottom <= primary.top)
                rule.onNodeWithText(cancel).performClick()
                rule.runOnIdle { assertEquals(1, dismissed) }
            }
        }
    }
}
