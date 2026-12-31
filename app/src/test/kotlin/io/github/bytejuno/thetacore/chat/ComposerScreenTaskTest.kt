package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.screen.virtualdisplay.*
import io.github.bytejuno.thetacore.ui.theme.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposerScreenTaskTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val routes = ScreenControlRoutes().apply {
        bind("run", "exec")
        routed("run", RequestedDisplay.MAIN)
    }
    private val running = ChatState(loading = false, active = true, pending = true, sessionId = "chat",
        executionId = "exec", activeExecutionIds = mapOf("chat" to "exec"),
        messages = listOf(message(Role.USER, textPart("帮我查看今天的天气"))))

    @Test fun otherSessionVirtualScreenReplacementAndStaleClicksAreIgnored() {
        val task = requireNotNull(running.screenTask(routes.active.value))
        val other = running.copy(sessionId = "another", executionId = "different",
            activeExecutionIds = mapOf("another" to "different"))
        for (inactive in listOf(other, running.copy(active = false), running.copy(loading = true),
            running.copy(sessionId = "another"), running.copy(executionId = "new"))) {
            assertNull(inactive.screenTask(routes.active.value))
            task.perform(ScreenTaskAction.PAUSE, inactive, routes) { fail() }
            task.perform(ScreenTaskAction.STOP, inactive, routes) { fail() }
        }
        assertTrue(routes.active.value.pauses.isEmpty())
        assertTrue(routes.routed("run", RequestedDisplay.VIRTUAL))
        assertNull(running.screenTask(routes.active.value))
        task.perform(ScreenTaskAction.PAUSE, running, routes) { fail() }
        assertTrue(routes.routed("run", RequestedDisplay.MAIN))
        routes.bind("second", "different")
        routes.routed("second", RequestedDisplay.MAIN)
        task.perform(ScreenTaskAction.PAUSE, running, routes) { fail() }
        assertNull(other.screenTask(routes.active.value))
        task.perform(ScreenTaskAction.STOP, running, routes) { fail() }
        assertEquals(mapOf("exec" to ScreenPause.PAUSED), routes.active.value.pauses)
        val resume = requireNotNull(running.screenTask(routes.active.value))
        routes.bind("run", "replacement")
        routes.routed("run", RequestedDisplay.MAIN)
        routes.pause("replacement")
        resume.perform(ScreenTaskAction.RESUME, running, routes) { fail() }
        assertEquals(mapOf("replacement" to ScreenPause.PAUSED), routes.active.value.pauses)
    }

    @Test fun materialComposerKeepsDraftAndTracksOverlay() = exercise(UiStyle.MATERIAL3)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun narrowHyperComposerKeepsDraftAndTracksOverlay() = exercise(UiStyle.HYPER, scale = 1.5f)
    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun quickComposerHasTheSameControls() = exercise(UiStyle.MATERIAL3, quick = true)

    private fun exercise(style: UiStyle, scale: Float = 1f, quick: Boolean = false) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            val stops = mutableListOf<String>()
            val followUps = mutableListOf<Boolean>()
            var draft by mutableStateOf("")
            val catalog = ProviderCatalog(listOf(ConfiguredProvider(
                ProviderConnection("local", "Local", "https://example.invalid"), listOf(EnabledModel("Atlas")))),
                ModelBindings(ModelRef("local", "Atlas")))
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, { draft = it }, {}, {}, {},
                { fail("Unexpected send") }, { fail("Unscoped stop") }, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                queue = { followUps += it }, screenAction = { request, action ->
                    request.perform(action, running, routes) { stops += it }
                })
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        val targets by routes.active.collectAsState()
                        val snapshot = ChatUiSnapshot(running, ModelSelectionState(catalog), ChatApprovalSettings(),
                            ChatPersonaState(busy = false), "", ChatDraftSnapshot(draft, emptyList(), null), 0,
                            screenTask = running.screenTask(targets))
                        Column(Modifier.fillMaxSize()) {
                            Spacer(Modifier.weight(1f))
                            if (quick) ChatComposerContent(true, snapshot, actions, quickFocus = remember { FocusRequester() })
                            else ChatComposerSurface(false, snapshot, actions)
                        }
                    }
                }
            }
            fun label(resource: Int) = activity.getString(resource)
            fun button(resource: Int) = rule.onNodeWithContentDescription(label(resource))
            fun capture(name: String) {
                val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
                val file = File(dir, "composer-$style-$quick-$name.png")
                file.parentFile!!.mkdirs()
                file.outputStream().use { check(rule.onRoot().captureToImage().asAndroidBitmap()
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
            }
            if (!quick) rule.onNodeWithContentDescription(activity.getString(R.string.chat_composer_model, "Atlas"))
                .assertIsDisplayed().assertIsNotEnabled()
            button(R.string.chat_stop).assertDoesNotExist()
            val pause = button(R.string.main_screen_pause)
            pause.assertIsDisplayed().assertIsEnabled()
            assertTrue(pause.fetchSemanticsNode().boundsInRoot.width >= 48f)
            capture("running")
            rule.onNode(hasSetTextAction()).performTextInput("先看明天")
            val action = requireNotNull(routes.beginAction("run", writes = true))
            pause.performClick()
            button(R.string.main_screen_pausing).assertIsDisplayed().assertIsNotEnabled()
            button(R.string.main_screen_resume).assertDoesNotExist()
            rule.runOnIdle { routes.endAction(action) }
            button(R.string.main_screen_resume).assertIsDisplayed()
            rule.onNodeWithText(label(R.string.main_screen_paused)).assertIsDisplayed()
            capture("paused")
            button(R.string.main_screen_resume).performClick()
            rule.runOnIdle { assertTrue(routes.active.value.pauses.isEmpty()); assertTrue(routes.pause("exec")) }
            button(R.string.main_screen_resume).assertIsDisplayed()
            rule.runOnIdle { assertTrue(routes.resume("exec")) }
            pause.assertIsDisplayed()
            rule.runOnIdle { assertEquals("先看明天", draft); assertTrue(stops.isEmpty() && followUps.isEmpty()) }
            button(R.string.chat_follow_up_options).assertIsDisplayed().performClick()
            rule.onNodeWithText(label(R.string.chat_controls_queue)).assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(listOf(false), followUps) }
            rule.onNodeWithText(label(R.string.control_main)).assertIsDisplayed().performClick()
            rule.onNodeWithText(label(R.string.chat_stop)).assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(listOf("exec"), stops) }
        } finally { controller.pause().stop().destroy() }
    }
}
