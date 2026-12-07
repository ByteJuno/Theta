package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.robolectric.Robolectric
import io.github.bytejuno.thetacore.agent.protocol.Role as ProtoRole
import io.github.bytejuno.thetacore.agent.protocol.message as protoMessage
import io.github.bytejuno.thetacore.agent.protocol.textPart as protoTextPart
import io.github.bytejuno.thetacore.plugin.PluginRestorePolicy
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.protocol.ContentPart
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
class ChatExtensionsUiTest {
    @Test fun delayedSlashResultsPreserveEditedOrSwitchedDrafts() {
        for (result in listOf(SlashCommandResult.Handled, SlashCommandResult.message("notice"),
            SlashCommandResult.expandPrompt("expanded", autoSend = true))) {
            for (switchSession in listOf(true, false)) {
                val draft = ChatComposerDraft("/run")
                val version = draft.textVersion
                val selected = if (switchSession) "other" else "original"
                if (!switchSession) draft.edit("new text")
                completeSlashCommand(result, { draft.matchesSlashInvocation("original", selected, version) },
                    draft::edit, { error("stale send") }, { error("stale notice") })
                assertEquals(if (switchSession) "/run" else "new text", draft.input)
            }
        }
    }

    @get:Rule
    val rule = createEmptyComposeRule()

