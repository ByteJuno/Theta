package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.textPart
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.provider.ConfiguredProvider
import io.github.bytejuno.thetacore.provider.EnabledModel
import io.github.bytejuno.thetacore.provider.ModelBindings
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.ProviderConnection
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w900dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class TabletSidebarTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    private fun sampleSnapshot(selectedId: String = "alpha"): ChatUiSnapshot {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        val sessions = listOf(
            SessionPreview("alpha", "First preview", "Alpha Session", updatedAtMillis = today),
            SessionPreview("beta", "Second preview", "Beta Session", updatedAtMillis = today),
        )
        return ChatUiSnapshot(
            ChatState(loading = false, sessionId = selectedId, sessions = sessions),
            ModelSelectionState(
                ProviderCatalog(
                    listOf(ConfiguredProvider(ProviderConnection("p1", "Provider", "https://example.invalid"), listOf(EnabledModel("ModelA")))),
                    ModelBindings(ModelRef("p1", "ModelA")),
                ),
            ),
            ChatApprovalSettings(),
            ChatPersonaState(busy = false),
            "",
            ChatDraftSnapshot("", emptyList(), null),
            0,
        )
    }

    private fun withActivity(style: UiStyle, block: (ComponentActivity, ComposeView) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            block(activity, view)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun breakpointAndWidthHelpersMatchTabletSpec() {
        assertFalse(useDockedChatSidebar(599f))
        assertTrue(useDockedChatSidebar(600f))
        assertTrue(useDockedChatSidebar(900f))
        assertEquals(252f, dockedChatSidebarWidthDp(600f), 0.01f)
        assertEquals(308f, dockedChatSidebarWidthDp(800f), 0.01f)
        assertEquals(308f, dockedChatSidebarWidthDp(1200f), 0.01f)
    }

    @Test fun inspectorWidthsRespectTheChatColumn() {
        assertEquals(264f, modalChatSidebarWidthDp(320f), 0.01f)
        assertEquals(302.4f, modalChatSidebarWidthDp(360f), 0.01f)
        assertEquals(340f, modalChatSidebarWidthDp(590f), 0.01f)
        assertFalse(canShowBothChatSidebars(963f))
        assertTrue(canShowBothChatSidebars(964f))
        for (width in 600..1280) {
            val panels = if (canShowBothChatSidebars(width.toFloat())) 2 else 1
            assertTrue(width - panels * dockedChatSidebarWidthDp(width.toFloat()) >= 348f)
        }
    }

    @Test fun inspectorTemporarilyReplacesLeftPanel() = exerciseInspector(UiStyle.HYPER, both = false)

    @Test @Config(qualifiers = "en-w1100dp-h700dp-mdpi")
    fun inspectorAndSessionsCanStayOpenTogether() = exerciseInspector(UiStyle.MATERIAL3, both = true)

    @Test @Config(qualifiers = "en-w1100dp-h850dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextKeepsAllThreeHeadersAligned() = exerciseInspector(UiStyle.HYPER, both = true, fontScale = 1.6f)

    private fun exerciseInspector(style: UiStyle, both: Boolean, fontScale: Float? = null) = withActivity(style) { activity, view ->
        var current by mutableStateOf(sampleSnapshot())
        view.setContent {
            val density = LocalDensity.current
            val scaled = if (fontScale != null) Density(density.density, fontScale) else density
            CompositionLocalProvider(LocalDensity provides scaled) {
                ThetaTheme { DefaultChatSurface(current, actions()) }
            }
        }
        val details = activity.getString(R.string.inspector_title)
        val collapse = activity.getString(R.string.chat_collapse_drawer)
        val menu = activity.getString(R.string.chat_open_drawer)
        rule.onNodeWithContentDescription(collapse).assertIsDisplayed()
        fun center(label: String) = rule.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.center.y
        val toolbar = center(collapse)
        assertEquals("Left pane header", toolbar, center(activity.getString(R.string.chat_drawer_new_chat)), 1f)
        rule.onNodeWithContentDescription(details).performClick()
        rule.onNodeWithText(details).assertIsDisplayed()
        assertEquals("Right pane header", toolbar, center(activity.getString(R.string.chat_close)), 1f)
        rule.onNode(isDialog()).assertDoesNotExist()
        rule.onNodeWithContentDescription(if (both) collapse else menu).assertIsDisplayed()
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        rule.onNodeWithText(activity.getString(R.string.chat_nav_empty_trail)).assertIsDisplayed()
        rule.runOnIdle {
            val question = message(Role.USER, textPart("First question"))
            current = current.copy(chat = current.chat.copy(messages = listOf(question), historyRevision = 1))
        }
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        rule.onNodeWithText(activity.getString(R.string.chat_nav_search_hint), useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.chat_nav_outline)).assertIsDisplayed()
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_close)).performClick()
        rule.onNodeWithText(details).assertDoesNotExist()
        rule.onNodeWithContentDescription(collapse).assertIsDisplayed()
        rule.onNodeWithContentDescription(details).performClick()
        rule.onNodeWithText(details).assertIsDisplayed()
        rule.runOnIdle { current = sampleSnapshot("beta") }
        rule.onNodeWithText(details).assertDoesNotExist()
        rule.onNodeWithContentDescription(collapse).assertIsDisplayed()
    }

    @Test fun hyperTabletSidebarStaysDockedAndCollapsesCleanly() = exerciseTablet(UiStyle.HYPER)
    @Test fun materialTabletSidebarStaysDockedAndCollapsesCleanly() = exerciseTablet(UiStyle.MATERIAL3)

    private fun exerciseTablet(style: UiStyle) = withActivity(style) { activity, view ->
        var current by mutableStateOf(sampleSnapshot("alpha"))
        var selectedId: String? = null
        var settingsClicks = 0
        val callbacks = actions().copy(
            selectSession = { id ->
                selectedId = id
                current = sampleSnapshot(id)
            },
            settings = { settingsClicks++ },
        )
        view.setContent { ThetaTheme { DefaultChatSurface(current, callbacks) } }

        val collapseCd = activity.getString(R.string.chat_collapse_drawer)
        val openCd = activity.getString(R.string.chat_open_drawer)
        rule.waitUntil(5000) {
            rule.onAllNodesWithText("Alpha Session").fetchSemanticsNodes().isNotEmpty()
        }
        // Docked sidebar and composer are simultaneously visible and interactive (no scrim).
        rule.onAllNodesWithText("Alpha Session").assertCountEquals(2)
        rule.onNode(hasText("Alpha Session") and hasText(activity.getString(R.string.app_name))).assertIsDisplayed()
        rule.onNode(hasSetTextAction()).assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithContentDescription(collapseCd).assertIsDisplayed()

        // Selecting a session keeps the docked sidebar open.
        rule.onNodeWithText("Beta Session").performClick()
        rule.waitForIdle()
        assertEquals("beta", selectedId)
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()

        // Opening settings keeps the docked sidebar open.
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_settings)).performClick()
        rule.waitForIdle()
        assertEquals(1, settingsClicks)
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()

        // Collapsing hides sidebar content and toggles button description; re-expanding restores it.
        rule.onNodeWithContentDescription(collapseCd).performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Alpha Session").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithContentDescription(openCd).assertIsDisplayed().performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()
        rule.onNodeWithContentDescription(collapseCd).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-w400dp-h800dp-mdpi")
    fun phoneHeadersKeepTheSameCenterWhenSliding() = withActivity(UiStyle.HYPER) { activity, view ->
        var token by mutableStateOf(0)
        val snapshot = sampleSnapshot()
        view.setContent { ThetaTheme { DefaultChatSurface(snapshot, actions(), drawerDismissToken = token) } }
        fun icon(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
        fun center(id: Int) = icon(id).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.y
        val y = center(R.string.chat_open_drawer)
        icon(R.string.chat_open_drawer).performClick()
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(y, center(R.string.chat_drawer_new_chat), 1f)
        rule.runOnIdle { token++ }
        rule.waitForIdle()
        icon(R.string.inspector_title).performClick()
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(y, center(R.string.chat_close), 1f)
    }

    @Test @Config(qualifiers = "en-w400dp-h800dp-mdpi")
    fun phoneWidthStartsWithDrawerClosed() = withActivity(UiStyle.HYPER) { activity, view ->
        view.setContent { ThetaTheme { DefaultChatSurface(sampleSnapshot(), actions()) } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).assertIsDisplayed()
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()
        rule.onNodeWithText("Beta Session").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "en-w400dp-h800dp-mdpi")
    fun phoneDrawerNavigatesImmediatelyWithoutClosingFirst() = withActivity(UiStyle.HYPER) { activity, view ->
        var settingsClicks = 0
        var taskClicks = 0
        var pluginClicks = 0
        var current by mutableStateOf(sampleSnapshot("alpha"))
        var dismissToken by mutableStateOf(0)
        val callbacks = actions().copy(
            settings = { settingsClicks++ },
            automation = { taskClicks++ },
            plugins = { pluginClicks++ },
        )
        view.setContent {
            ThetaTheme {
                DefaultChatSurface(current, callbacks, drawerDismissToken = dismissToken)
            }
        }
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()

        // Pause clock to verify callbacks fire synchronously with zero drawer-close animation wait.
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_settings)).performClick()
        rule.onNodeWithText(activity.getString(R.string.drawer_tasks)).performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_plugins)).performClick()
        assertEquals(1, settingsClicks)
        assertEquals(1, taskClicks)
        assertEquals(1, pluginClicks)
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()

        // Explicit return-to-chat token snaps the modal drawer closed.
        rule.mainClock.autoAdvance = true
        rule.runOnIdle { dismissToken++ }
        rule.waitForIdle()
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()
        rule.onNodeWithText("Beta Session").assertDoesNotExist()

        // Changing sessionId while drawer is open snaps it closed too.
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        rule.onNodeWithText("Alpha Session").assertIsDisplayed()
        rule.runOnIdle { current = sampleSnapshot("beta") }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Alpha Session").fetchSemanticsNodes().isEmpty())
    }
}
