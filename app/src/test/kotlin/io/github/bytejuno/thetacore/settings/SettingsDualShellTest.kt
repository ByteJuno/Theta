package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.ChatChoiceDirectory
import io.github.bytejuno.thetacore.chat.ChatChoiceRow
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.theme.MiuixTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class SettingsDualShellTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun screen(style: UiStyle, content: @Composable () -> Unit, check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    val colors = thetaBrandScheme(false)
                    MaterialTheme(colorScheme = colors) {
                        val tokens = thetaTokens(colors).copy(uiStyle = style)
                        CompositionLocalProvider(LocalThetaThemeTokens provides tokens) {
                            if (style == UiStyle.HYPER) {
                                MiuixTheme(colors = miuixColorsFrom(colors, false)) {
                                    ThetaGlassRootHost(content = content)
                                }
                            } else content()
                        }
                    }
                }
            })
            rule.waitForIdle()
            check(activity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun miuixSettingsPreserveInteractionsAndDisabledSemantics() = interactions(UiStyle.HYPER)
    @Test fun md3SettingsPreserveInteractionsAndDisabledSemantics() = interactions(UiStyle.MATERIAL3)

    @Test fun miuixRadioRowsExposeGroupSemanticsAndExclusiveSelection() = radioGroup(UiStyle.HYPER)
    @Test fun md3RadioRowsExposeGroupSemanticsAndExclusiveSelection() = radioGroup(UiStyle.MATERIAL3)
    @Test fun chatChoiceDirectoryExposesGroupSemanticsAndSelection() = chatChoiceGroup(UiStyle.HYPER)
    @Test fun md3ChatChoiceDirectoryExposesGroupSemanticsAndSelection() = chatChoiceGroup(UiStyle.MATERIAL3)

    private fun radioGroup(style: UiStyle) {
        var selected by mutableIntStateOf(0)
        screen(style, {
            SettingsItemGroup(size = 2, radioGroup = true) { index ->
                SettingsRadioRow(
                    label = uiStrings().get(if (index == 0) R.string.providers_title else R.string.web_title),
                    selected = selected == index,
                    onClick = { selected = index },
                )
            }
        }) { activity ->
            rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)).assertExists()
            val first = rule.onNodeWithText(activity.getString(R.string.providers_title))
            val second = rule.onNodeWithText(activity.getString(R.string.web_title))
            first.assertIsSelected()
            second.assertIsNotSelected().performClick()
            first.assertIsNotSelected()
            second.assertIsSelected()
            rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertCountEquals(2)
        }
    }

    private fun chatChoiceGroup(style: UiStyle) {
        val choices = listOf("Quick chat", "Full chat")
        var selected by mutableStateOf(choices.first())
        screen(style, {
            Column(Modifier.fillMaxSize()) {
                ChatChoiceDirectory(
                    choices = choices,
                    id = { it },
                    name = { it },
                    searchLabel = R.string.chat_persona_search,
                    noMatchLabel = R.string.chat_persona_no_match,
                ) { choice ->
                    ChatChoiceRow(choice, selected == choice, enabled = true) { selected = choice }
                }
            }
        }) {
            rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)).assertExists()
            val first = rule.onNodeWithText(choices[0])
            val second = rule.onNodeWithText(choices[1])
            first.assertIsSelected()
            second.assertIsNotSelected().performClick()
            first.assertIsNotSelected()
            second.assertIsSelected()
        }
    }

    private fun interactions(style: UiStyle) {
        var back = 0
        var links = 0
        var toggles = 0
        var choices = 0
        var checked by mutableStateOf(false)
        var selected by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        screen(style, {
            val strings = uiStrings()
            SettingsPage(strings.get(R.string.chat_settings), { back++ }) {
                SettingsItemGroup(3) { index ->
                    when (index) {
                        0 -> SettingsLink(strings.get(R.string.providers_title), strings.get(R.string.chat_settings),
                            icon = R.drawable.ic_settings_back, enabled = enabled) { links++ }
                        1 -> SettingsSwitchRow(strings.get(R.string.import_code), checked, { checked = it; toggles++ },
                            subtitle = strings.get(R.string.import_data), enabled = enabled,
                            switchModifier = Modifier.testTag(strings.get(R.string.import_code)))
                        2 -> SettingsRadioRow(strings.get(R.string.web_title), selected, enabled,
                            subtitle = strings.get(R.string.plugin_env_advisory_notice)) { selected = true; choices++ }
                    }
                }
            }
        }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.providers_title).performScrollTo().performClick()
            assertEquals(1, links)
            node(R.string.import_code).performScrollTo().assertIsOff().performClick().assertIsOn()
            assertEquals(1, toggles)
            rule.onNodeWithTag(activity.getString(R.string.import_code), useUnmergedTree = true).assertExists()
            node(R.string.web_title).performScrollTo().performClick().assertIsSelected()
            assertEquals(1, choices)
            rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertCountEquals(1)
            rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertCountEquals(1)
            rule.runOnIdle { enabled = false }
            for (id in listOf(R.string.providers_title, R.string.import_code, R.string.web_title)) {
                node(id).performScrollTo().assertIsNotEnabled().performTouchInput { click() }
            }
            assertEquals(1, links); assertEquals(1, toggles); assertEquals(1, choices)
            rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).performClick()
            assertEquals(1, back)
            rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            assertEquals(2, back)
        }
    }

    @Test fun nativeMiuixHeaderCollapsesWhileMd3HeaderStaysCompact() {
        scrollHeader(UiStyle.HYPER, collapses = true)
    }

    @Test fun md3HeaderStaysCompactWhenScrolled() = scrollHeader(UiStyle.MATERIAL3, collapses = false)

    private fun scrollHeader(style: UiStyle, collapses: Boolean) {
        screen(style, {
            SettingsPage(uiStrings().get(R.string.chat_settings), {}) {
                repeat(20) { Text(uiStrings().get(R.string.web_title), Modifier.height(70.dp)) }
            }
        }) { activity ->
            val scroller = rule.onNode(hasScrollAction())
            val title = activity.getString(R.string.chat_settings)
            val before = scroller.fetchSemanticsNode().boundsInRoot.top
            val beforeTitleBottom = rule.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.bottom
            scroller.performTouchInput { swipeUp() }
            rule.waitForIdle()
            val after = scroller.fetchSemanticsNode().boundsInRoot.top
            val afterTitleBottom = rule.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.bottom
            if (collapses) {
                assertTrue("Native app bar must release space after an upward gesture", after < before - 10f)
                assertTrue("Native app bar title must collapse upward", afterTitleBottom < beforeTitleBottom - 10f)
            }
            else {
                assertEquals(before, after, .5f)
                assertEquals(beforeTitleBottom, afterTitleBottom, .5f)
            }
            rule.onAllNodesWithText(title).assertCountEquals(1)
            rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).assertIsDisplayed()
        }
    }

    @Test fun miuixSettingsPageRendersCleanlyWithBlurDisabled() {
        screen(UiStyle.HYPER, {
            CompositionLocalProvider(LocalEnableBlur provides false) {
                SettingsPage(uiStrings().get(R.string.chat_settings), {}) {
                    SettingsItemGroup(1) {
                        SettingsLink(uiStrings().get(R.string.providers_title), null) {}
                    }
                }
            }
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.chat_settings)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.providers_title)).assertIsDisplayed()
        }
    }

    @Test fun md3SegmentedRowsHaveTwoDpGapsAndEmptyGroupsEmitNothing() {
        screen(UiStyle.MATERIAL3, {
            Column {
                SettingsItemGroup(0) { error("Empty groups must not compose an item") }
                SettingsItemGroup(2) { index ->
                    SettingsLink(uiStrings().get(if (index == 0) R.string.providers_title else R.string.web_title), null) {}
                }
            }
        }) { activity ->
            val first = rule.onNodeWithText(activity.getString(R.string.providers_title)).fetchSemanticsNode().boundsInRoot
            val last = rule.onNodeWithText(activity.getString(R.string.web_title)).fetchSemanticsNode().boundsInRoot
            assertEquals(2f, last.top - first.bottom, .1f)
        }
    }

    @Test fun miuixWindowsRenderAndDisposeWithTheirPage() = windows(UiStyle.HYPER)
    @Test fun md3WindowsRenderAndDisposeWithTheirPage() = windows(UiStyle.MATERIAL3)
    @Test fun miuixDialogSystemBackUsesItsDismissCallback() = dialogBack(UiStyle.HYPER)

    private fun windows(style: UiStyle) {
        var active by mutableStateOf(true)
        var sheet by mutableStateOf(true)
        var confirms = 0
        screen(style, {
            CompositionLocalProvider(LocalThetaPageActive provides active) {
                val strings = uiStrings()
                if (sheet) ThetaBottomSheet(onDismissRequest = { sheet = false }) {
                    Text(strings.get(R.string.import_code), Modifier.fillMaxWidth())
                } else ThetaDialog(
                    title = strings.get(R.string.chat_settings), onDismissRequest = {},
                    confirmLabel = strings.get(R.string.web_save), onConfirm = { confirms++ },
                ) { Text(strings.get(R.string.import_data)) }
            }
        }) { activity ->
            val body = rule.onNodeWithText(activity.getString(R.string.import_code)).assertIsDisplayed()
            if (style == UiStyle.HYPER) {
                val bounds = body.fetchSemanticsNode().boundsInRoot
                assertEquals(16f, bounds.left, 1f)
                assertEquals(344f, bounds.right, 1f)
            }
            rule.runOnIdle { sheet = false }
            rule.onNodeWithText(activity.getString(R.string.web_save)).performClick()
            assertEquals(1, confirms)
            rule.runOnIdle { active = false }
            rule.onNodeWithText(activity.getString(R.string.import_data)).assertDoesNotExist()
        }
    }

    private fun dialogBack(style: UiStyle) {
        var visible by mutableStateOf(true)
        var dismissals = 0
        screen(style, {
            if (visible) ThetaDialog(
                title = uiStrings().get(R.string.chat_settings),
                onDismissRequest = { dismissals++; visible = false },
            ) {
                Text(uiStrings().get(R.string.import_data))
            }
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.import_data)).assertIsDisplayed()
            rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
            assertEquals(1, dismissals)
            rule.onNodeWithText(activity.getString(R.string.import_data)).assertDoesNotExist()
        }
    }
}