    private fun withHostedCompose(content: @Composable () -> Unit, verify: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent { MaterialTheme { content() } }
            rule.waitForIdle()
            verify()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun baseSnapshot(
        draftText: String = "",
        slashCommands: List<SlashCommand> = emptyList(),
        renderers: List<MessagePartRenderer> = emptyList(),
        composerActions: List<io.github.bytejuno.thetacore.plugin.BoundComposerAction> = emptyList(),
        recoveryMode: Boolean = false,
        pluginNotice: String? = null,
    ): ChatUiSnapshot = ChatUiSnapshot(
        chat = ChatState(loading = false, sessionId = "sess-ui"),
        models = ModelSelectionState(),
        approval = ChatApprovalSettings(),
        persona = ChatPersonaState(busy = false),
        stream = "",
        draft = ChatDraftSnapshot(text = draftText, images = emptyList(), error = null),
        enabledPlugins = 1,
        slashCommands = slashCommands,
        messagePartRenderers = renderers,
        composerActions = composerActions,
        recoveryMode = recoveryMode,
        pluginNotice = pluginNotice,
    )

    private fun baseActions(
        onEdit: (String) -> Unit = {},
        onSend: () -> Unit = {},
        onStop: () -> Unit = {},
        onSettings: () -> Unit = {},
        onPlugins: () -> Unit = {},
        onSelectModel: (ModelRef) -> Unit = {},
        onRunSlash: (SlashCommand, String) -> Unit = { _, _ -> },
        onSendDirect: (String) -> Unit = {},
    ): ChatUiActions = ChatUiActions(
        newSession = {},
        selectSession = {},
        deleteSession = {},
        moreSessions = {},
        older = {},
        latest = {},
        olderReplies = {},
        continueSavedStep = {},
        edit = onEdit,
        removeImage = {},
        gallery = {},
        camera = {},
        send = onSend,
        stop = onStop,
        plugins = onPlugins,
        settings = onSettings,
        providers = {},
        approvalSettings = {},
        balanced = {},
        selectModel = onSelectModel,
        selectPersona = {},
        reloadPersona = {},
        decide = { _, _, _ -> },
        resolve = { _, _, _ -> },
        recover = { _, _, _, _ -> },
        input = { _, _, _ -> },
        userImage = { _, _ -> null },
        generatedImage = { _, _ -> null },
        runSlashCommand = onRunSlash,
        sendDirectText = onSendDirect,
    )

    @Test fun sameActionIdAcrossPluginsRendersAndKeepsCorrectCallbacks() {
        val clicked = mutableListOf<String>()
        fun action(label: String) = object : ComposerAction {
            override val id = "quick_action"
            override val label = label
            override fun onClick(ctx: ComposerActionContext) { clicked += label }
        }
        val first = io.github.bytejuno.thetacore.plugin.BoundComposerAction("io.example.first", action("First"))
        val second = io.github.bytejuno.thetacore.plugin.BoundComposerAction("io.example.second", action("Second"))
        var entries by mutableStateOf(listOf(first, second))
        withHostedCompose(content = {
            ChatComposerSurface(false, baseSnapshot(composerActions = entries), baseActions())
        }) {
            rule.onNodeWithText("First").assertIsDisplayed().performClick()
            rule.onNodeWithText("Second").assertIsDisplayed().performClick()
            rule.runOnIdle { entries = listOf(second, first) }
            rule.onNodeWithText("First").performClick()
            assertEquals(listOf("First", "Second", "First"), clicked)
            assertEquals(first.key, first.copy(action = action("Replacement")).key)
        }
    }

    @Test
    fun slashCommandAutocompleteAndComposerActionWorkInComposer() {
        val summarizeCmd = object : SlashCommand {
            override val id = "summarize"
            override val name = "summarize"
            override val description = "Summarize current conversation"
            override suspend fun execute(args: String, ctx: SlashCommandContext) =
                SlashCommandResult.expandPrompt("Please summarize: $args", autoSend = true)
        }
        val translateCmd = object : SlashCommand {
            override val id = "translate"
            override val name = "translate"
            override val description = "Translate text"
            override val usageHint = "<lang>"
            override suspend fun execute(args: String, ctx: SlashCommandContext) = SlashCommandResult.Handled
        }
        var executedCommand: String? = null
        var quickActionClicked = false
        var editedDraft = "/sum"

        val quickAction = object : ComposerAction {
            override val id = "insert_date"
            override val label = "QuickStamp"
            override fun onClick(ctx: ComposerActionContext) {
                quickActionClicked = true
                ctx.setDraft("stamped")
            }
        }

        withHostedCompose(
            content = {
                ChatComposerSurface(
                    compact = false,
                    snapshot = baseSnapshot(
                        draftText = editedDraft,
                        slashCommands = listOf(summarizeCmd, translateCmd),
                        composerActions = listOf(io.github.bytejuno.thetacore.plugin.BoundComposerAction("io.example.quick", quickAction)),
                    ),
                    actions = baseActions(
                        onEdit = { editedDraft = it },
                        onRunSlash = { cmd, _ -> executedCommand = cmd.name },
                    ),
                )
            },
        ) {
            rule.onNodeWithText("/summarize").assertIsDisplayed().performClick()
            assertEquals("summarize", executedCommand)

            rule.onNodeWithText("QuickStamp").assertIsDisplayed().performClick()
            assertTrue(quickActionClicked)
            assertEquals("stamped", editedDraft)
        }

        // Parsing helper checks
        val parsed = parseSlashInvocation("/translate zh hello", listOf(summarizeCmd, translateCmd))
        assertNotNull(parsed)
        assertEquals("translate", parsed!!.command.name)
        assertEquals("zh hello", parsed.args)
    }

    @Test
    fun messagePartRendererOverridesMatchingPartByPriority() {
        val lowRenderer = object : MessagePartRenderer {
            override val id = "low"
            override val priority = 1
            override fun matches(part: ChatMessagePartView): Boolean = part.part is ContentPart.Text
            @Composable override fun Render(part: ChatMessagePartView) {
                Text("LOW_RENDERER")
            }
        }
        val highRenderer = object : MessagePartRenderer {
            override val id = "high"
            override val priority = 10
            override fun matches(part: ChatMessagePartView): Boolean =
                (part.part as? ContentPart.Text)?.text?.startsWith("CARD:") == true
            @Composable override fun Render(part: ChatMessagePartView) {
                val text = (part.part as ContentPart.Text).text.removePrefix("CARD:")
                Text("CUSTOM_CARD:$text")
            }
        }

        val msg = protoMessage(ProtoRole.ASSISTANT, protoTextPart("CARD:Weather Sunny"))
        withHostedCompose(
            content = {
                ChatMessage(
                    message = msg,
                    snapshot = baseSnapshot(renderers = listOf(lowRenderer, highRenderer)),
                    actions = baseActions(),
                )
            },
        ) {
            rule.onNodeWithText("CUSTOM_CARD:Weather Sunny").assertIsDisplayed()
        }
    }

    @Test
    fun replaceableChatSurfaceReceivesLiveStateAndFallsBackInRecoveryMode() {
        val customSurface = object : ChatSurface {
            override val id = "minimal_chat"
            override val displayName = "Minimal Chat"
            override val priority = 5

            @Composable
            override fun Content(stateFlow: StateFlow<ChatSurfaceState>, callbacks: ChatSurfaceCallbacks) {
                val state by stateFlow.collectAsState()
                Column {
                    Text("CUSTOM_SURFACE:${state.sessionId}:${state.draftText}")
                    Button(onClick = { callbacks.onSend("from-custom") }) { Text("CUSTOM_SEND") }
                    Button(onClick = { callbacks.onOpenSettings() }) { Text("CUSTOM_SETTINGS") }
                    Button(onClick = { callbacks.onSwitchModel("p1", "m1") }) { Text("CUSTOM_MODEL") }
                }
            }
        }

        // Normal mode selects custom surface
        val normalPolicy = PluginRestorePolicy(skipCode = false, skipData = false, suspects = emptySet())
        val selected = resolveActiveChatSurface(listOf("io.example.ui" to customSurface), normalPolicy, safeMode = false)
        assertNotNull(selected)
        assertEquals("minimal_chat", selected!!.second.id)

        // Recovery mode ALWAYS falls back to DefaultChatSurface (returns null)!
        val recoveryPolicy = PluginRestorePolicy(skipCode = true, skipData = false, suspects = setOf("io.example.ui"))
        assertNull(resolveActiveChatSurface(listOf("io.example.ui" to customSurface), recoveryPolicy, safeMode = false))
        assertNull(resolveActiveChatSurface(listOf("io.example.ui" to customSurface), normalPolicy, safeMode = true))

        var draft by mutableStateOf("initial")
        var sentText: String? = null
        var settingsOpened = false
        var switchedModel: ModelRef? = null
        var enteredOwner: String? = null
        var inRecovery by mutableStateOf(false)

        withHostedCompose(
            content = {
                CustomChatSurfaceHost(
                    ownerPluginId = "io.example.ui",
                    surface = customSurface,
                    snapshot = baseSnapshot(draftText = draft, recoveryMode = inRecovery),
                    actions = baseActions(
                        onSendDirect = { sentText = it },
                        onSettings = { settingsOpened = true },
                        onSelectModel = { switchedModel = it },
                    ),
                    recoveryMode = inRecovery,
                    enterPluginPage = { owner -> enteredOwner = owner; true },
                    leavePluginPage = {},
                )
            },
        ) {
            assertEquals("io.example.ui", enteredOwner)
            rule.onNodeWithText("CUSTOM_SURFACE:sess-ui:initial").assertIsDisplayed()

            draft = "updated"
            rule.waitForIdle()
            rule.onNodeWithText("CUSTOM_SURFACE:sess-ui:updated").assertIsDisplayed()

            rule.onNodeWithText("CUSTOM_SEND").performClick()
            assertEquals("from-custom", sentText)

            rule.onNodeWithText("CUSTOM_SETTINGS").performClick()
            assertTrue(settingsOpened)

            rule.onNodeWithText("CUSTOM_MODEL").performClick()
            assertEquals(ModelRef("p1", "m1"), switchedModel)

            // Flip to recovery mode -> falls back to DefaultChatSurface (custom surface gone!)
            inRecovery = true
            rule.waitForIdle()
            rule.onNodeWithText("CUSTOM_SURFACE:sess-ui:updated").assertDoesNotExist()
        }
    }
}
