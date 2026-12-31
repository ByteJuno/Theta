package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.runBlocking
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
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

    @Test fun materialNativeSession() = render(UiStyle.MATERIAL3)

    @Test fun hyperNativeSession() = render(UiStyle.HYPER)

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
