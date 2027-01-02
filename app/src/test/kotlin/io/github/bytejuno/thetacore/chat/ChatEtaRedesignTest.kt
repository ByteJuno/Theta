package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.bytejuno.thetacore.entry.QuickEntryControls
import io.github.bytejuno.thetacore.entry.QuickEntrySurface
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.subagent.reasoningResource
import io.github.bytejuno.thetacore.terminal.terminalModeLabel
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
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
class ChatEtaRedesignTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    private fun withActivity(style: UiStyle = UiStyle.MATERIAL3, block: (ComponentActivity, ComposeView) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val view = ComposeView(activity)
            activity.setContentView(view)
            block(activity, view)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun unifiedErrorCardSurfacesSpecificCauseBadgeDetailAndCopy() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        val identity = RunIdentity("chain", "s", "run")
        val token = ChatRecoveryToken(identity, 1, null, null, ChatTaskContext("chain", "goal", 0, null, null))
        val detail = ChatFailureDetail(
            code = ModelErrorCode.AUTH,
            httpStatus = 401,
            detail = "authentication_error: Invalid API key provided",
        )
        val state = ChatState(
            loading = false,
            sessionId = "s",
            recovery = token,
            result = RunResult(RunState.FAILED, "Model error: AUTH", 1, 0),
            failureDetail = detail,
        )
        var switched = 0
        var openedProviders = 0
        view.setContent {
            ThetaTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatRecoveryCard(
                        state = state,
                        switchModel = { switched++ },
                        openProviders = { openedProviders++ },
                    ) { _, _, _, _ -> }
                }
            }
        }
        rule.onNodeWithText(activity.getString(R.string.chat_err_auth)).assertIsDisplayed()
        rule.onNodeWithText("HTTP 401 · AUTH").assertIsDisplayed()
        rule.onNodeWithText("authentication_error: Invalid API key provided").assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.chat_err_switch_model)).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_err_open_providers)).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_err_copy)).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_err_copied)).assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(1, switched)
            assertEquals(1, openedProviders)
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            assertTrue(copied.contains("HTTP 401 · AUTH"))
            assertTrue(copied.contains("Invalid API key provided"))
        }
    }

    @Test fun liveThinkingTailRendersAndTogglesExpansion() = withActivity(UiStyle.HYPER) { activity, view ->
        val longThought = (1..10).joinToString("\n") { "Step $it reasoning detail" }
        view.setContent {
            ThetaTheme {
                Column {
                    ChatThinkingTail(
                        reasoningText = longThought,
                        modelLabel = "DeepSeek-R1",
                        showAssistantLabel = true,
                    )
                }
            }
        }
        rule.onNodeWithText(activity.getString(R.string.chat_thinking_live)).assertIsDisplayed()
        val title = rule.onNodeWithText(activity.getString(R.string.chat_thinking_live))
        val previewHeight = rule.onNodeWithText(longThought).fetchSemanticsNode().boundsInRoot.height
        title.performClick()
        assertTrue(rule.onNodeWithText(longThought).fetchSemanticsNode().boundsInRoot.height > previewHeight)
        title.performClick()
        assertEquals(previewHeight, rule.onNodeWithText(longThought).fetchSemanticsNode().boundsInRoot.height, 1f)
    }

    @Test fun compactionNoticeOpensSummaryWithoutAnotherModelCall() = withActivity(UiStyle.HYPER) { activity, view ->
        var chat by mutableStateOf(ChatState(loading = false, sessionId = "s", messages = listOf(
            message(Role.USER, textPart("Plan")), message(Role.ASSISTANT, textPart("First notes. ".repeat(80))),
            message(Role.USER, textPart("What next?")), message(Role.ASSISTANT, textPart("Done")))))
        val callbacks = actions().copy(readSummary = { session ->
            assertEquals("s", session)
            ContextSummary("Next, review the journal.", 2, 0)
        }, compactContext = { fail("No repeat compaction") })
        view.setContent {
            ThetaTheme(systemDark = true) {
                DefaultChatSurface(ChatUiSnapshot(chat, ModelSelectionState(loading = false), ChatApprovalSettings(),
                    ChatPersonaState(), "", ChatDraftSnapshot("", emptyList(), null), 0), callbacks)
            }
        }
        rule.runOnIdle { chat = chat.copy(notice = R.string.chat_context_compacted) }
        rule.waitForIdle()
        val marker = rule.onNodeWithText(activity.getString(R.string.insights_open_summary)).assertIsDisplayed()
        val composer = rule.onNodeWithContentDescription(activity.getString(R.string.chat_shell_glass_bottom))
        assertTrue(marker.fetchSemanticsNode().boundsInRoot.bottom <= composer.fetchSemanticsNode().boundsInRoot.top)
        marker.performClick()
        rule.onNodeWithText("Next, review the journal.").assertIsDisplayed()
        rule.onAllNodesWithText(activity.getString(R.string.insights_unknown)).assertCountEquals(2)
    }

    @Test fun welcomeSuggestionsAndComposerControlsWorkInBothShells() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        val model = EnabledModel(
            modelId = "o3-mini",
            reasoningLevels = listOf("low", "medium", "high"),
            parameters = OpenAiParameters(reasoningLevel = "medium"),
            contextWindow = 128_000,
        )
        val catalog = ProviderCatalog(
            listOf(ConfiguredProvider(ProviderConnection("p", "OpenAI", "https://example.invalid", protocol = "openai-responses"), listOf(model))),
            ModelBindings(ModelRef("p", "o3-mini")),
        )
        var pickedSuggestion: String? = null
        var selectedLevel: String? = "unset"
        var compacted = 0
        var chatState by mutableStateOf(
            ChatState(
                loading = false,
                sessionId = "s",
                messages = emptyList(),
                usageStats = ChatUsageStats(
                    lastInputTokens = 16_000L,
                    lastOutputTokens = 2_000L,
                    totalInputTokens = 16_000L,
                    totalOutputTokens = 2_000L,
                    totalCacheReadTokens = 8_000L,
                    lastTurnDurationMs = 1_500L,
                    lastTurnTtftMs = 400L,
                    lastTurnDecodeMs = 1_000L,
                    lastTurnOutputTokens = 45L,
                    turns = 1,
                    steps = 1,
                ),
            ),
        )
        val callbacks = actions().copy(
            sendSuggestion = { pickedSuggestion = it },
            selectReasoningLevel = { selectedLevel = it },
            compactContext = { compacted++ },
        )
        view.setContent {
            ThetaTheme {
                DefaultChatSurface(
                    ChatUiSnapshot(
                        chat = chatState,
                        models = ModelSelectionState(catalog),
                        approval = ChatApprovalSettings(),
                        persona = ChatPersonaState(busy = false),
                        stream = "",
                        draft = ChatDraftSnapshot("", emptyList(), null),
                        enabledPlugins = 0,
                    ),
                    callbacks,
                )
            }
        }
        // Welcome suggestion cards work on empty session.
        rule.onNodeWithText(activity.getString(R.string.chat_welcome_card_1_title)).assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(activity.getString(R.string.chat_welcome_card_1_prompt), pickedSuggestion)
        }
        val modelButton = rule.onNodeWithContentDescription(activity.getString(R.string.chat_composer_model, "o3-mini"))
        modelButton.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            activity.getString(R.string.chat_reasoning_chip_cd, "Medium"))).performClick()
        rule.onNodeWithText("High").assertIsDisplayed().performClick()
        rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(5000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        rule.runOnIdle {
            assertEquals("high", selectedLevel)
            chatState = chatState.copy(
                messages = listOf(
                    message(Role.USER, textPart("Hi")),
                    message(Role.ASSISTANT, textPart("Hello!")),
                ),
            )
        }
        // Normal usage belongs to the overview. Its card still opens manual compaction.
        val summary = requireNotNull(formatContextSummary(18_000L, 128_000L))
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_context_usage_cd, summary)).assertDoesNotExist()
        rule.onNodeWithContentDescription(activity.getString(R.string.inspector_title)).performClick()
        rule.onNodeWithText(activity.getString(R.string.inspector_overview)).performClick()
        rule.onNodeWithText(summary).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_context_compact_action)).assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, compacted) }
    }

    @Test fun unknownEffectWithoutPendingRecoveryDoesNotLockThinkingCard() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        val binding = callBinding("p", "req", "res", 0, "wire")
        val call = toolCallPart(binding, "Shell", "{}")
        val failedUnknown = InvocationRecord(
            2, 1,
            InvocationInput(BindingValue.copyOf(binding), "chain", "s", "run", "step", 0, "{}", null, false, Risk.READ, modelName = "Shell"),
            null, Status.FAILED, Risk.READ, null, null, emptyList(), null,
            LogicalResult(Status.FAILED, Effect.UNKNOWN, "Command timed out", true),
            emptyList(), null, false, false,
        )
        val state = ChatState(
            loading = false,
            sessionId = "s",
            messages = listOf(
                message(Role.ASSISTANT, reasoningPart("Trying command", null), call),
            ),
            records = mapOf(binding.callId to failedUnknown),
        )
        view.setContent {
            ThetaTheme {
                ChatCompactThinkingCard(
                    listOf(0),
                    ChatUiSnapshot(
                        state, ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(), "",
                        ChatDraftSnapshot("", emptyList(), null), 0,
                    ),
                    actions(),
                )
            }
        }
        // Should show issue count, NOT permanently locked "Needs attention".
        rule.onNodeWithText(activity.getString(R.string.timeline_action, 1)).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.timeline_issues, 1, 1)).assertIsDisplayed()
    }

    @Test fun pendingStepBannerAppearsDirectlyInComposerWithContinueAndStop() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        var continued = 0
        var stopped = 0
        val snapshot = ChatUiSnapshot(
            chat = ChatState(loading = false, sessionId = "s", pending = true, active = false),
            models = ModelSelectionState(),
            approval = ChatApprovalSettings(),
            persona = ChatPersonaState(),
            stream = "",
            draft = ChatDraftSnapshot("", emptyList(), null),
            enabledPlugins = 0,
        )
        view.setContent {
            ThetaTheme {
                ChatComposerSurface(
                    compact = false,
                    snapshot = snapshot,
                    actions = actions().copy(continueSavedStep = { continued++ }, stop = { stopped++ }),
                )
            }
        }
        rule.onNodeWithText(activity.getString(R.string.chat_pending_step_banner)).assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.chat_finish_saved)).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_pending_step_stop)).assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(1, continued)
            assertEquals(1, stopped)
        }
    }

    @Test fun helperFunctionsForParameterRecoveryQueueMergeAndContextWindowWork() {
        val base = chatRequest("m") {
            temperature = 0.7
            topP = 0.9
            parallelToolCalls = true
            stopSequences = listOf("END")
            extraBody = buildJsonObject { put("custom_flag", true) }
        }
        assertNull(removeRejectedRequestParam(base, "temperature")!!.temperature)
        assertNull(removeRejectedRequestParam(base, "top_p")!!.topP)
        assertNull(removeRejectedRequestParam(base, "parallel_tool_calls")!!.parallelToolCalls)
        assertTrue(removeRejectedRequestParam(base, "stop")!!.stopSequences.isEmpty())
        assertFalse("custom_flag" in removeRejectedRequestParam(base, "custom_flag")!!.extraBody)
        assertNull(removeRejectedRequestParam(base, "absent_param"))

        assertEquals("queued", mergeRecalledQueueText("queued", ""))
        assertEquals("queued", mergeRecalledQueueText("queued", "queued"))
        assertEquals("queued\nnew draft", mergeRecalledQueueText("queued", "new draft"))

        val connection = ConnectionRecord(
            ProviderConnection("p", "P", "https://example.invalid"),
            listOf(EnabledModel("m", contextWindow = 200_000)),
            "sk-test-key",
        )
        assertEquals(200_000L, connection.snapshot(connection.models.single()).contextWindowTokens)
    }

    @Test fun memoryBudgetAt1MWindowCeilingUnlocksRecoveryWithDiagnosticsAndEscapeActions() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        val identity = RunIdentity("chain", "s", "run")
        val checkpoint = CheckpointInfo(
            id = "cp-mem",
            previousRunId = "run",
            nextIdentity = null,
            steps = 4,
            retries = 4,
            reason = "Request memory budget exceeded; checkpoint required",
            canContinue = false,
            pauseClass = "BUDGET",
            kind = "PAUSED",
        )
        val token = ChatRecoveryToken(identity, 1, checkpoint, null, ChatTaskContext("chain", "goal", 0, 1_000_000L, 1_000_000L))
        val rejection = RequestMemoryRejection(
            kind = RequestMemoryRejection.Kind.IMAGES,
            messageCount = 8,
            maxMessages = 4096,
            imageCount = 5,
            imageRawBytes = 5L * 1024 * 1024,
            imagePeakBytes = 85L * 1024 * 1024,
            maxImagePeakBytes = 64L * 1024 * 1024,
            totalChars = 4096L,
            replayChars = 0L,
            toolResultChars = 0L,
            maxChars = 2L * 1024 * 1024,
        )
        val state = ChatState(
            loading = false,
            sessionId = "s",
            messages = listOf(message(Role.USER, textPart("a")), message(Role.ASSISTANT, textPart("b"))),
            checkpoint = checkpoint,
            contextWindowTokens = 1_000_000L,
            summaryWindowTokens = 1_000_000L,
            recovery = token,
            result = RunResult(RunState.PAUSED, "Request memory budget exceeded; checkpoint required; checkpoint cp-mem", 4, 4),
            failureDetail = ChatFailureDetail.fromMemoryRejection(rejection),
        )
        assertEquals(setOf(ChatRecoveryAction.CONTINUE), recoveryActions(state))
        var retried = 0
        var compacted = 0
        var startedNew = 0
        view.setContent {
            ThetaTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatRecoveryCard(
                        state = state,
                        onCompact = { compacted++ },
                        onNewSession = { startedNew++ },
                    ) { _, action, _, _ ->
                        if (action == ChatRecoveryAction.CONTINUE) retried++
                    }
                }
            }
        }
        rule.onNodeWithText(activity.getString(R.string.chat_err_memory_budget)).assertIsDisplayed()
        rule.onNodeWithText("MEMORY_BUDGET").assertIsDisplayed()
        rule.onNodeWithText(rejection.summary()).assertIsDisplayed()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.chat_retry)).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_err_compact_now)).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_err_new_chat)).assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(1, retried)
            assertEquals(1, compacted)
            assertEquals(1, startedNew)
        }
    }

    @Test fun tokenBudgetAt1MWindowCeilingHidesDeadlockedButtonsAndOffersCompactAndNewChat() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        val identity = RunIdentity("chain", "s", "run")
        val checkpoint = CheckpointInfo(
            id = "cp-tok",
            previousRunId = "run",
            nextIdentity = null,
            steps = 5,
            retries = 1,
            reason = "Model error: CONTEXT_TOO_LONG",
            canContinue = false,
            pauseClass = "BUDGET",
            kind = "PAUSED",
        )
        val token = ChatRecoveryToken(identity, 1, checkpoint, null, ChatTaskContext("chain", "goal", 0, 1_000_000L, 1_000_000L))
        val state = ChatState(
            loading = false,
            sessionId = "s",
            messages = listOf(message(Role.USER, textPart("a")), message(Role.ASSISTANT, textPart("b"))),
            checkpoint = checkpoint,
            contextWindowTokens = 1_000_000L,
            summaryWindowTokens = 1_000_000L,
            recovery = token,
            result = RunResult(RunState.PAUSED, "Model error: CONTEXT_TOO_LONG", 5, 1),
        )
        var compacted = 0
        var startedNew = 0
        view.setContent {
            ThetaTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatRecoveryCard(
                        state = state,
                        onCompact = { compacted++ },
                        onNewSession = { startedNew++ },
                    ) { _, _, _, _ -> }
                }
            }
        }
        rule.onNodeWithText(activity.getString(R.string.chat_err_window_ceiling_hint)).assertIsDisplayed()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.checkpoint_readmit)).assertDoesNotExist()
        rule.onNodeWithText(activity.getString(R.string.chat_err_compact_now)).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_err_new_chat)).assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(1, compacted)
            assertEquals(1, startedNew)
        }
    }

    @Test fun timelineHelpersExtractArgPreviewsAndCompactOutcomes() {
        assertEquals("ls -la /tmp", toolTimelineArgPreview("host/terminal_exec", """{"command":"ls -la /tmp\necho done"}"""))
        assertEquals("src/Main.kt", toolTimelineArgPreview("host/fs_read", """{"path":"src/Main.kt"}"""))
        assertEquals("kotlin compose", toolTimelineArgPreview("host/web_search", """{"query":"kotlin compose"}"""))
        assertNull(toolTimelineArgPreview("host/fs_read", "{}"))
        assertNull(toolTimelineArgPreview(null, """{"page":0}"""))

        val binding = callBinding("p", "req", "res", 0, "wire")
        fun doneRecord(text: String, status: Status = Status.SUCCEEDED, effect: Effect = Effect.NONE) = InvocationRecord(
            2, 1,
            InvocationInput(BindingValue.copyOf(binding), "chain", "s", "run", "step", 0, "{}", null, false, Risk.READ, modelName = "Shell"),
            null, status, Risk.READ, null, null, emptyList(), null,
            LogicalResult(status, effect, text, status != Status.SUCCEEDED),
            emptyList(), null, false, false,
        )
        assertNull(toolTimelineOutcomeLine(doneRecord("ok")))
        assertNull(toolTimelineOutcomeLine(doneRecord("完成")))
        assertNull(toolTimelineOutcomeLine(doneRecord(IMAGE_COMPLETE)))
        assertEquals("2 files changed", toolTimelineOutcomeLine(doneRecord("Running...\n2 files changed")))
        assertEquals("Permission denied", toolTimelineOutcomeLine(doneRecord("error: Permission denied", Status.FAILED)))
    }

    @Test fun contextUsageRingAppearsOnlyAtWarningThresholdOrDuringCompaction() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        var chatState by mutableStateOf(
            ChatState(
                loading = false,
                sessionId = "s",
                messages = listOf(
                    message(Role.USER, textPart("Hi")),
                    message(Role.ASSISTANT, textPart("Hello")),
                ),
            ),
        )
        view.setContent {
            ThetaTheme {
                DefaultChatSurface(
                    ChatUiSnapshot(
                        chat = chatState,
                        models = ModelSelectionState(),
                        approval = ChatApprovalSettings(),
                        persona = ChatPersonaState(busy = false),
                        stream = "",
                        draft = ChatDraftSnapshot("", emptyList(), null),
                        enabledPlugins = 0,
                    ),
                    actions(),
                )
            }
        }
        val cdPrefix = activity.getString(R.string.chat_context_usage_cd, "").trim()
        rule.onAllNodesWithContentDescription(cdPrefix, substring = true).assertCountEquals(0)
        rule.runOnIdle {
            chatState = chatState.copy(
                contextWindowTokens = 128_000L,
                usageStats = ChatUsageStats(lastInputTokens = 4_000L, lastOutputTokens = 500L),
            )
        }
        rule.onAllNodesWithContentDescription(cdPrefix, substring = true).assertCountEquals(0)
        rule.runOnIdle { chatState = chatState.copy(compacting = true) }
        rule.onAllNodesWithContentDescription(cdPrefix, substring = true).assertCountEquals(1)
        rule.runOnIdle {
            chatState = chatState.copy(compacting = false, usageStats = ChatUsageStats(lastInputTokens = 96_000L))
        }
        val summary = requireNotNull(formatContextSummary(96_000L, 128_000L))
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_context_usage_cd, summary)).assertIsDisplayed()
    }

    @Test fun recoveryCardOffersOneTapSaveForDetectedContextLimit() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        val identity = RunIdentity("chain", "s", "run")
        val token = ChatRecoveryToken(identity, 1, null, null, ChatTaskContext("chain", "goal", 0, null, null))
        val state = ChatState(
            loading = false,
            sessionId = "s",
            messages = listOf(message(Role.USER, textPart("a")), message(Role.ASSISTANT, textPart("b"))),
            recovery = token,
            result = RunResult(RunState.FAILED, "Model error: CONTEXT_TOO_LONG", 1, 0),
            failureDetail = ChatFailureDetail(
                code = ModelErrorCode.CONTEXT_TOO_LONG,
                detail = "This model's maximum context length is 131072 tokens.",
            ),
        )
        var applied: Int? = null
        view.setContent {
            ThetaTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatRecoveryCard(
                        state = state,
                        configuredContextWindow = null,
                        onApplyContextWindow = { applied = it },
                    ) { _, _, _, _ -> }
                }
            }
        }
        rule.onNodeWithText(activity.getString(R.string.chat_err_apply_window, "131K")).assertIsDisplayed().performClick()
        rule.onNodeWithText(activity.getString(R.string.chat_err_window_applied, "131K")).assertIsDisplayed()
        rule.runOnIdle { assertEquals(131_072, applied) }
    }

    @Test @Config(qualifiers = "zh-w400dp-h900dp-mdpi")
    fun chineseReasoningEffortAndTerminalModeLabelsAreLocalized() = withActivity(UiStyle.MATERIAL3) { activity, view ->
        var selectedLevel: String? = null
        var shellLabel = ""
        view.setContent {
            ThetaTheme {
                val strings = io.github.bytejuno.thetacore.uiStrings()
                shellLabel = strings.terminalModeLabel(TerminalMode.SHELL)
                Column {
                    ModelEffortOptions("medium",
                        listOf(null, "none", "off", "low", "medium", "high", "xhigh"),
                        enabled = true, select = { selectedLevel = it })
                    ChatReasoningNotice(
                        io.github.bytejuno.thetacore.agent.provider.openai.ReasoningLevelAdjustment("none", null),
                    )
                    ChatReasoningNotice(
                        io.github.bytejuno.thetacore.agent.provider.openai.ReasoningLevelAdjustment("XHIGH", "high"),
                    )
                }
            }
        }
        rule.waitForIdle()
        assertEquals("本机 Shell", shellLabel)
        assertEquals(R.string.subagents_high, reasoningResource("High"))
        assertEquals(R.string.subagents_none, reasoningResource("OFF"))
        rule.onNodeWithText("思考强度").assertIsDisplayed()
        rule.onNodeWithText("中").assertIsDisplayed()
        rule.onNodeWithText("默认").assertIsDisplayed()
        rule.onNodeWithText("Medium", substring = true).assertDoesNotExist()
        rule.onNodeWithText("此模型不支持“关闭”思考档位，本次运行使用“模型默认”。").assertIsDisplayed()
        rule.onNodeWithText("此模型不支持“极高”思考档位，本次运行使用“高”。").assertIsDisplayed()
        rule.onNodeWithText("低").assertIsDisplayed()
        rule.onNodeWithText("高").assertIsDisplayed()
        rule.onAllNodesWithText("关闭").assertCountEquals(2)
        rule.onNodeWithText("超高").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals("xhigh", selectedLevel) }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dropdownKeepsItsDirectionalGlyphInBothStyles() = withActivity { _, view ->
        val arrow = R.drawable.ic_chat_chevron_down
        view.setContent {
            Row {
                Icon(painterResource(arrow), "reference")
                val tokens = LocalThetaThemeTokens.current
                for (style in UiStyle.entries) {
                    CompositionLocalProvider(LocalThetaThemeTokens provides tokens.copy(uiStyle = style)) {
                        Icon(thetaIconPainter(arrow), style.name)
                    }
                }
            }
        }
        fun rendered(label: String) = rule.onNodeWithContentDescription(label)
            .assertIsDisplayed().captureToImage().asAndroidBitmap()
        val reference = rendered("reference")
        for (style in UiStyle.entries) assertTrue(style.name, reference.sameAs(rendered(style.name)))
    }

    private fun menuSnapshot(): ChatUiSnapshot {
        val models = listOf(EnabledModel("plain", reasoningLevels = emptyList()),
            EnabledModel("o3-mini", reasoningLevels = listOf("none", "low", "high"),
                parameters = OpenAiParameters(reasoningLevel = "low")))
        val catalog = ProviderCatalog(listOf(ConfiguredProvider(
            ProviderConnection("p", "OpenAI", "https://example.invalid", protocol = "openai-responses"), models)),
            ModelBindings(ModelRef("p", "plain")))
        return ChatUiSnapshot(ChatState(loading = false, sessionId = "s"), ModelSelectionState(catalog),
            ChatApprovalSettings(), ChatPersonaState(busy = false), "", ChatDraftSnapshot("Draft", emptyList(), null), 0)
    }

    private fun captureMenu(name: String, dialog: Boolean = false) {
        val dir = System.getenv("THETA_UI_EVIDENCE") ?: return
        val node = if (dialog) rule.modalCaptureTarget() else rule.onRoot()
        java.io.File(dir, "$name.png").apply { parentFile.mkdirs() }.outputStream().use {
            check(node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w360dp-h800dp-mdpi")
    fun sameSheetSwitchesModelAndEffortAndKeepsTheDraft() = withActivity { activity, view ->
        var current by mutableStateOf(menuSnapshot())
        val selections = mutableListOf<String?>()
        val callbacks = actions().copy(
            selectModel = { ref ->
                val catalog = current.models.catalog
                current = current.copy(models = ModelSelectionState(catalog.copy(bindings = ModelBindings(ref))))
            },
            selectReasoningLevel = { level ->
                selections.add(level)
                val catalog = current.models.catalog
                current = current.copy(models = ModelSelectionState(
                    QuickModelChoice(effort = level).catalog(catalog)))
            })
        view.setContent { ThetaTheme { DefaultChatSurface(current, callbacks) } }
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_composer_model, "plain"))
            .assertIsDisplayed().performClick()
        rule.onNodeWithText("思考强度").assertDoesNotExist()
        rule.onNodeWithText("o3-mini").assertIsDisplayed().performClick()
        rule.onNodeWithText("思考强度").assertIsDisplayed()
        rule.onNode(hasText("o3-mini") and hasAnyAncestor(isDialog())).assertIsSelected()
        rule.onNodeWithText("低").assertIsSelected()
        rule.onNodeWithText("关闭").performClick()
        rule.onNodeWithText("默认").performClick()
        rule.onNodeWithText("高").performClick()
        rule.onNodeWithText("高").assertIsSelected()
        rule.runOnIdle { assertEquals(listOf("none", null, "high"), selections) }
        captureMenu("model-sheet-zh", dialog = true)
        rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(5000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        val button = rule.onNodeWithContentDescription(activity.getString(R.string.chat_composer_model, "o3-mini"))
        button.assertIsDisplayed().assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            activity.getString(R.string.chat_reasoning_chip_cd, "高")))
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_reasoning_chip_cd, "高")).assertDoesNotExist()
        rule.onNodeWithText("Draft").assertIsDisplayed()
        captureMenu("model-button-zh")
        button.performClick()
        rule.onNodeWithText("plain").performClick()
        rule.waitUntil(5000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_composer_model, "plain")).assertIsDisplayed()
        rule.onNodeWithText("思考强度").assertDoesNotExist()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w360dp-h800dp-mdpi")
    fun quickEntryFollowsEffectiveModelAndKeepsFailedSaveVisible() = withActivity(UiStyle.HYPER) { activity, view ->
        val base = menuSnapshot()
        val catalog = base.models.catalog.copy(bindings = ModelBindings(ModelRef("p", "o3-mini")))
        var current by mutableStateOf(base.copy(models = ModelSelectionState(catalog), quickChoice = QuickModelChoice()))
        val attempts = mutableListOf<String?>()
        val callbacks = actions().copy(followChatModel = {}, selectReasoningLevel = { level ->
            attempts.add(level)
            current = current.copy(models = ModelSelectionState(catalog, saving = true))
        })
        view.setContent { ThetaTheme {
            QuickEntrySurface(current, callbacks, QuickEntryControls({}, {}, {}, false))
        } }
        val button = rule.onNodeWithContentDescription(activity.getString(R.string.quick_model_title))
        button.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            activity.getString(R.string.chat_reasoning_chip_cd, "低")))
        captureMenu("model-quick-zh")
        button.performClick()
        rule.onNodeWithText("思考强度").assertIsDisplayed()
        rule.onNodeWithText(activity.getString(R.string.subagents_follow)).assertIsDisplayed()
        rule.onNodeWithText("高").assertIsEnabled().performClick()
        rule.onNodeWithText("低").assertIsNotEnabled()
        rule.runOnIdle {
            assertEquals(listOf("high"), attempts)
            current = current.copy(models = ModelSelectionState(catalog, error = R.string.providers_switch_failed))
        }
        rule.onNodeWithText(activity.getString(R.string.providers_switch_failed)).assertIsDisplayed()
        rule.onNodeWithText("高").assertIsEnabled()
        captureMenu("model-quick-error-zh", dialog = true)
    }
}
