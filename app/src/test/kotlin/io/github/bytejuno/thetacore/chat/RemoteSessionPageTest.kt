package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.runBlocking
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteSessionPageTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })


    @Test fun lockedLoadingBusyAndUnsupportedActionsCannotWrite() {
        val methods = RemoteConversationActions({}, send = {}, stop = {})
        val state = RemoteConversation("same", "Remote", "", emptyList(), running = true, draft = "/test")
        for (locked in listOf(state.copy(readOnly = true), state.copy(loading = true), state.copy(busy = true))) {
            assertEquals(ChatComposerAvailability(false, false, false, false), locked.availability(methods))
        }
        assertFalse(state.availability(RemoteConversationActions({})).send)
        val locked = methods.copy(requestControl = RemoteChatAction("Take control") {})
        assertEquals(ChatComposerAvailability(false, false, false, false), state.availability(locked))
        assertTrue(state.availability(methods).send)
        assertTrue(state.copy(draft = "").availability(methods).stop)
    }

    @Test fun approvalKeysSurviveRemovalAndStayDistinctFromMessages() {
        val keys = remoteItemKeys('a', listOf("a", "b", "b")) { it }
        assertEquals(3, keys.distinct().size)
        assertEquals(keys.drop(1), remoteItemKeys('a', listOf("b", "b")) { it })
        assertNotEquals(keys.first(), remoteItemKeys('m', listOf("a")) { it }.single())
    }

    @Test fun longHistoryKeepsDuplicateIdsDistinctAndJumpsToTheRightQuestionAndApproval() {
        val tool = RemoteChatItem("dup", RemoteChatKind.TOOL, "pwd", toolState = RemoteToolState.SUCCEEDED)
        val question = RemoteChatItem("dup", RemoteChatKind.USER, "Next")
        val reply = RemoteChatItem("dup", RemoteChatKind.ASSISTANT, "Done")
        val items = listOf(question) + List(1000) { tool } + listOf(reply, question)
        val closed = remoteTimeline(items, emptySet())
        assertEquals(listOf(0, 1, 1001, 1002), closed.map { it.index })
        assertEquals(1000, closed[1].tools)
        assertEquals(4, closed.scrollTarget(1002, true))
        assertEquals(5, closed.scrollTarget(null, false))
        assertEquals(6, closed.scrollTarget(null, true))
        val open = remoteTimeline(items, setOf(closed[1].key))
        assertEquals(1004, open.size)
        assertEquals(open.size, open.map { it.key }.toSet().size)
        assertEquals(items.indices.toList(), open.filterNot { it.summary }.map { it.index })
        assertEquals(1004, open.scrollTarget(1002, false))
        assertEquals(1006, open.scrollTarget(null, true))
    }

    @Test fun noCrossTurnFoldingAndNoHiddenNoticesOrUnsettledTools() {
        val tool = RemoteChatItem("t", RemoteChatKind.TOOL, "cmd", toolState = RemoteToolState.SUCCEEDED)
        val question = RemoteChatItem("q", RemoteChatKind.USER, "Next")
        val reply = RemoteChatItem("a", RemoteChatKind.ASSISTANT, "Done")
        val notice = RemoteChatItem("n", RemoteChatKind.NOTICE, "Notice")
        val thought = RemoteChatItem("r", RemoteChatKind.REASONING, "Check")
        for (pending in listOf(RemoteToolState.RUNNING, RemoteToolState.UNKNOWN)) {
            val rows = remoteTimeline(listOf(tool, reply.copy(text = " "), question, thought,
                tool.copy(toolState = pending), notice, tool.copy(toolState = RemoteToolState.FAILED),
                thought, notice, reply), emptySet(), running = pending == RemoteToolState.RUNNING)
            val expected = if (pending == RemoteToolState.UNKNOWN) listOf(0, 1, 2, 3, 5, 6, 8, 9)
                else listOf(0, 1, 2, 3, 4, 5, 6, 8, 9)
            assertEquals(expected, rows.map { it.index })
            val summaries = rows.filter { it.summary }
            if (pending == RemoteToolState.UNKNOWN) {
                assertEquals(listOf(3, 6), summaries.map { it.index })
                assertEquals(1, summaries.first().tools)
                assertEquals(1, summaries.first().thoughts)
                assertEquals(0, summaries.first().failures)
            } else {
                assertEquals(listOf(6), summaries.map { it.index })
            }
            val failedSummary = summaries.last()
            assertEquals(1, failedSummary.failures)
            assertEquals(1, failedSummary.thoughts)
        }
    }

    @Test fun aPlanOrRunningStepDoesNotPinFinishedCommandsOnEitherSide() {
        val cmd = RemoteChatItem("dup", RemoteChatKind.TOOL, "git status", toolState = RemoteToolState.SUCCEEDED)
        val plan = RemoteChatItem("dup", RemoteChatKind.TOOL, "Steps", "Plan")
        val thought = RemoteChatItem("dup", RemoteChatKind.REASONING, "Checking")
        val reply = RemoteChatItem("a", RemoteChatKind.ASSISTANT, "Done")
        val steps = listOf(cmd, cmd, plan.copy(toolState = RemoteToolState.RUNNING), thought,
            cmd.copy(toolState = RemoteToolState.FAILED))
        assertEquals(steps.indices.toList(), remoteTimeline(steps, emptySet()).map { it.index })
        val messages = steps + reply
        val rows = remoteTimeline(messages, emptySet(), running = true)
        assertEquals(listOf(0, 2, 3, 5), rows.map { it.index })
        assertEquals(2, rows.first().tools)
        assertFalse(rows[1].summary)
        assertEquals(1, rows[2].failures)
        assertEquals(1, rows[2].thoughts)
        val open = remoteTimeline(messages, rows.filter { it.summary }.map { it.key }.toSet(), running = true)
        assertEquals(messages.indices.toList(), open.filterNot { it.summary }.map { it.index })
        assertEquals(open.size, open.map { it.key }.toSet().size)

        // Unknown means the provider omitted a terminal state. It can still be folded once
        // the remote session is settled and an assistant reply follows the step.
        val unknownPlan = listOf(cmd, cmd, plan.copy(toolState = RemoteToolState.UNKNOWN), thought,
            cmd.copy(toolState = RemoteToolState.FAILED), reply)
        val settled = remoteTimeline(unknownPlan, emptySet())
        assertEquals(listOf(0, 5), settled.map { it.index })
        assertTrue(settled.first().summary)
        assertEquals(4, settled.first().tools)
        assertEquals(1, settled.first().thoughts)
        assertEquals(1, settled.first().failures)
        assertEquals(unknownPlan.indices.toList(),
            remoteTimeline(unknownPlan, setOf(settled.first().key)).filterNot { it.summary }.map { it.index })
        assertEquals(listOf(0, 2, 3, 5), remoteTimeline(unknownPlan, emptySet(), running = true).map { it.index })

        val live = remoteTimeline(listOf(thought), emptySet()).single()
        val settledThought = remoteTimeline(listOf(thought, reply), emptySet()).first()
        assertFalse(settledThought.summary)
        assertTrue(live.key != settledThought.key)
        assertEquals(settledThought, remoteTimeline(listOf(thought, reply.copy(text = "Done.")), emptySet()).first())
    }

    @Test fun materialNativeSession() = render(UiStyle.MATERIAL3)

    @Test fun hyperNativeSession() = render(UiStyle.HYPER)

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun materialTimeline() = exerciseTimeline(UiStyle.MATERIAL3)

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun hyperTimeline() = exerciseTimeline(UiStyle.HYPER)

    private fun exerciseTimeline(style: UiStyle) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            var inspected = 0
            val title = "终端命令 · " + "读取工作区记录".repeat(20)
            val base = listOf(RemoteChatItem("q", RemoteChatKind.USER, "检查项目状态"),
                RemoteChatItem("dup", RemoteChatKind.REASONING, "先查看工作区"),
                RemoteChatItem("dup", RemoteChatKind.TOOL, "git status", title, "working tree clean",
                    RemoteToolState.SUCCEEDED, inspect = { inspected++ }),
                RemoteChatItem("dup", RemoteChatKind.TOOL, "ls", "查看文件", toolState = RemoteToolState.RUNNING))
            var state by mutableStateOf(RemoteConversation("s", "项目状态", "", base, running = true))
            fun provider(name: String) = object : RemoteSessionProvider {
                override val id = "shared"
                override val groupTitle = name
                override suspend fun loadSessions() = listOf(ExternalSessionItem("s", "Demo"))
                @Composable override fun SessionDetail(sessionId: String, onBack: () -> Unit) = error("Legacy detail")
                @Composable override fun Present(sessionId: String, host: RemoteSessionHost) {
                    host.Conversation(state, RemoteConversationActions({}))
                }
            }
            val pc = provider("PC Agents")
            var owner by mutableStateOf(pc)
            val local = ChatUiSnapshot(ChatState(loading = false), ModelSelectionState(), ChatApprovalSettings(),
                ChatPersonaState(), "", ChatDraftSnapshot("", emptyList(), null), 0)
            view.setContent { ThetaTheme(systemDark = style == UiStyle.MATERIAL3) {
                RemoteSessionPage(RemoteRoute(owner, "s", {}, { true }), local, actions())
            } }
            fun save(name: String) {
                val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
                java.io.File(dir, "remote-$name-$style.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            val row = rule.onNodeWithText("终端命令", substring = true)
            save("live")
            val bounds = row.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(bounds.bottom - bounds.top <= 36.dp)
            rule.onNodeWithText("working tree clean").assertDoesNotExist()
            val done = base.dropLast(1) + base.last().copy(toolState = RemoteToolState.SUCCEEDED)
            fun reply(text: String) = RemoteChatItem("answer", RemoteChatKind.ASSISTANT, text)
            rule.runOnIdle { state = state.copy(messages = done + reply("  ")) }
            row.assertIsDisplayed()
            rule.runOnIdle { state = state.copy(messages = done + reply("工作区")) }
            row.assertDoesNotExist()
            val summary = rule.onNodeWithText(activity.getString(R.string.timeline_pair,
                activity.getString(R.string.timeline_tools, 2), activity.getString(R.string.timeline_thought, 1)))
            save("answer")
            summary.assertIsDisplayed().performClick()
            row.assertIsDisplayed().performClick()
            rule.runOnIdle { state = state.copy(messages = done + reply("工作区没有改动。"), running = false) }
            rule.onNodeWithText("working tree clean").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_tool_details)).performClick()
            assertEquals(1, inspected)
            rule.runOnIdle { owner = provider("HAPI") }
            summary.assertIsDisplayed()
            row.assertDoesNotExist()
            rule.onNodeWithText("working tree clean").assertDoesNotExist()
            val request = RemoteApproval("rq", "确认执行", "ls", listOf(RemoteChoice("once", "仅此一次"))) { _, _ -> }
            rule.runOnIdle { state = state.copy(messages = base + reply("仍在检查"), approvals = listOf(request)) }
            rule.onNodeWithText("查看文件", substring = true).assertIsDisplayed()
            row.assertDoesNotExist()
            rule.onNodeWithText("仅此一次").assertIsDisplayed()
            save("mixed")
            rule.runOnIdle { state = state.copy(messages = base.dropLast(1) +
                base.last().copy(toolState = RemoteToolState.FAILED) + reply("读取失败")) }
            rule.onNodeWithText(activity.getString(R.string.timeline_issues, 1, 2)).assertIsDisplayed()
            rule.onNodeWithText("仅此一次").assertIsDisplayed()

            val largeOutput = "long plugin output ".repeat(80)
            val unknownPluginCall = RemoteChatItem("plugin-unknown", RemoteChatKind.TOOL,
                "large plugin arguments ".repeat(60), "插件查找", largeOutput, RemoteToolState.UNKNOWN)
            rule.runOnIdle { state = state.copy(messages = base.dropLast(1) + unknownPluginCall + reply("插件结果已整理。"),
                approvals = emptyList(), running = false) }
            val compactPlugin = rule.onNodeWithText(activity.getString(R.string.timeline_tools, 2) + " · " +
                activity.getString(R.string.timeline_thought, 1))
            compactPlugin.assertIsDisplayed()
            rule.onNodeWithText("插件查找").assertDoesNotExist()
            rule.onNodeWithText(largeOutput, substring = true).assertDoesNotExist()
            compactPlugin.performClick()
            val pluginRow = rule.onNodeWithText("插件查找").assertIsDisplayed().assertHasClickAction()
            rule.onNodeWithText(largeOutput, substring = true).assertDoesNotExist()
            pluginRow.performClick()
            rule.onNodeWithText(largeOutput.take(40), substring = true).assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    private fun render(style: UiStyle) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            var localWrites = 0
            var sent = ""
            var received = ""
            var destination = ""
            var oldHost: RemoteSessionHost? = null
            var fail by mutableStateOf(true)
            var locked by mutableStateOf(false)
            val request = RemoteApproval("rq", "Approve file", "demo.txt",
                listOf(RemoteChoice("one", "Allow once", primary = true), RemoteChoice("no", "Deny", reject = true))) {
                    choice, _ -> received = choice
            }
            fun provider(name: String) = object : RemoteSessionProvider {
                override val id = "shared"
                override val groupTitle = name
                override suspend fun loadSessions() = listOf(ExternalSessionItem("s", "Demo"))
                @Composable override fun SessionDetail(sessionId: String, onBack: () -> Unit) = error("Legacy detail")
                @Composable override fun Present(sessionId: String, host: RemoteSessionHost) {
                    if (name == "PC") SideEffect { oldHost = host }
                    var draft by remember { mutableStateOf("") }
                    host.Conversation(RemoteConversation(
                        sessionId, "$name demo", "workspace", listOf(
                            RemoteChatItem("1", RemoteChatKind.USER, "$name question"),
                            RemoteChatItem("2", RemoteChatKind.ASSISTANT, "Native answer"),
                            RemoteChatItem("3", RemoteChatKind.TOOL, "pwd", "Shell", toolState = RemoteToolState.SUCCEEDED),
                        ), approvals = listOf(request), readOnly = locked, draft = draft,
                        details = listOf("remote-directory")),
                        RemoteConversationActions(edit = { draft = it }, send = {
                            if (fail) error("Server rejected")
                            sent = it
                            draft = ""
                        }, shortcuts = listOf(RemoteChatAction("Files", writes = false) {}, RemoteChatAction("Mutate") {})))
                }
            }
            val pc = provider("PC")
            val hapi = provider("HAPI")
            var selected by mutableStateOf(pc)
            val local = ChatUiSnapshot(
                ChatState(loading = false, sessionId = "s", messages = listOf(message(Role.USER, textPart("Local secret")))),
                ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(), "", ChatDraftSnapshot("Local draft", emptyList(), null),
                2, listOf(pc, hapi))
            val navigation = actions().copy(edit = { localWrites++ }, send = { localWrites++ },
                openExternalSession = { _, id -> destination = id })
            view.setContent {
                ThetaTheme(systemDark = style == UiStyle.MATERIAL3) {
                    val owner = selected
                    RemoteSessionPage(RemoteRoute(owner, "s", {}, { owner === selected }), local, navigation)
                }
            }
            rule.onNodeWithText("PC question").assertExists()
            rule.onNodeWithText("Local secret").assertDoesNotExist()
            rule.onNodeWithText("Local draft").assertDoesNotExist()
            rule.onNodeWithText("Allow once").performClick()
            rule.waitUntil(5000) { received == "one" }
            val editor = rule.onNode(hasSetTextAction())
            val send = rule.onNodeWithContentDescription(activity.getString(R.string.chat_send))
            editor.performTextInput("/compact")
            send.performClick()
            rule.onNodeWithText(activity.getString(R.string.remote_failure)).assertExists()
            editor.assertTextContains("/compact")
            rule.runOnIdle { fail = false }
            send.performClick()
            rule.waitUntil(5000) { sent == "/compact" }
            editor.performTextInput("Private PC draft")
            rule.runOnIdle { selected = hapi; locked = true }
            rule.onNodeWithText("HAPI question").assertExists()
            rule.onNodeWithText("Private PC draft").assertDoesNotExist()
            rule.onNodeWithText("PC question").assertDoesNotExist()
            rule.onNodeWithText("Allow once").assertIsNotEnabled()
            send.assertIsNotEnabled()
            rule.runOnIdle { checkNotNull(oldHost).select("stale") }
            assertEquals("", destination)
            assertEquals(0, localWrites)
            rule.onNodeWithContentDescription(activity.getString(R.string.inspector_title)).performClick()
            rule.onNodeWithText("remote-directory").assertIsDisplayed()
            rule.onNodeWithText("Files").assertExists()
            rule.onNodeWithText("Mutate").assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
