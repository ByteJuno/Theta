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

    private fun capture(name: String, sheet: Boolean = false) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(dir, "search-$name.png").outputStream().use {
            val target = if (sheet) rule.onNode(isDialog()) else rule.onRoot()
            check(target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun fullHistoryResultAccountsForGreetingAndReturnsToLiveTail() = exercise(UiStyle.HYPER)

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
                val prompt = if (n == 2) question else if (hyper) "第 $n 天的路线怎么走？" else "Day $n plans?"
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
                        Column(Modifier.fillMaxSize()) { ChatReadingFlow(live, actions) }
                    } }
                }
            } })
            fun settle() { rule.mainClock.advanceTimeBy(680); rule.waitForIdle() }
            fun query(text: String) { rule.onNode(hasSetTextAction()).performTextReplacement(text); settle() }
            fun label(id: Int) = activity.getString(id)
            settle()
            rule.onNodeWithText(activity.getString(R.string.chat_nav_outline_count, 20)).performClick()
            settle()
            query("slow")
            query("missing")
            assertEquals(1, cancelled)
            rule.onNodeWithText(label(R.string.chat_nav_no_matches)).assertIsDisplayed()
            query("error")
            rule.onNodeWithText(label(R.string.chat_nav_search_error)).assertIsDisplayed()
            query(needle)
            if (hyper) capture("matches-zh", true) else capture("matches-en-large", true)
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
            rule.onNodeWithText(label(R.string.chat_nav_outline)).performClick()
            settle()
            rule.onNode(hasText(needle) and hasSetTextAction()).assertExists()
            rule.onNodeWithText(label(R.string.chat_nav_clear_search)).performClick()
            query("slow")
            rule.runOnIdle { live = live.copy(chat = chat.copy(sessionId = "different", older = null), stream = "") }
            settle()
            assertEquals(2, cancelled)
            rule.onAllNodes(isDialog()).assertCountEquals(0)
            rule.onNodeWithText(latest).assertIsDisplayed()
            rule.runOnIdle { live = live.copy(chat = chat) }
            settle()
            rule.onNodeWithText(activity.getString(R.string.chat_nav_outline_count, 20)).performClick()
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
