package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ComposerDocument
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.plugin.DataSkill
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.ui.theme.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposerCommandsTest {
    // Queue reference IO completions on the test UI dispatcher before querying the dialog.
    @get:Rule val rule = createEmptyComposeRule()
    private val goal = ChatGoal("整理明天的会议资料", "列出待办和负责人", plan = listOf(GoalItem("核对时间", done = true), GoalItem("列出待办")))
    private var chat by mutableStateOf(ChatState(sessionId = "current", loading = false))
    private var draft by mutableStateOf("")
    private var prediction by mutableStateOf<PredictionOffer?>(null)
    private var documents = emptyList<ComposerDocument>()
    private var launches = 0
    private var pauses = 0
    private var settings = 0
    private var stops = 0
    private var browser = 0
    private var compactions = 0
    private var live = true
    private var references: ReferenceLookup? = null
    private var attached: String? = null
    private var skill = DataSkill("local/research", "research", "Read")
    private val catalog = ProviderCatalog(listOf(ConfiguredProvider(
        ProviderConnection("local", "Local", "https://example.invalid"), listOf(EnabledModel("Atlas")))),
        ModelBindings(ModelRef("local", "Atlas")))
    private val shadow = object : SlashCommand {
        override val id = "unrelated"
        override val name = "goal"
        override val description = "should never be called"
        override suspend fun execute(args: String, ctx: SlashCommandContext) = SlashCommandResult.Handled
    }
    private var commands = listOf<SlashCommand>(shadow)
    private val aliasShadow = object : SlashCommand by shadow {
        override val name = "目標"
    }
    private fun ui(style: UiStyle = UiStyle.MATERIAL3, scale: Float = 1f, body: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking { themePreferenceStore(activity).setUiStyle(style) }
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, { draft = it }, {}, {}, {},
                { fail("Unexpected model request") }, { stops++ }, {}, { settings++ }, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null },
                referenceSource = references,
                addReference = { selection, document ->
                    selection.removeFrom(draft)?.also { remaining ->
                        draft = remaining
                        attached = document.text
                    }
                },
                queue = { fail("unexpected queue") }, saveGoal = { chat = chat.copy(chatGoal = it) },
                runGoal = { launches++ }, pauseGoalRun = { pauses++ }, resumeGoalRun = { launches++ },
                saveCommandGoal = { saved, run, consumedDraft ->
                    chat = chat.copy(chatGoal = saved)
                    if (draft == consumedDraft) draft = ""
                    if (run) launches++
                },
                compactContext = { compactions++ }, openSkills = {}, openBrowser = { browser++ }, openTerminal = {}, commandCurrent = { live && it == draft },
                runSlashCommand = { _, _ -> fail("builtin leaked to plugin") },
                acceptPrediction = { offer ->
                    if (live && draft.isEmpty() && offer.session == chat.sessionId) {
                        draft = offer.text
                        true
                    } else false
                })
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = style == UiStyle.HYPER) {
                        val snapshot = ChatUiSnapshot(chat, ModelSelectionState(catalog), ChatApprovalSettings(),
                            ChatPersonaState(busy = false, skills = listOf(skill)), "", ChatDraftSnapshot(draft, emptyList(), null, documents),
                            1, slashCommands = commands, prediction = prediction)
                        DefaultChatSurface(snapshot, actions)
                    }
                }
            } })
            body(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun capture(name: String) {
        val folder = System.getenv("THETA_UI_EVIDENCE") ?: return
        val file = File(folder, "goal-$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { check(rule.onRoot().captureToImage().asAndroidBitmap()
            .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun leadingCommandsOnlyAndFullWidthArgumentsPreserved() {
        for (text in listOf("https://example.com/goal", "//goal", "/tmp/file", "text /goal", "/ a", "／／x", "abc"))
            assertNull(text, parseComposerCommand(text))
        assertEquals(CommandInput("GOAL", "第一行\n第二行", true), parseComposerCommand("  ／GOAL  第一行\n第二行"))
        assertEquals(ComposerCommand.GOAL, parseComposerCommand("/GoAl")?.name)
        assertNull(parseComposerCommand("/goals")?.name)
    }

    @Test fun chineseAliasesAcceptBothSlashesWithoutClaimingPathsOrProse() {
        val aliases = mapOf(
            ComposerCommand.GOAL to listOf("目标", "目標"), ComposerCommand.NEW to listOf("新建", "新对话", "新對話"),
            ComposerCommand.MODEL to listOf("模型"), ComposerCommand.STATUS to listOf("状态", "狀態"),
            ComposerCommand.COMPACT to listOf("压缩", "壓縮"), ComposerCommand.STOP to listOf("停止"),
            ComposerCommand.SKILLS to listOf("技能"), ComposerCommand.TERMINAL to listOf("终端", "終端"),
            ComposerCommand.BROWSER to listOf("浏览器", "瀏覽器"), ComposerCommand.MEMORY to listOf("记忆", "記憶"),
            ComposerCommand.EXPORT to listOf("导出", "匯出", "導出"), ComposerCommand.SETTINGS to listOf("设置", "設定", "設置"),
        )
        aliases.forEach { (name, forms) ->
            for (alias in forms) for (slash in "/／") {
                assertEquals(alias, name, parseComposerCommand("  $slash$alias  ")?.name)
                assertNull(parseComposerCommand("$slash$alias/项目"))
                assertNull(parseComposerCommand("$slash$alias" + "示例")?.name)
            }
        }
        assertNull(parseComposerCommand("请看 /终端"))
        assertNull(parseComposerCommand("https://example.test/停止"))
        assertNull(parseComposerCommand("／瀏覽")?.name)
    }

    @Test fun chineseLocalCommandsUseExistingActionsAndKeepTheConfirmationStep() {
        chat = chat.copy(messages = listOf(
            message(Role.USER, textPart("Q")), message(Role.ASSISTANT, textPart("A"))))
        draft = "／瀏覽"
        ui { activity ->
            val send = rule.onNodeWithContentDescription(activity.getString(R.string.chat_send))
            rule.onNodeWithText("/browser").assertIsDisplayed()
            send.assertIsNotEnabled()
            rule.runOnIdle { draft = "／瀏覽器" }
            send.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(1, browser); assertEquals("", draft); draft = "/压缩" }
            send.performClick()
            rule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            rule.runOnIdle { assertEquals(0, compactions); assertEquals("/压缩", draft); draft = "/停止" }
            send.assertIsNotEnabled()
            rule.runOnIdle { assertEquals(0, stops); draft = "/浏览器 不应发送" }
            send.assertIsNotEnabled()
            rule.runOnIdle {
                assertEquals(1, browser)
                chat = chat.copy(active = true, executionId = "ongoing")
                draft = "／停止"
            }
            send.assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(1, stops); assertEquals("", draft) }
        }
    }

    @Test fun chineseGoalOpensTheEditorWithoutDispatchingAnOverlappingPluginOrSkill() {
        commands = listOf(shadow, aliasShadow)
        skill = DataSkill("local/alias", "目標", "Must not shadow a built-in")
        draft = "／目標"
        ui { activity ->
            rule.onNodeWithText("/goal").assertIsDisplayed()
            rule.onNodeWithText("local/alias").assertDoesNotExist()
            rule.onNodeWithText(aliasShadow.description).assertDoesNotExist()
            rule.runOnIdle { draft = "／目標 复核交付" }
            rule.onNodeWithText("/goal").assertIsDisplayed()
            capture("zh-alias")
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).performClick()
            rule.onNode(hasText("复核交付") and hasSetTextAction()).assertExists()
            rule.runOnIdle { assertEquals(0, launches); assertNull(chat.chatGoal); assertEquals("／目標 复核交付", draft) }
        }
    }

    private fun openCommands(activity: ComponentActivity) {
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_shell_commands)).assertDoesNotExist()
        rule.onNodeWithContentDescription(activity.getString(R.string.chat_add_attachment)).performClick()
        rule.onNode(hasText(activity.getString(R.string.chat_shell_commands)) and hasClickAction()).performScrollTo().performClick()
    }

    private fun hideCommands(activity: ComponentActivity) {
        rule.onNodeWithContentDescription(activity.getString(R.string.composer_hide_commands)).performClick()
        rule.onNodeWithText("/goal").assertDoesNotExist()
    }

    @Test fun slashGoalPrefillsAndStartsOnlyAfterExplicitConfirmation() = ui { activity ->
        fun button(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
        fun label(id: Int) = rule.onNodeWithText(activity.getString(id))
        rule.onNode(hasSetTextAction()).performTextInput("/")
        rule.onNodeWithText("/goal").assertIsDisplayed()
        capture("commands")
        rule.onNode(hasSetTextAction()).performTextReplacement("／goal 核对交付")
        button(R.string.chat_send).assertIsEnabled().performClick()
        rule.onNode(isDialog()).assertIsDisplayed()
        rule.onNode(hasText("核对交付") and hasSetTextAction()).assertExists()
        label(R.string.goal_save).assertIsNotEnabled()
        val fields = rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        fields[1].performScrollTo().performTextInput("检查结果")
        label(R.string.command_goal_start).assertIsEnabled().performClick()
        assertEquals(0, launches)
        assertNull(chat.chatGoal)
        label(R.string.goal_run_confirm).performClick()
        rule.runOnIdle {
            assertEquals(1, launches)
            assertEquals(ChatGoal("核对交付", "检查结果"), chat.chatGoal)
            assertEquals("", draft)
        }
    }

    @Test fun openingCommandsDoesNotInsertASlashAndKeyboardCanPickOrDismiss() = ui { activity ->
        val editor = rule.onNode(hasSetTextAction())
        openCommands(activity)
        rule.onNodeWithText("/goal").assertIsDisplayed()
        rule.runOnIdle { assertEquals("", draft) }
        hideCommands(activity)
        editor.performTextInput("/go")
        rule.runOnIdle { assertEquals("/go", draft) }
        rule.onNodeWithText("/goal").assertIsDisplayed()
        editor.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Escape) }
        rule.onNodeWithText("/goal").assertDoesNotExist()
        editor.performTextReplacement("/goal")
        editor.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        rule.onNodeWithText(activity.getString(R.string.goal_new)).assertIsDisplayed()
        rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
        rule.runOnIdle { assertEquals("/goal", draft); assertNull(chat.chatGoal) }
    }

    @Test fun escapeAllowsReopeningMenuForUnchangedDraft() = ui { activity ->
        val editor = rule.onNode(hasSetTextAction())
        editor.performTextInput("会议材料")
        editor.performTextInputSelection(androidx.compose.ui.text.TextRange(2))
        openCommands(activity)
        rule.onNodeWithText("/goal").assertIsDisplayed()
        editor.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Escape) }
        rule.onNodeWithText("/goal").assertDoesNotExist()
        openCommands(activity)
        rule.onNodeWithText("/goal").assertIsDisplayed()
        hideCommands(activity)
        editor.performTextInput("补充")
        rule.runOnIdle { assertEquals("会议补充材料", draft) }
    }

    @Test fun referencePickerFollowsCaretAndKeepsTheSuffixAndInsertionPoint() {
        references = object : ReferenceLookup {
            override val kinds = listOf(ReferenceKind.FILE)
            override suspend fun search(kind: ReferenceKind, query: String, folder: String) =
                listOf(ReferenceChoice("$query.md") { "要引用的内容" })
        }
        ui { activity ->
            val editor = rule.onNode(hasSetTextAction())
            val text = "请看，＠报告。还有 @计划。"
            fun caret(start: Int, end: Int = start) = editor.performTextInputSelection(androidx.compose.ui.text.TextRange(start, end))
            fun waitFor(label: String) {
                rule.waitUntil(6_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText(label).assertIsDisplayed()
            }
            editor.performTextInput(text)
            caret(4, 6)
            rule.onNodeWithText("文件").assertDoesNotExist()
            caret(text.lastIndex)
            waitFor("计划.md")
            editor.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Escape) }
            rule.onNodeWithText("计划.md").assertDoesNotExist()
            caret(6)
            waitFor("报告.md")
            openCommands(activity)
            rule.onNodeWithText("/goal").assertIsDisplayed()
            rule.onNodeWithText("报告.md").assertDoesNotExist()
            hideCommands(activity)
            waitFor("报告.md")
            capture("reference-cursor")
            rule.onNodeWithText("报告.md").performClick()
            waitFor("要引用的内容")
            rule.onNodeWithText("引用摘录").performClick()
            rule.runOnIdle {
                assertEquals("要引用的内容", attached)
                assertEquals("请看，。还有 @计划。", draft)
            }
            editor.performTextInput("这份材料")
            rule.runOnIdle { assertEquals("请看，这份材料。还有 @计划。", draft) }
        }
    }

    @Test fun manualCommandsIgnoreSlashPathsAndKeepAttachmentsAndCaret() {
        documents = listOf(ComposerDocument("doc", "notes.txt", "text/plain", 4, "body"))
        ui { activity ->
            val editor = rule.onNode(hasSetTextAction())
            editor.performTextInput("/tmp")
            editor.performTextInputSelection(androidx.compose.ui.text.TextRange(1))
            openCommands(activity)
            rule.onNodeWithText("/goal").assertIsDisplayed()
            capture("manual-path")
            hideCommands(activity)
            editor.performTextInput("var/")
            rule.runOnIdle { assertEquals("/var/tmp", draft) }
            rule.onNodeWithText("notes.txt", substring = true).assertExists()
        }
    }

    @Test fun manualGoalDoesNotTakeArgumentsFromAnUnrelatedSlashDraft() {
        draft = "／custom 保留这段文字"
        ui { activity ->
            openCommands(activity)
            rule.onNodeWithText("/goal").performClick()
            val fields = rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
            fields[0].performScrollTo().performTextInput("核对资料")
            fields[1].performScrollTo().performTextInput("列出来源")
            rule.onNodeWithText(activity.getString(R.string.goal_save)).performClick()
            rule.runOnIdle {
                assertEquals("核对资料", chat.chatGoal?.objective)
                assertEquals("／custom 保留这段文字", draft)
                assertEquals(0, launches)
            }
        }
    }

    @Test fun manualCompactionLeavesTypedGoalAlone() {
        chat = chat.copy(messages = listOf(
            message(Role.USER, textPart("Question")), message(Role.ASSISTANT, textPart("Answer"))))
        draft = "/goal 之后再处理"
        ui { activity ->
            openCommands(activity)
            rule.onNodeWithText("/compact").performClick()
            rule.onNode(hasText(activity.getString(R.string.chat_context_compact_action)) and hasClickAction()).performClick()
            rule.runOnIdle {
                assertEquals(1, compactions)
                assertEquals("/goal 之后再处理", draft)
                assertNull(chat.chatGoal)
            }
            rule.onNodeWithText("/goal").assertDoesNotExist()
        }
    }

    @Test fun manualMenuKeepsChineseDraftAndItsMidSentenceSelection() = ui { activity ->
        val editor = rule.onNode(hasSetTextAction())
        editor.performTextInput("会议材料")
        editor.performTextInputSelection(androidx.compose.ui.text.TextRange(2))
        openCommands(activity)
        rule.onNodeWithText("/goal").assertIsDisplayed()
        hideCommands(activity)
        editor.performTextInput("补充")
        rule.runOnIdle { assertEquals("会议补充材料", draft) }
        openCommands(activity)
        rule.onNodeWithText("/goal").performClick()
        val fields = rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        fields[0].performScrollTo().performTextInput("整理材料")
        fields[1].performScrollTo().performTextInput("列出待办")
        rule.onNodeWithText(activity.getString(R.string.goal_save)).performClick()
        rule.runOnIdle {
            assertEquals("会议补充材料", draft)
            assertEquals("整理材料", chat.chatGoal?.objective)
            assertEquals(0, launches)
        }
    }

    @Test fun oversizedGoalEditsStayVisibleAndBlockSavingOrStartingStaleValues() {
        draft = "/goal 原标题"
        ui { activity ->
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).performClick()
            val fields = rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
            val save = rule.onNodeWithText(activity.getString(R.string.goal_save))
            val start = rule.onNodeWithText(activity.getString(R.string.command_goal_start))
            fields[1].performScrollTo().performTextInput("验收")
            val corrected = listOf("新标题", "新验收", "[x] 新清单", "已核对", "验收结果")
            for ((index, replacement) in corrected.withIndex()) {
                val oversized = "字".repeat(if (index == 2) 3401 else 1025)
                fields[index].performScrollTo().performTextReplacement(oversized)
                save.assertIsNotEnabled()
                start.assertIsNotEnabled()
                fields[index].assertTextContains(oversized)
                fields[index].performTextReplacement(replacement)
                save.assertIsEnabled()
                start.assertIsEnabled()
            }
            rule.runOnIdle { assertNull(chat.chatGoal); assertEquals(0, launches) }
            save.performClick()
            rule.runOnIdle {
                assertEquals(ChatGoal("新标题", "新验收", "已核对", "验收结果",
                    plan = listOf(GoalItem("新清单", done = true))), chat.chatGoal)
                assertEquals(0, launches)
            }
        }
    }

    @Test fun oversizedReviewEvidenceCannotCompleteOrResumeWithOldEvidence() {
        val pending = goal.copy(phase = GoalPhase.PAUSED, reviewCandidate = "待核验",
            evidence = "旧记录", plan = emptyList())
        chat = chat.copy(chatGoal = pending)
        ui(UiStyle.HYPER) { activity ->
            rule.onNodeWithText(pending.objective).performClick()
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            field.performScrollTo().performTextReplacement("字".repeat(1025))
            val finish = rule.onNodeWithText(activity.getString(R.string.goal_finish))
            val resume = rule.onNodeWithText(activity.getString(R.string.goal_resume))
            finish.assertIsNotEnabled()
            resume.assertIsNotEnabled()
            rule.runOnIdle { assertEquals(pending, chat.chatGoal) }
            field.performTextReplacement("新记录")
            resume.assertIsEnabled()
            finish.performScrollTo().performClick()
            rule.runOnIdle {
                assertEquals(pending.copy(phase = GoalPhase.COMPLETED, reviewCandidate = "", evidence = "新记录"), chat.chatGoal)
            }
        }
    }

    @Test fun compactRequiresConfirmationAndStatusPreservesExistingDraft() {
        chat = chat.copy(messages = listOf(
            message(Role.USER, textPart("Question")), message(Role.ASSISTANT, textPart("Answer"))))
        draft = "keep this"
        ui { activity ->
            openCommands(activity)
            rule.onNodeWithText("/status").performClick()
            rule.onNodeWithText(activity.getString(R.string.chat_context_usage_title)).assertIsDisplayed()
            rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle { assertEquals("keep this", draft); draft = "/compact" }
            rule.onNode(hasText("/compact") and !hasSetTextAction()).performClick()
            rule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            rule.runOnIdle { assertEquals("/compact", draft); assertEquals(0, compactions) }
            rule.onNode(hasText("/compact") and !hasSetTextAction()).performClick()
            rule.onNode(hasText(activity.getString(R.string.chat_context_compact_action)) and hasClickAction()).performClick()
            rule.runOnIdle { assertEquals(1, compactions); assertEquals("", draft) }
        }
    }

    @Test fun predictionSpaceFillsOnlyTheDraftInMaterial() = exercisePrediction(UiStyle.MATERIAL3)
    @Test fun predictionSpaceFillsOnlyTheDraftInMiuix() = exercisePrediction(UiStyle.HYPER)

    private fun exercisePrediction(style: UiStyle) {
        val text = "可以列出需要带的东西吗？"
        prediction = PredictionOffer(text, "current", "run", PredictionPreferences(enabled = true), catalog.quickRoute())
        ui(style) { activity ->
            val editor = rule.onNode(hasSetTextAction())
            rule.onNodeWithText(activity.getString(R.string.prediction_space)).assertIsDisplayed()
            capture("$style-prediction-preview")
            editor.performTextInput(" ")
            rule.runOnIdle { assertEquals(text, draft) }
            rule.onNodeWithText(activity.getString(R.string.prediction_space)).assertDoesNotExist()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).assertIsEnabled()
            editor.performTextClearance()
            rule.onNodeWithText(activity.getString(R.string.prediction_space)).assertIsDisplayed()
            editor.performKeyInput { pressKey(Key.Spacebar) }
            rule.runOnIdle { assertEquals(text, draft) }
            capture("$style-prediction-accepted")
        }
    }

    @Test fun predictionDoesNotReplaceTypedTextOrAStaleDraft() {
        prediction = PredictionOffer("建议内容", "current", "run", PredictionPreferences(enabled = true), catalog.quickRoute())
        ui { activity ->
            val editor = rule.onNode(hasSetTextAction())
            editor.performTextInput("用户自己的文字")
            editor.performTextInput(" ")
            rule.runOnIdle { assertEquals("用户自己的文字 ", draft) }
            rule.onNodeWithText(activity.getString(R.string.prediction_space)).assertDoesNotExist()
            editor.performTextClearance()
            rule.runOnIdle { live = false }
            editor.performTextInput(" ")
            rule.runOnIdle { assertEquals(" ", draft) }
        }
    }

    @Test fun cardPositionsAndActions() = exerciseCard(UiStyle.MATERIAL3, 1f)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun narrowDarkCardPositionsAndActions() = exerciseCard(UiStyle.HYPER, 1.35f)

    private fun exerciseCard(style: UiStyle, scale: Float) {
        draft = "我的补充"
        chat = chat.copy(chatGoal = goal)
        ui(style, scale) { activity ->
            fun button(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
            fun label(id: Int) = rule.onNodeWithText(activity.getString(id))
            val remove = button(R.string.goal_card_delete)
            val pause = button(R.string.goal_pause)
            val edit = button(R.string.goal_card_edit)
            val bounds = listOf(remove, pause, edit).map { it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
            assertTrue(bounds.all { it.width >= 48f && it.height >= 48f })
            assertTrue(bounds.zipWithNext().all { (a, b) -> a.right <= b.left })
            assertTrue(bounds.last().bottom <= rule.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot.top)
            val strip = rule.onNodeWithTag(CHAT_GOAL_STRIP).fetchSemanticsNode().boundsInRoot
            val composer = rule.onNodeWithContentDescription(activity.getString(
                if (style == UiStyle.HYPER) R.string.chat_shell_glass_bottom else R.string.chat_shell_island))
                .fetchSemanticsNode().boundsInRoot
            assertTrue(strip.left > composer.left && strip.right < composer.right)
            assertEquals(strip.bottom, composer.top, 1f)
            capture("$style-active")
            pause.performClick()
            rule.runOnIdle { assertEquals(goal.copy(phase = GoalPhase.PAUSED), chat.chatGoal) }
            capture("$style-paused")
            button(R.string.goal_card_continue).performClick()
            assertEquals(0, launches)
            label(R.string.goal_run_confirm).performClick()
            assertEquals(1, launches)
            edit.performClick()
            rule.onNode(hasText(goal.objective) and hasSetTextAction()).performScrollTo().performTextReplacement("修改标题")
            label(R.string.command_goal_save_paused).performClick()
            rule.runOnIdle {
                assertEquals(goal.copy(objective = "修改标题", phase = GoalPhase.PAUSED), chat.chatGoal)
                assertEquals("我的补充", draft)
            }
            remove.performClick()
            label(R.string.cancel).performClick()
            assertNotNull(chat.chatGoal)
            remove.performClick()
            rule.onNode(hasText(activity.getString(R.string.goal_card_delete)) and hasClickAction()).performClick()
            rule.runOnIdle { assertNull(chat.chatGoal); assertEquals("我的补充", draft) }
            edit.assertDoesNotExist()
        }
    }

    @Test fun goalStaysAboveTheEditorWhileReadingHistory() = scrollHistory(UiStyle.MATERIAL3)
    @Test fun darkGoalStaysAboveTheEditorWhileReadingHistory() = scrollHistory(UiStyle.HYPER)

    private fun scrollHistory(style: UiStyle) {
        val plan = requireNotNull(GoalPlan.parse("准备资料\n  [x] 核对时间\n  列出待办"))
        chat = chat.copy(chatGoal = goal.copy(plan = plan), messages = List(48) { index ->
            message(if (index % 2 == 0) Role.USER else Role.ASSISTANT, textPart("会议记录 $index"))
        })
        ui(style) { activity ->
            val editor = rule.onNode(hasSetTextAction())
            val edit = rule.onNodeWithContentDescription(activity.getString(R.string.goal_card_edit))
            val position = edit.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val progress = activity.getString(R.string.goal_card_progress, 1, 2)
            val history = rule.onNode(hasScrollToIndexAction())
            // Detach from the live tail the same way a reader does before seeking.
            history.performTouchInput { swipeDown(startY = height * 0.25f, endY = height * 0.6f, durationMillis = 600) }
            rule.waitForIdle()
            for (index in listOf(4, 40)) {
                history.performScrollToIndex(index - 2)
                rule.onNodeWithText("会议记录 $index").assertIsDisplayed()
                rule.onNodeWithText(progress).assertIsDisplayed()
                assertEquals(position, edit.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
                assertTrue(position.bottom <= editor.fetchSemanticsNode().boundsInRoot.top)
            }
            capture("$style-history")
        }
    }

    @Test fun replacementAndLateClicksDoNotEraseOldGoalOrDraft() {
        chat = chat.copy(chatGoal = goal)
        draft = "/goal 新目标"
        ui { activity ->
            val submit = rule.onNodeWithContentDescription(activity.getString(R.string.chat_send))
            live = false
            submit.performClick()
            rule.onNode(isDialog()).assertDoesNotExist()
            live = true
            submit.performClick()
            rule.onNodeWithText(activity.getString(R.string.command_goal_replace)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            rule.runOnIdle { assertEquals(goal, chat.chatGoal); assertEquals("/goal 新目标", draft) }
            submit.performClick()
            rule.onNodeWithText(activity.getString(R.string.command_goal_replace_edit)).performClick()
            rule.onNode(hasText("新目标") and hasSetTextAction()).assertExists()
            rule.runOnIdle { chat = chat.copy(sessionId = "another", chatGoal = null); draft = "new draft" }
            rule.onNode(isDialog()).assertDoesNotExist()
            assertEquals(0, launches)
        }
    }

    @Test fun localCommandsDoNotLeakToModelOrInterruptUnrelatedWork() = ui { activity ->
        fun button(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
        val send = button(R.string.chat_send)
        fun input(value: String) = rule.runOnIdle { draft = value }
        input("/goal " + "x".repeat(1025))
        send.assertIsNotEnabled()
        input("/compact")
        send.assertIsNotEnabled()
        input("/browser")
        send.performClick()
        rule.runOnIdle { assertEquals(1, browser); assertEquals("", draft) }
        input("/settings")
        send.performClick()
        rule.runOnIdle { assertEquals(1, settings) }
        input("/res")
        rule.onNodeWithText("/research").assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertTrue(draft.contains("local/research"))
            chat = chat.copy(active = true, executionId = "abc", chatGoal = goal, goalRound = 1)
            draft = "/goal other"
        }
        send.assertIsNotEnabled()
        button(R.string.goal_card_delete).assertIsNotEnabled()
        button(R.string.goal_card_edit).assertIsNotEnabled()
        input("")
        button(R.string.chat_stop).assertDoesNotExist()
        button(R.string.goal_pause).assertIsEnabled().performClick()
        assertEquals(1, pauses)
        assertEquals(0, stops)
        input("/stop")
        send.performClick()
        assertEquals(1, stops)
    }
}
