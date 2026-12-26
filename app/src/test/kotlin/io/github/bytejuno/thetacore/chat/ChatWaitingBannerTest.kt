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

    private fun verifyTimerBanner(style: UiStyle) {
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
                    createdAtMs = baseNow - 125_000L,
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
            rule.onNodeWithText(activity.getString(R.string.chat_wakeup_codex_scheduled)).assertIsDisplayed()
            rule.onNodeWithText("02:05").assertIsDisplayed()
            rule.onNodeWithText("PR #42 CI").assertIsDisplayed()
            rule.onNodeWithText("Gradle build").assertIsDisplayed()
            val expectedBase = activity.getString(
                R.string.chat_wakeup_next_check_in,
                activity.getString(R.string.chat_wakeup_in_minutes, 1L),
            )
            rule.onNodeWithText(activity.getString(R.string.chat_wakeup_status_with_more, expectedBase, 1))
                .assertIsDisplayed()
            rule.onNodeWithTag(ChatWaitingUiKeys.STATUS).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_wakeup_limit_reached)).assertIsDisplayed()

            rule.onNodeWithTag(ChatWaitingUiKeys.CHECK_NOW).performClick()
            rule.onNodeWithTag(ChatWaitingUiKeys.CANCEL).performClick()
            assertEquals(listOf("w-timer"), checked)
            assertEquals(listOf("w-timer"), cancelled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun verifyConditionWatchBanner(style: UiStyle) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val baseNow = 200_000L
            val wakeups = listOf(
                SessionWakeupSummary(
                    id = "w-watch",
                    kind = SessionWakeupKind.CONDITION_WATCH,
                    label = "Theta #359/#360 CI",
                    triggerAtMs = baseNow + 3_600_000L,
                    terminalSessionId = null,
                    remainingIterations = 1,
                    intervalSeconds = 20,
                    lastCheckedAtMs = baseNow - 12_000L,
                    checkCount = 4,
                    createdAtMs = baseNow - 84_000L,
                ),
            )
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    ChatWaitingBanner(
                        wakeups = wakeups,
                        limitReached = false,
                        onCheckNow = {},
                        onCancel = {},
                        nowMs = { baseNow },
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithTag(ChatWaitingUiKeys.BANNER).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_wakeup_codex_watching)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_wakeup_check_count, 4)).assertIsDisplayed()
            rule.onNodeWithText("01:24").assertIsDisplayed()
            rule.onNodeWithText("Theta #359/#360 CI").assertIsDisplayed()
            val expectedStatus = activity.getString(
                R.string.chat_wakeup_watching_checked_ago,
                activity.getString(R.string.chat_wakeup_ago_seconds, 12L),
            )
            rule.onNodeWithText(expectedStatus).assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun hyperTimerBannerRendersTwoLinesLimitAndActions() = verifyTimerBanner(UiStyle.HYPER)

    @Test fun materialTimerBannerRendersTwoLinesLimitAndActions() = verifyTimerBanner(UiStyle.MATERIAL3)

    @Test fun hyperConditionWatchBannerRendersLiveCheckedAgo() = verifyConditionWatchBanner(UiStyle.HYPER)

    @Test fun materialConditionWatchBannerRendersLiveCheckedAgo() = verifyConditionWatchBanner(UiStyle.MATERIAL3)

    @Test fun blockedBannerDisplaysSpecificBlockReasonWhenProvided() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val wakeups = listOf(
                SessionWakeupSummary(
                    id = "w-blocked",
                    kind = SessionWakeupKind.PROCESS_EXIT,
                    label = "PR #389 CI",
                    triggerAtMs = null,
                    terminalSessionId = "term-1",
                    remainingIterations = 0,
                    awaitingDelivery = true,
                    blocked = true,
                    blockedReasonRes = R.string.queue_block_unknown,
                ),
            )
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                ThetaTheme {
                    ChatWaitingBanner(
                        wakeups = wakeups,
                        limitReached = false,
                        onCheckNow = {},
                        onCancel = {},
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText(activity.getString(R.string.queue_block_unknown)).assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
