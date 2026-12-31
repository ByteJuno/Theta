package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.ui.theme.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConversationSearchTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun capture(name: String) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "search-$name.png").outputStream().use {
            val target = rule.onRoot()
            check(target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun fullHistoryResultAccountsForGreetingAndReturnsToLiveTail() = exercise(UiStyle.HYPER)

    @Test fun drawerMessagesCarryQueryToAnotherChatAndKeepScopeWhenSwitchingTabs() = drawer(UiStyle.HYPER)

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun smallDrawerAtLargeFontKeepsMessageNavigationReachable() = drawer(UiStyle.MATERIAL3)

    private fun drawer(style: UiStyle) {
        val hyper = style == UiStyle.HYPER
        val folder = Files.createTempDirectory("drawer-matches").toFile()
        val store = AndroidAgentStore.open(folder, BundledSQLiteDriver())
        val disk = store.createHistory("trip")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val group = store.sessionMetadata.createGroup(if (hyper) "杭州出行" else "Travel", "trip")
            val scope = SessionGroupFilter.Group(group.id)
            val needle = if (hyper) "日落" else "sunset"
            val answer = if (hyper) "在长桥公园看日落，天黑后沿湖散步。" else "Watch the sunset by the lake."
            val question = if (hyper) "西湖边哪里适合拍照？" else "Plan a walk"
            disk.append(0, listOf(message(Role.USER, textPart(question)), message(Role.ASSISTANT, textPart(answer))))
            val found = disk.searchMessages(needle).items.single()
            val match = ConversationMatch(store.sessionPreview("trip"), 1, found)
            val chat = ChatState(loading = false, sessionId = "home", groups = listOf(group), selectedGroup = scope)
            var live by mutableStateOf(ChatUiSnapshot(chat, ModelSelectionState(), ChatApprovalSettings(),
                ChatPersonaState(busy = false), "", ChatDraftSnapshot("未发送", emptyList(), null), 0))
            var cancelled = false
            var consumed = 0
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                searchConversations = { filter, query -> kotlinx.coroutines.flow.flow {
                    assertEquals(scope, filter)
                    if (query == "慢") try { awaitCancellation() } finally { cancelled = true }
                    emit(ConversationResults(if (query == needle) listOf(match) else emptyList(), 1, true))
                } },
                openConversationMatch = { filter, query, hit ->
                    assertEquals(scope, filter)
                    assertSame(found, hit)
                    val next = chat.copy(sessionId = "trip", historyRevision = hit.revision, messages = disk.recent().messages)
                    live = live.copy(chat = next, conversationJump = ConversationJump(hit, next.copy(showingOlder = true), query))
                },
                consumeConversationJump = { consumed++; live = live.copy(conversationJump = null) },
                searchHistory = { _, _, query -> disk.searchMessages(query) }, readMatch = { live.chat })
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (hyper) 1f else 1.4f)) {
                    ThetaTheme(systemDark = hyper) {
                        // The API 33 software renderer cannot compile the progressive blur shader during capture.
                        CompositionLocalProvider(LocalEnableBlur provides false) { DefaultChatSurface(live, actions) }
                    }
                }
            } })
            fun settle() { rule.mainClock.advanceTimeBy(840); rule.waitForIdle() }
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun query(value: String) { rule.onNode(hasSetTextAction() and isFocused()).performTextReplacement(value); settle() }
            settle()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
            settle()
            text(R.string.chat_search_sessions).performClick()
            text(R.string.chat_drawer_match_messages).performClick()
            query("慢")
            query("无结果")
            assertTrue(cancelled)
            text(R.string.chat_nav_no_matches).assertIsDisplayed()
            query(needle)
            rule.onNodeWithText(answer).assertIsDisplayed()
            text(R.string.chat_drawer_match_sessions).performClick()
            rule.onNodeWithText(answer).assertDoesNotExist()
            text(R.string.chat_drawer_match_messages).performClick()
            settle()
            rule.onNodeWithText(group.name).assertIsDisplayed()
            rule.onNodeWithText(question).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_drawer_new_chat)).assertIsDisplayed()
            val width = rule.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot.width
            val settings = rule.onNodeWithContentDescription(activity.getString(R.string.chat_settings)).fetchSemanticsNode().boundsInRoot
            assertTrue("Query and clear affordance need room at large font sizes", width >= settings.width * 3)
            capture(if (hyper) "drawer-zh" else "drawer-en-large")
            rule.onNodeWithText(answer).performClick()
            settle()
            assertEquals(1, consumed)
            rule.onNodeWithText(answer).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.inspector_title)).performClick()
            settle()
            rule.onNode(hasText(needle) and hasSetTextAction()).assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            disk.close(); store.close(); folder.deleteRecursively()
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun largeTextMaterialSearchRetainsQueryAndDropsOldResults() = exercise(UiStyle.MATERIAL3)

    private fun exercise(style: UiStyle) {
        val hyper = style == UiStyle.HYPER
        val folder = Files.createTempDirectory("search-ui").toFile()
        val store = AndroidAgentStore.open(folder, BundledSQLiteDriver())
        val disk = store.createHistory("trip")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val answer = if (hyper) "沿着白堤走到断桥，傍晚可以在湖边看日落。" else "Follow the lake path until sunset."
            val needle = if (hyper) "日落" else "SUNSET"
            val question = if (hyper) "西湖边哪里适合看日落？" else "Where can we watch the sunset?"
            val latest = if (hyper) "车票已放进明天的行程单。" else "The itinerary is ready."
            repeat(36) { n ->
                val prompt = if (n == 2) question else if (hyper) "第 ${n + 1} 天的路线怎么走？" else "Day ${n + 1} plans?"
                val reply = when (n) {
                    2 -> answer
                    35 -> latest
                    else -> if (hyper) "早上去博物馆，下午去公园散步。" else "Visit the museum and take a walk."
                }
                disk.append(disk.revision(), listOf(message(Role.USER, textPart(prompt)), message(Role.ASSISTANT, textPart(reply))))
            }
            val page = disk.recent(40)
            val chat = ChatState(loading = false, sessionId = "trip", historyRevision = disk.revision(),
                character = CharacterChat("guide", CharacterCard("Jun", greeting = "Welcome")),
                messageOffset = 32, messages = page.messages, older = page.older)
            var live by mutableStateOf(ChatUiSnapshot(chat, ModelSelectionState(), ChatApprovalSettings(),
                ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0))
            var cancelled = 0
            var opens = 0
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                openTerminal = {},
                readOutline = { _, _ -> disk.readOutline() },
                readOutlineTurn = { turn ->
                    val window = disk.readOutlineTurn(turn)
                    chat.copy(showingOlder = true, messages = window.messages, older = null,
                        messageOffset = window.totalMessages - window.messages.size)
                },
                searchHistory = { id, rev, text ->
                    assertEquals(disk.sessionId, id)
                    assertEquals(disk.revision(), rev)
                    if (text == "slow") try { awaitCancellation() } finally { cancelled++ }
                    if (text == "error") error("unavailable")
                    disk.searchMessages(text)
                },
                readMatch = { hit ->
                    opens++
                    val window = disk.readMatch(hit)
                    chat.copy(showingOlder = true, messages = window.messages, older = null,
                        messageOffset = window.totalMessages - window.messages.size)
                })
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, if (hyper) 1f else 1.4f)) {
                    ThetaTheme(systemDark = hyper) { androidx.compose.material3.Surface {
                        ChatNavigationHost(live, actions) { _, _, _, trail ->
                            Column(Modifier.fillMaxSize()) { ChatReadingFlow(live, actions, trail = trail) }
                        }
                    } }
                }
            } })
            fun settle() { rule.mainClock.advanceTimeBy(680); rule.waitForIdle() }
            fun query(text: String) { rule.onNode(hasSetTextAction()).performTextReplacement(text); settle() }
            fun label(id: Int) = activity.getString(id)
            settle()
            rule.onRoot().performTouchInput { swipeLeft() }
            settle()
            rule.onNodeWithText(label(R.string.chat_nav_outline)).assertIsDisplayed()
            rule.onNodeWithContentDescription(label(R.string.inspector_terminal)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_nav_outline_progress, 36, 36)).assertIsDisplayed()
            val sampleReply = if (hyper) "早上去博物馆，下午去公园散步。" else "Visit the museum and take a walk."
            rule.onNodeWithText(answer).assertDoesNotExist()
            rule.onNodeWithText(sampleReply).assertDoesNotExist()
            if (hyper) capture("trail-zh")
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
            val questionLayouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            rule.onNodeWithText(question).assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {
                    assertTrue(it(questionLayouts))
                }
            assertEquals(1, questionLayouts.single().lineCount)
            rule.onNodeWithText(answer).assertDoesNotExist()
            rule.onNodeWithText(question).performClick()
            settle()
            rule.onNodeWithText(label(R.string.chat_nav_outline)).assertDoesNotExist()
            rule.onNodeWithText(question).assertIsDisplayed()
            rule.onNodeWithContentDescription(label(R.string.chat_nav_jump_bottom)).performClick()
            settle()
            rule.onNodeWithText(latest).assertIsDisplayed()
            rule.onRoot().performTouchInput { swipeLeft() }
            settle()
            query("slow")
            query("missing")
            assertEquals(1, cancelled)
            rule.onNodeWithText(label(R.string.chat_nav_no_matches)).assertIsDisplayed()
            query("error")
            rule.onNodeWithText(label(R.string.chat_nav_search_error)).assertIsDisplayed()
            query(needle)
            if (hyper) capture("matches-zh") else capture("matches-en-large")
            rule.onNodeWithText(answer).assertIsDisplayed()
            rule.onNodeWithText(answer).performClick()
            settle()
            assertEquals(1, opens)
            rule.onNodeWithText(answer).assertIsDisplayed()
            rule.onNodeWithText(latest).assertDoesNotExist()
            if (hyper) capture("target-zh")
            rule.runOnIdle { live = live.copy(chat = chat.copy(active = true), stream = "Incoming text") }
            settle()
            rule.onNodeWithText("Incoming text").assertDoesNotExist()
            rule.onRoot().performTouchInput { swipeLeft() }
            settle()
            rule.onNode(hasText(needle) and hasSetTextAction()).assertExists()
            rule.onNodeWithContentDescription(label(R.string.chat_search_clear)).performClick()
            query("slow")
            rule.runOnIdle { live = live.copy(chat = chat.copy(sessionId = "different", older = null), stream = "") }
            settle()
            assertEquals(2, cancelled)
            rule.onAllNodes(isDialog()).assertCountEquals(0)
            rule.onNodeWithText(latest).assertIsDisplayed()
            rule.runOnIdle { live = live.copy(chat = chat) }
            settle()
            rule.onRoot().performTouchInput { swipeLeft() }
            settle()
            query(needle)
            rule.onNodeWithText(answer).performClick()
            settle()
            rule.onNodeWithContentDescription(label(R.string.chat_nav_jump_bottom)).performClick()
            settle()
            rule.onNodeWithText(latest).assertIsDisplayed()
            rule.onNodeWithText(answer).assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
            disk.close(); store.close(); folder.deleteRecursively()
        }
    }
}
