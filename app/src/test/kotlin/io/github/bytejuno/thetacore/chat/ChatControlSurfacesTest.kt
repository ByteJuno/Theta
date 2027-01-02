package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.compose.ui.graphics.asAndroidBitmap
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ChatControlSurfacesTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun englishDrawerAndPicker() = drawerAndPicker(false)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseLargeTextDrawerAndPicker() = drawerAndPicker(true)

    private fun drawerAndPicker(zh: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val catalog = ProviderCatalog(listOf(ConfiguredProvider(ProviderConnection("alpha", "Alpha", "https://example.invalid"),
                listOf(EnabledModel("Atlas"), EnabledModel("Nova")))), ModelBindings(ModelRef("alpha", "Atlas")))
            AndroidAgentStore.open(Files.createTempDirectory("drawer-title").toFile(), BundledSQLiteDriver()).use { store ->
                store.createHistory("s").use { it.appendUserInput("  First\n  question ", emptyList()) }
                var entry by mutableStateOf(store.sessionPreview("s"))
                var plugins by mutableIntStateOf(0)
                var settingsVisits = 0
                var providerVisits = 0
                val actions = actions().copy(settings = { settingsVisits++ }, providers = { providerVisits++ })
                view.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, if (zh) 1.6f else 1f)) {
                        MaterialTheme(colorScheme = if (zh) darkColorScheme() else lightColorScheme()) {
                            DefaultChatSurface(ChatUiSnapshot(ChatState(loading = false, sessionId = "s",
                                sessions = listOf(entry), contextWindowTokens = 8192), ModelSelectionState(catalog),
                                ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                                ChatDraftSnapshot("", emptyList(), null), plugins), actions)
                        }
                    }
                }
                fun capture(node: SemanticsNodeInteraction, page: String) {
                    val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
                    val name = (if (zh) "zh-dark-320-large" else "en-light-360") + "-$page.png"
                    java.io.File(dir, name).outputStream().use {
                        check(node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
                fun open() { rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick() }
                fun label(id: Int) = rule.onNodeWithText(activity.getString(id))
                fun settingsButton() = rule.onNodeWithContentDescription(activity.getString(R.string.chat_settings))
                fun dismissDrawer() {
                    rule.runOnIdle { activity.onBackPressedDispatcher.onBackPressed() }
                    rule.waitForIdle()
                }
                open()
                rule.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
                rule.onNodeWithText("First question").assertIsDisplayed()
                rule.onNodeWithText("0").assertDoesNotExist()
                settingsButton().assertIsDisplayed()
                capture(rule.onRoot(), "drawer")
                label(R.string.chat_search_sessions).performClick()
                val editor = rule.onNode(isFocused() and hasSetTextAction())
                editor.performTextInput("First")
                label(R.string.cancel).performClick()
                settingsButton().performClick()
                rule.runOnIdle {
                    assertEquals(1, settingsVisits)
                }
                rule.onNodeWithText("First question").assertIsDisplayed()
                dismissDrawer()
                rule.runOnIdle {
                    store.sessionMetadata.rename("s", "First manual title")
                    entry = store.sessionPreview("s")
                    plugins = 2
                }
                open()
                rule.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
                rule.onNodeWithText("First manual title").assertIsDisplayed()
                rule.onNodeWithText("2").assertIsDisplayed()
                settingsButton().performClick()
                rule.runOnIdle { assertEquals(2, settingsVisits) }
                dismissDrawer()
                rule.onNodeWithContentDescription(activity.getString(R.string.chat_composer_model, "Atlas")).performClick()
                rule.onNode(isSelected() and hasText("Atlas")).assertIsDisplayed()
                rule.onNodeWithText("Nova").assertIsNotSelected()
                rule.onNodeWithText(activity.getString(R.string.picker_provider_session_window, "Alpha", 8192L)).assertDoesNotExist()
                val manage = rule.onNodeWithText(if (zh) "管理服务商与模型" else "Manage providers & models")
                manage.assertDoesNotExist()
                capture(rule.modalCaptureTarget(), "picker")
                rule.runOnIdle { assertEquals(0, providerVisits) }
            }
        } finally { controller.pause().stop().destroy() }
    }
    private fun exercise(scale: Float, dark: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity); activity.setContentView(view)
            val message = message(Role.USER, textPart("typo"))
            var state by mutableStateOf(ChatState(loading = false, sessionId = "s", messages = listOf(message), historyRevision = 1))
            var selected: Pair<ChatForkPoint, String?>? = null
            var queued: Boolean? = null
            var cancelled = false
            var pickedFile = false
            val actions = actions().copy(fork = { point, text -> selected = point to text }, queue = { queued = it },
                files = { pickedFile = true },
                cancelQueue = { cancelled = true; state = state.copy(queued = null) })
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        val snapshot = ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                            ChatDraftSnapshot("next", emptyList(), null), 0)
                        ChatWindowLayout { compact ->
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { ChatMessage(message, snapshot, actions) }
                            ChatComposerSurface(compact, snapshot, actions)
                        }
                    }
                }
            }
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun click(node: SemanticsNodeInteraction) {
                node.assertIsDisplayed().assertIsEnabled()
                assertTrue(node.fetchSemanticsNode().boundsInRoot.height >= 40f)
                node.performClick()
            }
            click(rule.onNodeWithContentDescription(activity.getString(R.string.chat_add_attachment)))
            node(R.string.chat_image_add_photo).assertIsDisplayed()
            node(R.string.chat_image_take_photo).assertIsDisplayed()
            click(node(R.string.document_choose))
            rule.runOnIdle { assertTrue(pickedFile) }
            rule.onNodeWithText("typo").performScrollTo().performTouchInput { longClick() }
            click(node(R.string.chat_controls_edit_resend))
            val editor = rule.onNode(hasSetTextAction() and hasText("typo")).performScrollTo()
            editor.assertIsDisplayed()
            assertTrue(editor.fetchSemanticsNode().boundsInRoot.height >= 48f)
            editor.performTextReplacement("corrected")
            click(node(R.string.chat_controls_fork_send).performScrollTo())
            rule.runOnIdle { assertEquals("corrected", selected!!.second); state = state.copy(active = true) }
            fun openFollowUp() = click(rule.onNodeWithContentDescription(activity.getString(R.string.chat_follow_up_options)))
            node(R.string.chat_controls_queue).assertDoesNotExist()
            openFollowUp()
            click(node(R.string.chat_controls_queue)); rule.runOnIdle { assertEquals(false, queued) }
            openFollowUp()
            click(node(R.string.chat_controls_interrupt)); rule.runOnIdle {
                assertEquals(true, queued)
                state = state.copy(queued = QueuedChatMessage("q", "s", "next", emptyList(), emptyList(), null, "run", false, true))
            }
            click(node(R.string.chat_controls_edit_queue).performScrollTo())
            rule.runOnIdle { assertTrue(cancelled) }
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun englishControlsAndForkEditorDispatchExpectedActions() = exercise(1f, false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseSmallScreenLargeTextControlsRemainReachable() = exercise(2f, true)

    @Test fun followUpMenuSurvivesStreamingButCannotTargetASuccessorOrAnotherSession() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var chat by mutableStateOf(ChatState(loading = false, active = true, sessionId = "s", executionId = "first"))
            val submissions = mutableListOf<Pair<String?, Boolean>>()
            activity.setContentView(ComposeView(activity).apply { setContent {
                val current = chat
                val snapshot = ChatUiSnapshot(current, ModelSelectionState(), ChatApprovalSettings(),
                    ChatPersonaState(busy = false), "", ChatDraftSnapshot("my draft", emptyList(), null), 0)
                val callbacks = actions().copy(queue = { submissions.add(current.executionId to it) })
                MaterialTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
                        ComposerFollowUpButton(snapshot, callbacks, editable = true, boundary = 570)
                    }
                }
            } })
            fun open() = rule.onNodeWithContentDescription(activity.getString(R.string.chat_follow_up_options)).performClick()
            fun steer() = rule.onNodeWithText(activity.getString(R.string.chat_controls_interrupt))
            open()
            rule.runOnIdle { chat = chat.copy(draft = "streaming") }
            steer().assertIsDisplayed()
            rule.runOnIdle { chat = chat.copy(executionId = "second") }
            steer().assertDoesNotExist()
            open()
            steer().assertIsDisplayed()
            rule.runOnIdle { chat = chat.copy(sessionId = "other") }
            steer().assertDoesNotExist()
            open()
            rule.runOnIdle { chat = chat.copy(active = false) }
            rule.waitForIdle()
            rule.runOnIdle { chat = chat.copy(active = true) }
            steer().assertDoesNotExist()
            rule.runOnIdle { assertTrue(submissions.isEmpty()) }
            open()
            steer().performClick()
            rule.runOnIdle { assertEquals(listOf("second" to true), submissions) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun resendKeepsOversizedPasteButOnlySubmitsTheCorrectedPrompt() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val prompt = message(Role.USER, textPart("Original"), mediaPart(MediaKind.IMAGE, blobRef("img", "image/png", 5)))
            val chat = ChatState(loading = false, sessionId = "s", messages = listOf(prompt), historyRevision = 3)
            val snapshot = ChatUiSnapshot(chat, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                "", ChatDraftSnapshot("", emptyList(), null), 0)
            val sent = mutableListOf<String?>()
            var closed = 0
            val callbacks = actions().copy(fork = { _, text -> sent.add(text) })
            activity.setContentView(ComposeView(activity).apply { setContent {
                MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatResendEditor(prompt, snapshot, callbacks) { closed++ }
                } }
            } })
            val editor = rule.onNode(hasSetTextAction())
            val send = rule.onNodeWithText(activity.getString(R.string.chat_controls_fork_send))
            val error = rule.onNodeWithText(activity.getString(R.string.queue_long))
            val corrected = "word ".repeat(6399) + "end😀"
            assertEquals(32_000, corrected.length)
            editor.assertTextContains("Original")
            send.assertIsEnabled()
            editor.performTextReplacement(corrected + " ")
            editor.assertTextContains(corrected + " ")
            error.assertExists()
            send.assertIsNotEnabled()
            assertTrue(sent.isEmpty()); assertEquals(0, closed)
            editor.performTextClearance()
            send.assertIsEnabled() // An existing attachment alone is valid, but cannot bypass the length limit.
            editor.performTextReplacement(corrected)
            error.assertDoesNotExist()
            send.performScrollTo().assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(listOf(corrected), sent); assertEquals(1, closed) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun captureStoryNotePreviewsTheMergedTextAndNeverChangesAnOrdinaryChat() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val reply = message(Role.ASSISTANT, textPart("Meet at the pier."))
            val story = io.github.bytejuno.thetacore.agent.ledger.CharacterChat("jun",
                io.github.bytejuno.thetacore.agent.ledger.CharacterCard("Jun"), "Kai", notes = "First day.")
            var chat by mutableStateOf(ChatState(loading = false, sessionId = "story", character = story,
                messages = listOf(reply), historyRevision = 1))
            val saves = mutableListOf<String>()
            val ui = actions().copy(saveStory = { id, before, name, description, notes ->
                assertEquals("story", id)
                assertEquals(story, before)
                assertEquals("Kai", name)
                assertEquals("", description)
                saves.add(notes)
                true
            })
            activity.setContentView(ComposeView(activity).apply { setContent {
                val snapshot = ChatUiSnapshot(chat, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                    "", ChatDraftSnapshot("", emptyList(), null), 0)
                MaterialTheme { Column { ChatReadingFlow(snapshot, ui) } }
            } })
            val add = activity.getString(R.string.character_story_add)
            fun menu() = rule.onNodeWithContentDescription(activity.getString(R.string.chat_message_actions)).performClick()
            fun open() {
                menu()
                rule.onNodeWithText(add).performClick()
                rule.mainClock.advanceTimeBy(750)
            }
            open()
            rule.onNode(hasSetTextAction()).assertTextContains("First day.\n\nMeet at the pier.")
            rule.onNodeWithContentDescription(activity.getString(R.string.cancel)).performClick()
            assertTrue(saves.isEmpty())
            open()
            rule.onNode(hasSetTextAction()).performTextReplacement("First day. Meet at noon.")
            rule.onNodeWithText(activity.getString(R.string.chat_save)).performClick()
            rule.runOnIdle { assertEquals(listOf("First day. Meet at noon."), saves) }
            open()
            rule.runOnIdle { chat = chat.copy(sessionId = "normal", character = null) }
            rule.mainClock.advanceTimeBy(1000)
            rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_message_actions)).assertDoesNotExist()
            rule.onNodeWithText(add).assertDoesNotExist()
            assertEquals(1, saves.size)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun replyFooterWrapsStatsWithoutCoveringShareBranchOrRegenerate() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val reply = message(Role.ASSISTANT, textPart("Answer"))
            val stats = ChatUsageStats(lastTurnTtftMs = 1200, lastTurnDecodeMs = 1000, lastTurnOutputTokens = 138)
            val state = ChatState(loading = false, sessionId = "s", historyRevision = 2, usageStats = stats,
                messages = listOf(message(Role.USER, textPart("Question")), reply))
            val snapshot = ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                "", ChatDraftSnapshot("", emptyList(), null), 0)
            val callbacks = actions().copy(branchReply = {})
            var width by mutableStateOf(196.dp)
            activity.setContentView(ComposeView(activity).apply { setContent {
                MaterialTheme {
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.width(width)) {
                            ChatMessage(reply, snapshot, callbacks, isLatestAssistant = true, messageIndex = 1)
                        }
                    }
                }
            } })
            val timing = rule.onNodeWithContentDescription(activity.getString(R.string.chat_turn_stats_cd,
                requireNotNull(formatTurnStatsPill(stats))))
            val buttons = listOf(R.string.chat_controls_copy, R.string.reply_share_text, R.string.reply_branch,
                R.string.chat_controls_regenerate).map { rule.onNodeWithContentDescription(activity.getString(it)) }
            val narrow = timing.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            fun captureFooter(name: String) {
                val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
                java.io.File(dir).mkdirs()
                java.io.File(dir, "reply-$name.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            captureFooter("narrow")
            for (button in buttons) {
                val bounds = button.assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
                assertTrue("button=$bounds timing=$narrow", bounds.bottom <= narrow.top)
            }
            rule.runOnIdle { width = 360.dp }
            val wide = timing.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val last = buttons.last().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            captureFooter("wide")
            assertTrue("last=$last timing=$wide", wide.left >= last.right && wide.top < last.bottom)
            timing.performClick()
            rule.onNodeWithText(activity.getString(R.string.chat_context_perf_title)).assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun replyButtonsShareOnlyAnswerTextAndCanBranchWithoutRegenerating() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val reply = message(Role.ASSISTANT, reasoningPart("private reasoning", null), textPart("Public answer"))
            val chat = ChatState(loading = false, sessionId = "s", historyRevision = 2,
                messages = listOf(message(Role.USER, textPart("private question")), reply))
            var branched: ChatForkPoint? = null
            val callbacks = actions().copy(branchReply = { branched = it }, fork = { _, _ -> error("must not regenerate") })
            val snapshot = ChatUiSnapshot(chat, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                "", ChatDraftSnapshot("", emptyList(), null), 0)
            activity.setContentView(ComposeView(activity).apply { setContent {
                MaterialTheme { Column { ChatMessage(reply, snapshot, callbacks, messageIndex = 1) } }
            } })
            val share = rule.onNodeWithContentDescription(activity.getString(R.string.reply_share_text))
            val branch = rule.onNodeWithContentDescription(activity.getString(R.string.reply_branch))
            share.assertIsDisplayed().performClick()
            val chooser = org.robolectric.Shadows.shadowOf(activity).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val payload = requireNotNull(chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT))
            assertEquals(android.content.Intent.ACTION_SEND, payload.action)
            assertEquals("Public answer", payload.getStringExtra(android.content.Intent.EXTRA_TEXT))
            assertTrue(branched == null)
            branch.assertIsDisplayed().performClick()
            assertEquals(ChatForkPoint("s", 2, 1, Role.ASSISTANT), branched)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun toolTurnShowsOneCardAndOnlyVisibleRepliesHaveActions() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val binding = callBinding("test", "request", null, 0, "wire")
            val user = message(Role.USER, textPart("Check the time"))
            val call = message(Role.ASSISTANT, reasoningPart(null, null), toolCallPart(binding, "host_clock", "{}"))
            val result = message(Role.TOOL, toolResultPart(binding.callId, "12:00"))
            val opaque = message(Role.ASSISTANT, textPart(" "), reasoningPart(null, null))
            val reply = message(Role.ASSISTANT, textPart("It is noon."))
            var chat by mutableStateOf(ChatState(loading = false, sessionId = "s",
                messages = listOf(user, call, result, opaque, reply), historyRevision = 1))
            var selected: ChatForkPoint? = null
            val actions = actions().copy(fork = { point, _ -> selected = point })
            view.setContent {
                val snapshot = ChatUiSnapshot(chat,
                    ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                    ChatDraftSnapshot("", emptyList(), null), 0)
                MaterialTheme { Column { ChatReadingFlow(snapshot, actions) } }
            }
            val menus = rule.onAllNodesWithContentDescription(activity.getString(R.string.chat_message_actions))
            menus.assertCountEquals(0)
            val regenerate = rule.onNodeWithContentDescription(activity.getString(R.string.chat_controls_regenerate))
            rule.onNodeWithText("Check the time").assertIsDisplayed().assertHasClickAction()
            val pendingPill = rule.onNodeWithText(
                activity.getString(R.string.chat_tool_capsule, activity.getString(R.string.chat_builtin_clock), activity.getString(R.string.chat_tool_pending)),
            )
            pendingPill.assertIsDisplayed()
            val beforeExpansion = pendingPill.getUnclippedBoundsInRoot()
            rule.onNodeWithText("host_clock").assertDoesNotExist()
            pendingPill.performClick()
            rule.onNodeWithText("host_clock").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_collapse)).assertDoesNotExist()
            // The pending status stays in the original clickable title; only its body toggles.
            assertEquals(beforeExpansion, pendingPill.assertHasClickAction().getUnclippedBoundsInRoot())
            pendingPill.performClick()
            rule.onNodeWithText("host_clock").assertDoesNotExist()
            pendingPill.performClick()
            rule.onNodeWithText("host_clock").assertIsDisplayed()
            rule.onNodeWithText("12:00").assertDoesNotExist()
            val replyNode = rule.onNodeWithText("It is noon.").assertIsDisplayed()
            val replyTop = replyNode.fetchSemanticsNode().boundsInRoot.top
            rule.runOnIdle {
                chat = chat.copy(historyRevision = 2, messages = listOf(user, call, result, opaque,
                    message(Role.ASSISTANT, textPart("It is noon."))))
            }
            regenerate.assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(ChatForkPoint("s", 2, 4, Role.ASSISTANT), selected)
                chat = chat.copy(messages = listOf(user, call, reply))
            }
            assertEquals(replyTop, replyNode.fetchSemanticsNode().boundsInRoot.top, 0f)
            regenerate.assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun pendingSteeringHasOneRecallTargetAndDoesNotOfferToSteerTwice() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val entry = io.github.bytejuno.thetacore.agent.ledger.ComposerFollowUp("q", "只处理今天的记录")
            val head = QueuedChatMessage("q", "s", entry.text, emptyList(), emptyList(), null, "run", false,
                entry = entry, priorityRuns = mapOf(entry.id to "run"))
            val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "s", queued = head,
                active = true, executionId = "run"), ModelSelectionState(), ChatApprovalSettings(),
                ChatPersonaState(busy = false), "", ChatDraftSnapshot("other", emptyList(), null, emptyList()), 0)
            var recalls = 0
            var paused = false
            val actions = actions().copy(
                recallEntry = { row, done -> assertEquals(entry, row); recalls++; done(true) },
                reviseQueue = { _, _ -> fail("No queue mutation from preview") },
                pauseQueue = { paused = true })
            view.setContent { MaterialTheme {
                Column(Modifier.width(320.dp)) { ChatQueueStatus(snapshot, actions) { fail("Unexpected sheet") } }
            } }
            rule.onNodeWithText(activity.getString(R.string.queue_steering)).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_queue_steer_cd)).assertDoesNotExist()
            System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                java.io.File(dir, "steering-zh.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithText(entry.text).performClick()
            rule.onNodeWithText(activity.getString(R.string.queue_pause)).performClick()
            rule.runOnIdle { assertEquals(1, recalls); assertTrue(paused) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun attachedQueueHasOneActionSurface() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity); activity.setContentView(view)
            val doc = io.github.bytejuno.thetacore.agent.ledger.ComposerDocument("doc", "data.txt", "text/plain", 5, "hello")
            val queued = QueuedChatMessage("q", "s", "next", emptyList(), listOf(doc), null, "run", false, true)
            val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "s", queued = queued),
                ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                ChatDraftSnapshot("next", emptyList(), null, listOf(doc)), 0)
            view.setContent { MaterialTheme { ChatWindowLayout { compact ->
                Spacer(Modifier.weight(1f)); ChatComposerSurface(compact, snapshot, actions())
            } } }
            val nodes = rule.onAllNodesWithText(activity.getString(R.string.chat_controls_cancel_queue))
            nodes.assertCountEquals(1)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun readingEarlierReleasesFollowButReflowAndHorizontalScrollDoNot() {
        val tail = ChatTailAnchor()
        tail.onPreScroll(Offset(0f, 35f), NestedScrollSource.SideEffect)
        tail.onPreScroll(Offset(35f, 0f), NestedScrollSource.UserInput)
        assertTrue(tail.following)
        assertEquals(Offset.Zero, tail.onPreScroll(Offset(0f, 35f), NestedScrollSource.UserInput))
        assertFalse(tail.following)
        tail.onPreScroll(Offset(0f, -5f), NestedScrollSource.UserInput)
        assertFalse(tail.following)
    }

    @Test fun historyPrependIsNotANewUserTurn() {
        val prompt = message(Role.USER, textPart("prompt"))
        val page = ChatState(messageOffset = 40L, messages = listOf(prompt, prompt))
        assertFalse(appendedUserTurn(42L, page))
        assertTrue(appendedUserTurn(41L, page))
        assertFalse(appendedUserTurn(41L, page.copy(showingOlder = true)))
        assertFalse(appendedUserTurn(41L, page.copy(messages = listOf(prompt,
            message(Role.ASSISTANT, textPart("reply"))))))
    }

    @Test fun jumpReachesEndOfSingleOversizedItemIncludingComposerInset() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            lateinit var list: LazyListState
            view.setContent {
                val state = rememberLazyListState()
                SideEffect { list = state }
                Box {
                    LazyColumn(Modifier.height(180.dp).fillMaxWidth(), state = state,
                        contentPadding = PaddingValues(bottom = 44.dp)) {
                        item { Spacer(Modifier.height(600.dp).fillMaxWidth()) }
                    }
                }
                LaunchedEffect(state) {
                    withFrameNanos { }
                    state.revealChatTail()
                }
            }
            rule.waitForIdle()
            rule.runOnIdle {
                assertTrue(list.canScrollBackward)
                assertFalse(list.canScrollForward)
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun tapShowsOneTimestampWithoutReflowAndLongPressOffersCompactActionsOnEitherSide() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val chat = ChatState(loading = false, sessionId = "s", historyRevision = 2,
                messages = listOf(message(Role.USER, textPart("Send this")), message(Role.ASSISTANT, textPart("Received"))),
                messageOffset = 17L, messageTimes = mapOf(17L to 1700000000000L, 18L to 1700000060000L))
            val snapshot = ChatUiSnapshot(chat, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                "", ChatDraftSnapshot("", emptyList(), null), 0)
            activity.setContentView(ComposeView(activity).apply { setContent {
                MaterialTheme { Column { ChatReadingFlow(snapshot, actions()) } }
            } })
            val strings = io.github.bytejuno.thetacore.UiStrings(activity.resources)
            fun time(index: Long) = rule.onNodeWithText(strings.dateTime(chat.messageTimes.getValue(index)))
            val copy = rule.onNodeWithText(strings.get(R.string.chat_controls_copy))
            val user = rule.onNodeWithText("Send this")
            val answer = rule.onNodeWithText("Received")
            user.performTouchInput { click() }
            rule.mainClock.advanceTimeBy(300)
            rule.onAllNodes(isPopup()).assertCountEquals(0)
            assertTrue(time(17).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top >= user.fetchSemanticsNode().boundsInRoot.bottom - 1f)
            copy.assertDoesNotExist()
            answer.performTouchInput { click() }
            rule.mainClock.advanceTimeBy(300)
            time(17).assertDoesNotExist()
            rule.onAllNodes(isPopup()).assertCountEquals(0)
            assertTrue(time(18).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top >= answer.fetchSemanticsNode().boundsInRoot.bottom - 1f)
            answer.performTouchInput { click() }
            rule.mainClock.advanceTimeBy(300)
            time(18).assertDoesNotExist()
            user.performTouchInput { click() }
            rule.mainClock.advanceTimeBy(3200)
            time(17).assertDoesNotExist()
            for ((target, label) in listOf(user to R.string.chat_controls_edit_resend, answer to R.string.chat_controls_regenerate)) {
                target.performTouchInput { longClick() }
                val item = rule.onNodeWithText(strings.get(label)).assertIsDisplayed()
                assertEquals(copy.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, item.fetchSemanticsNode().boundsInRoot.top, 1f)
                assertTrue(rule.onNode(isPopup()).fetchSemanticsNode().boundsInRoot.height <= 84f)
                copy.performTouchInput { click() }
                copy.assertDoesNotExist()
                val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
                assertEquals(if (target === user) "Send this" else "Received", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseMessageMenuFitsNarrowScreensWithLargeTypeAndExplainsRunningLock() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val prompt = message(Role.USER, textPart("总结一下今天的会议"))
            val chat = ChatState(loading = false, sessionId = "s", active = true, messages = listOf(prompt),
                messageTimes = mapOf(0L to 1700000000000L))
            val snapshot = ChatUiSnapshot(chat, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                "", ChatDraftSnapshot("", emptyList(), null), 0)
            var scale by mutableFloatStateOf(1f)
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    io.github.bytejuno.thetacore.ui.theme.ThetaTheme {
                        Box(Modifier.fillMaxSize().padding(top = 140.dp)) {
                            ChatMessage(prompt, snapshot.copy(chat = chat.copy(active = scale > 1f)), actions(), messageIndex = 0)
                        }
                    }
                }
            } })
            fun popup(name: String) {
                val window = rule.onNode(isPopup()).assertIsDisplayed()
                assertTrue(window.fetchSemanticsNode().boundsInRoot.width <= 320f)
                System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                    java.io.File(dir, "message-$name.png").outputStream().use {
                        check(window.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
            }
            val bubble = rule.onNodeWithText("总结一下今天的会议")
            val bubbleBounds = bubble.fetchSemanticsNode().boundsInRoot
            bubble.performTouchInput { click() }
            rule.mainClock.advanceTimeBy(300)
            rule.onAllNodes(isPopup()).assertCountEquals(0)
            val timeText = io.github.bytejuno.thetacore.UiStrings(activity.resources).dateTime(1700000000000L)
            val timeBounds = rule.onNodeWithText(timeText).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(timeBounds.top >= bubbleBounds.bottom - 1f)
            bubble.performTouchInput { longClick() }
            popup("actions")
            val edit = rule.onNodeWithText(activity.getString(R.string.chat_controls_edit_resend))
            edit.assertIsDisplayed().assertIsEnabled()
            rule.runOnIdle { scale = 1.6f }
            edit.assertIsDisplayed().assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.chat_controls_wait_for_run)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_controls_select_text)).assertIsDisplayed()
            popup("actions-large")
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun narrowResendEditorUsesItsOwnRowBelowThePrompt() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val prompt = message(Role.USER, textPart("Original question"))
            val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "s", messages = listOf(prompt)),
                ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                ChatDraftSnapshot("", emptyList(), null), 0)
            view.setContent {
                MaterialTheme { Box { Column(Modifier.width(264.dp)) { ChatMessage(prompt, snapshot, actions()) } } }
            }
            rule.onNodeWithText("Original question").performTouchInput { click() }
            rule.onNodeWithText(activity.getString(R.string.chat_controls_no_time)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_controls_edit_resend)).assertDoesNotExist()
            rule.onNodeWithText("Original question").performTouchInput { longClick() }
            rule.onNodeWithText(activity.getString(R.string.chat_controls_no_time)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_controls_copy)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.chat_controls_edit_resend)).performClick()
            val original = rule.onNode(hasText("Original question") and !hasSetTextAction()).fetchSemanticsNode().boundsInRoot
            val field = rule.onNode(hasSetTextAction()).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(field.top >= original.bottom)
            assertTrue(field.width >= 240f)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun focusedComposerCanKeepTypingAcrossWindowSizeChanges() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            var height by mutableStateOf(540.dp)
            var draft by mutableStateOf("")
            val actions = actions().copy(edit = { draft = it })
            view.setContent {
                Box { Box(Modifier.height(height)) {
                    MaterialTheme { ChatWindowLayout { compact ->
                        Spacer(Modifier.weight(1f))
                        ChatComposerSurface(compact, ChatUiSnapshot(ChatState(loading = false, sessionId = "s"),
                            ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                            ChatDraftSnapshot(draft, emptyList(), null), 0), actions)
                    } }
                } }
            }
            val field = rule.onNode(hasSetTextAction())
            field.performClick().performTextInput("1")
            rule.runOnIdle { height = 360.dp }
            field.assertIsFocused().performTextInput("2")
            rule.runOnIdle { height = 540.dp }
            field.assertIsFocused().performTextInput("3")
            rule.runOnIdle { assertEquals("123", draft) }
        } finally { controller.pause().stop().destroy() }
    }
}
