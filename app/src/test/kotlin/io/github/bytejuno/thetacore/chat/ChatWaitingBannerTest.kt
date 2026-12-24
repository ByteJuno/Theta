package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class ChatWaitingBannerTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun verifyBanner(style: UiStyle) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val checked = mutableListOf<String>()
            val cancelled = mutableListOf<String>()
            val baseNow = 100_000L
            val wakeups = listOf(
                SessionWakeupSummary(
                    id = "w-timer",
                    kind = SessionWakeupKind.TIMER,
                    label = "PR #42 CI",
                    triggerAtMs = baseNow + 90_000L,
                    terminalSessionId = null,
                    remainingIterations = 2,
                ),
                SessionWakeupSummary(
                    id = "w-proc",
                    kind = SessionWakeupKind.PROCESS_EXIT,
                    label = "Gradle build",
                    triggerAtMs = null,
                    terminalSessionId = "term-1",
                    remainingIterations = 1,
                ),
            )
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    ChatWaitingBanner(
                        wakeups = wakeups,
                        limitReached = true,
                        onCheckNow = { checked += it },
                        onCancel = { cancelled += it },
                        nowMs = { baseNow },
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithTag(ChatWaitingUiKeys.BANNER).assertIsDisplayed()
            rule.onNodeWithText(
                activity.getString(R.string.chat_wakeup_waiting_timer, "PR #42 CI", activity.getString(R.string.chat_wakeup_in_minutes, 1L)),
            ).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_wakeup_waiting_more, 1)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_wakeup_limit_reached)).assertIsDisplayed()

            rule.onNodeWithTag(ChatWaitingUiKeys.CHECK_NOW).performClick()
            rule.onNodeWithTag(ChatWaitingUiKeys.CANCEL).performClick()
            assertEquals(listOf("w-timer"), checked)
            assertEquals(listOf("w-timer"), cancelled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun hyperBannerRendersCountdownMoreLimitAndActions() = verifyBanner(UiStyle.HYPER)

    @Test fun materialBannerRendersCountdownMoreLimitAndActions() = verifyBanner(UiStyle.MATERIAL3)
}
