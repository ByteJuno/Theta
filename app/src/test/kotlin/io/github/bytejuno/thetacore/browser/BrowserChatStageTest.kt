package io.github.bytejuno.thetacore.browser

import android.app.Application
import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BrowserChatStageTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun disposingOutgoingViewportKeepsNewSurfaceAttached() {
        var detaches = 0
        val backend = object : SharedBrowserBackend by SharedBrowserAndBridgesTest.FakeBrowserBackend() {
            override fun attachPreviewSurface(surface: Surface, width: Int, height: Int) = true
            override fun detachPreviewSurface() { detaches++ }
        }
        val controller = SharedBrowserController(backend)
        val firstTexture = SurfaceTexture(0)
        val secondTexture = SurfaceTexture(1)
        val first = Surface(firstTexture)
        val second = Surface(secondTexture)
        try {
            assertTrue(controller.attachPreviewSurface(first, 320, 148))
            assertTrue(controller.attachPreviewSurface(second, 640, 400))
            controller.detachPreviewSurface(first)
            assertEquals(0, detaches)
            controller.detachPreviewSurface(second)
            controller.detachPreviewSurface(second)
            assertEquals(1, detaches)
        } finally {
            first.release()
            second.release()
            firstTexture.release()
            secondTexture.release()
        }
    }

    @Test fun rendersCollapsedCompactAndExpandedStageModesInBothStyles() {
        val controller = SharedBrowserController(SharedBrowserAndBridgesTest.FakeBrowserBackend())
        val state = BrowserControllerState(
            url = "https://example.com/article",
            title = "Example Article",
            agentActive = true,
            activeSessionId = "s1",
            lastAgentActivityMs = System.currentTimeMillis(),
            lastVisualCue = BrowserVisualCue(1L, BrowserCueKind.CLICK, x = 0.5f, y = 0.4f),
        )
        for (style in UiStyle.entries) {
            for (mode in listOf(
                BrowserStageMode.COLLAPSED_CHIP,
                BrowserStageMode.COMPACT_DOCK,
                BrowserStageMode.EXPANDED_PREVIEW,
            )) {
                val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
                try {
                    val activity = activityController.get()
                    runBlocking { themePreferenceStore(activity).setUiStyle(style) }
                    activity.setContentView(ComposeView(activity).apply {
                        setContent {
                            ThetaTheme(systemDark = style == UiStyle.HYPER) {
                                BrowserStageCard(controller = controller, state = state, mode = mode)
                            }
                        }
                    })
                    rule.waitForIdle()
                    rule.onNodeWithText("Example Article").assertIsDisplayed()
                    if (mode == BrowserStageMode.COLLAPSED_CHIP) {
                        rule.onNodeWithText(activity.getString(R.string.browser_stage_running)).assertIsDisplayed()
                        rule.onNodeWithText(activity.getString(R.string.browser_stage_takeover)).assertIsDisplayed()
                    } else {
                        rule.onNodeWithText(activity.getString(R.string.browser_stage_desktop)).assertIsDisplayed()
                        rule.onNodeWithText(activity.getString(R.string.browser_stage_collapse)).assertIsDisplayed()
                        rule.onNodeWithText(activity.getString(R.string.browser_stage_dismiss)).assertIsDisplayed()
                    }
                } finally {
                    activityController.pause().stop().destroy()
                }
            }
        }
    }
}
