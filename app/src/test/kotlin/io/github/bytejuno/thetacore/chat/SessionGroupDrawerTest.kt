package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.ExternalSessionItem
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
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionGroupDrawerTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun collapsedFoldersRevealMatchesAndMultiSelectMovesAcrossGroups() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val groups = listOf(SessionGroup("work", "工作", 0, 0), SessionGroup("study", "学习", 1, 1))
            val rows = listOf(SessionPreview("a", "整理本周会议纪要", groupId = "work"),
                SessionPreview("b", "下周项目安排", groupId = "work"), SessionPreview("c", "英语听力练习", groupId = "study"),
                SessionPreview("d", "周末出行计划"))
            var opened: String? = null
            var created: Pair<String, Set<String>>? = null
            val moves = mutableListOf<Pair<Set<String>, String?>>()
            val callbacks = actions().copy(selectSession = { opened = it },
                assignSessionGroup = { ids, dest -> moves.add(ids to dest) }, createGroup = { name, ids -> created = name to ids })
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ChatDrawerTestTheme {
                        DefaultChatSurface(ChatUiSnapshot(ChatState(loading = false, sessions = rows, groups = groups),
                            ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                            ChatDraftSnapshot("", emptyList(), null), 0), callbacks)
                    }
                }
            })
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun row(index: Int) = rule.onNodeWithText(requireNotNull(rows[index].text))
            fun capture(name: String) {
                val root = System.getenv("THETA_UI_EVIDENCE") ?: return
                File(root, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
            rule.onNodeWithText("工作").performClick()
            row(0).assertDoesNotExist()
            row(2).assertIsDisplayed()
            capture("groups-folded")
            text(R.string.chat_search_sessions).performClick()
            rule.onNode(hasSetTextAction() and isFocused()).performTextReplacement("会议")
            row(0).assertIsDisplayed()
            text(R.string.cancel).performClick()
            row(0).assertDoesNotExist()
            rule.onNodeWithText("工作").performClick()
            row(0).performTouchInput { longClick() }
            row(0).assertIsOn()
            row(2).assertIsOff().performClick()
            rule.onNodeWithText(activity.resources.getQuantityString(R.plurals.drawer_selection_count, 2, 2)).assertIsDisplayed()
            capture("groups-batch")
            text(R.string.session_group_move).performClick()
            text(R.string.chat_close).performClick()
            row(0).assertIsOn()
            row(2).assertIsOn()
            text(R.string.session_group_move).performClick()
            rule.onNode(hasText("学习") and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle { assertEquals(setOf("a", "c") to "study", moves.single()); assertNull(opened) }
            rule.onAllNodesWithContentDescription(activity.getString(R.string.session_more))[0].performClick()
            text(R.string.drawer_select_multiple).performClick()
            row(1).performClick()
            text(R.string.session_group_move).performClick()
            text(R.string.session_group_create_move).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("项目")
            text(R.string.session_save).performClick()
            rule.runOnIdle { assertEquals("项目" to setOf("a", "b"), created); assertNull(opened) }
            row(0).performTouchInput { longClick() }
            text(R.string.cancel).performClick()
            row(0).performClick()
            rule.runOnIdle { assertEquals("a", opened); assertEquals(1, moves.size) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun batchActionsVerifySelectionAndReactToLiveTasks() = exerciseBatch(true)

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun batchActionsStayReachableWithLargeText() = exerciseBatch(false)

    private fun exerciseBatch(zh: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val rows = listOf(SessionPreview("a", if (zh) "整理本周会议纪要" else "Weekly notes"),
                SessionPreview("b", if (zh) "下周项目安排" else "Next project"))
            var active by mutableStateOf(emptySet<String>())
            var pinned by mutableStateOf(setOf("a"))
            val deleted = mutableListOf<Set<String>>()
            val callbacks = actions().copy(deleteSessions = { deleted.add(it) }, pinSessions = { ids, value ->
                pinned = if (value) pinned + ids else pinned - ids
            })
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, if (zh) 1f else 1.4f)) {
                        ChatDrawerTestTheme(systemDark = zh) {
                            val state = ChatState(loading = false, sessions = rows.map { it.copy(pinned = it.sessionId in pinned) },
                                activeSessionIds = active)
                            DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(),
                                ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0), callbacks)
                        }
                    }
                }
            })
            fun row(i: Int) = rule.onNodeWithText(requireNotNull(rows[i].text))
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun select() {
                row(0).performScrollTo().performTouchInput { longClick() }
                row(1).performScrollTo().performClick()
            }
            fun capture(name: String, node: SemanticsNodeInteraction) {
                val root = System.getenv("THETA_UI_EVIDENCE") ?: return
                val file = name + if (zh) "-zh.png" else "-large.png"
                File(root, file).apply { parentFile?.mkdirs() }.outputStream().use {
                    check(node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
            select()
            fun confirm() = rule.onNode(hasText(activity.getString(R.string.drawer_batch_delete)) and hasAnyAncestor(isDialog()))
            rule.onNode(hasText(activity.getString(R.string.session_pin)) and hasClickAction()).assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(setOf("a", "b"), pinned) }
            select()
            text(R.string.session_unpin).assertIsDisplayed().performClick()
            rule.runOnIdle { assertTrue(pinned.isEmpty()) }
            select()
            text(R.string.session_group_move).assertIsDisplayed()
            capture("batch-actions", rule.onRoot())
            text(R.string.drawer_batch_delete).assertIsDisplayed().performClick()
            rule.onNodeWithText(activity.resources.getQuantityString(R.plurals.drawer_delete_count, 2, 2)).assertIsDisplayed()
            capture("batch-confirm", rule.modalCaptureTarget())
            rule.runOnIdle { active = setOf("b") }
            confirm().assertIsNotEnabled()
            rule.onNode(hasText(activity.getString(R.string.cancel)) and hasAnyAncestor(isDialog())).performClick()
            row(0).assertIsOn()
            text(R.string.drawer_batch_delete).assertIsNotEnabled()
            rule.runOnIdle { assertTrue(deleted.isEmpty()); active = emptySet() }
            text(R.string.drawer_batch_delete).performClick()
            confirm().assertIsDisplayed().assertIsEnabled().performClick()
            rule.runOnIdle { assertEquals(setOf("a", "b"), deleted.single()) }
            text(R.string.drawer_batch_delete).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun fiftyGroupsFilterMoveManageAndClearWithoutHorizontalScrolling() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val groups = List(50) { i -> SessionGroup("id$i", "项目组 ${i + 1}", i, 0) }
            var filter by mutableStateOf<SessionGroupFilter>(SessionGroupFilter.All)
            var moved: String? = null
            var rename: String? = null
            val actions = actions().copy(selectGroup = { filter = it },
                assignSessionGroup = { ids, id -> assertEquals(setOf("one"), ids); moved = id }, renameGroup = { id, _ -> rename = id })
            view.setContent {
                ChatDrawerTestTheme {
                    DefaultChatSurface(ChatUiSnapshot(ChatState(loading = false, groups = groups, selectedGroup = filter,
                        sessions = listOf(SessionPreview("one", "History"))), ModelSelectionState(), ChatApprovalSettings(),
                        ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0), actions)
                }
            }
            fun icon(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
            fun input() = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            fun result() = rule.onNode(hasText("项目组 50") and hasAnyAncestor(isDialog()))
            fun capture(name: String, node: SemanticsNodeInteraction) {
                val root = System.getenv("THETA_UI_EVIDENCE") ?: return
                File(root, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use {
                    check(node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            icon(R.string.chat_open_drawer).performClick()
            capture("groups-drawer", rule.onRoot())
            val all = rule.onNodeWithText(activity.getString(R.string.session_group_all)).assertIsSelected()
            val picker = rule.onNodeWithText(activity.getString(R.string.chat_drawer_groups)).assertIsDisplayed()
            assertEquals(all.fetchSemanticsNode().boundsInRoot.center.y, picker.fetchSemanticsNode().boundsInRoot.center.y, 2f)
            icon(R.string.session_group_manage).assertDoesNotExist()
            icon(R.string.group_switch).performClick()
            capture("groups-list", rule.modalCaptureTarget())
            input().performTextReplacement("不存在")
            rule.onNodeWithText(activity.getString(R.string.group_no_match)).assertIsDisplayed()
            input().performTextReplacement(" 50 ")
            result().assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(SessionGroupFilter.Group("id49"), filter) }
            rule.onNodeWithText(activity.getString(R.string.chat_search_sessions)).performClick()
            rule.onNode(hasSetTextAction() and isFocused()).performTextReplacement("Hist")
            rule.onNodeWithText("项目组 50").assertIsDisplayed()
            capture("groups-search-scope", rule.onRoot())
            rule.onNodeWithText(activity.getString(R.string.session_group_all)).performClick()
            rule.runOnIdle { assertEquals(SessionGroupFilter.All, filter) }
            rule.onNodeWithText("Hist").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            icon(R.string.session_more).performClick()
            rule.onNodeWithText(activity.getString(R.string.session_group_move)).performClick()
            input().performTextReplacement("50")
            result().assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals("id49", moved) }
            icon(R.string.group_switch).performClick()
            icon(R.string.drawer_manage_groups).performClick()
            input().performTextReplacement("50")
            result().assertIsDisplayed().performClick()
            input().performTextReplacement("新名称")
            rule.onNodeWithText(activity.getString(R.string.session_save)).performClick()
            rule.runOnIdle { assertEquals("id49", rename) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun groupDrawerEnglishLight() = groupDrawer(1f)

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun groupDrawerChineseLargeDark() = groupDrawer(1.5f)

    private fun groupDrawer(scale: Float) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            var rows by mutableStateOf(listOf(SessionPreview("one", "History")))
            var groups by mutableStateOf(emptyList<SessionGroup>())
            var filter by mutableStateOf<SessionGroupFilter>(SessionGroupFilter.All)
            val callbacks = actions().copy(
                createGroup = { name, sessions ->
                    groups = listOf(SessionGroup("folder", name, 0, 0))
                    rows = rows.map { if (it.sessionId in sessions) it.copy(groupId = "folder") else it }
                }, selectGroup = { filter = it },
                assignSessionGroup = { ids, group -> rows = rows.map { if (it.sessionId in ids) it.copy(groupId = group) else it } },
                deleteGroup = { groups = emptyList(); rows = rows.map { it.copy(groupId = null) }; filter = SessionGroupFilter.All })
            view.setContent {
                val visible = rows.filter { row -> when (val selected = filter) {
                    SessionGroupFilter.All -> true
                    SessionGroupFilter.Ungrouped -> row.groupId == null
                    is SessionGroupFilter.Group -> row.groupId == selected.groupId
                } }
                val state = ChatState(loading = false, sessions = visible, groups = groups, selectedGroup = filter)
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ChatDrawerTestTheme(systemDark = scale > 1f) {
                        DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(mode = ApprovalMode.BALANCED),
                            ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0), callbacks)
                    }
                }
            }
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun icon(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
            fun choose(label: String) {
                icon(R.string.group_switch).performClick()
                rule.onNode(hasText(label) and hasAnyAncestor(isDialog())).performClick()
            }
            fun move() {
                icon(R.string.session_more).performScrollTo().performClick()
                text(R.string.session_group_move).performClick()
            }
            icon(R.string.chat_open_drawer).performClick()
            text(R.string.session_group_all).assertIsSelected()
            move()
            text(R.string.session_group_create_move).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Work")
            text(R.string.session_save).performClick()
            rule.runOnIdle { assertEquals("folder", rows.single().groupId) }
            val allBounds = text(R.string.session_group_all).assertIsSelected().fetchSemanticsNode().boundsInRoot
            val groupBounds = text(R.string.chat_drawer_groups).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(allBounds.center.y, groupBounds.center.y, 2f)
            assertTrue(allBounds.right <= groupBounds.left)
            choose(activity.getString(R.string.session_group_ungrouped))
            rule.onNodeWithText("History").assertDoesNotExist()
            choose("Work")
            rule.onNodeWithText("History").performScrollTo().assertIsDisplayed()
            System.getenv("THETA_UI_EVIDENCE")?.let { directory ->
                val image = File(directory, "session-group-drawer-$scale.png")
                image.parentFile!!.mkdirs()
                image.outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            move()
            rule.onNode(hasText(activity.getString(R.string.session_group_ungrouped)) and hasAnyAncestor(isDialog())).performClick()
            rule.onNodeWithText("History").assertDoesNotExist()
            choose(activity.getString(R.string.session_group_ungrouped))
            move()
            rule.onNode(hasText("Work") and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle { assertEquals("folder", rows.single().groupId) }
            choose("Work")
            icon(R.string.group_switch).performClick()
            icon(R.string.drawer_manage_groups).performClick()
            rule.onNodeWithContentDescription(activity.getString(R.string.session_group_delete_named, "Work")).performClick()
            rule.onNodeWithText(activity.getString(R.string.session_group_delete_message, "Work")).assertIsDisplayed()
            rule.onNode(hasText(activity.getString(R.string.session_group_delete)) and hasClickAction()).performClick()
            rule.onNodeWithText("History").assertIsDisplayed()
            text(R.string.session_group_all).assertIsSelected()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun scheduledTaskTimelinesGroupInsideFoldersCollapseByDefaultAndShowArchivePreviewBanner() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val boundTaskId = java.util.UUID.randomUUID().toString()
            val unboundTaskId = java.util.UUID.randomUUID().toString()
            val groups = listOf(SessionGroup("briefings", "早报", 0, 0))
            val channels = listOf(
                TaskChannelPreview(boundTaskId, "科技早报", 5L, 1_700_000_000_000L, groupId = "briefings", latestExcerpt = "今日摘要"),
                TaskChannelPreview(unboundTaskId, "每日巡检", 3L, 1_700_000_000_000L, groupId = null, latestExcerpt = "一切正常"),
            )
            val archived = TaskArchiveItem(
                seq = 1L,
                sessionId = "archived-1",
                key = TaskArchiveKey(boundTaskId, "科技早报", 1_700_000_000_000L, channel = true, groupId = "briefings"),
                excerpt = "今日摘要",
                opened = false,
            )
            var promoted: String? = null
            val callbacks = actions().copy(
                taskArchive = { _, _, _, _ -> TaskArchivePage(listOf(archived), null) },
                promoteArchivedSession = { promoted = it },
            )
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ChatDrawerTestTheme {
                        DefaultChatSurface(
                            ChatUiSnapshot(
                                ChatState(
                                    loading = false,
                                    sessionId = "archived-1",
                                    groups = groups,
                                    taskChannels = channels,
                                    archivedTask = archived,
                                ),
                                ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false),
                                "", ChatDraftSnapshot("", emptyList(), null), 0,
                            ),
                            callbacks,
                        )
                    }
                }
            })
            // Empty archives must not invite the user to set up a new conversation.
            rule.onNodeWithText(activity.getString(R.string.providers_connect)).assertDoesNotExist()
            // Archive preview banner is visible in chat and promotes on tap.
            rule.onNodeWithText(activity.getString(R.string.task_timeline_preview_banner, "科技早报")).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_timeline_promote)).performClick()
            rule.runOnIdle { assertEquals("archived-1", promoted) }

            // Open drawer: bound task sits inside its group folder; unbound task starts collapsed under Scheduled tasks.
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
            rule.onNodeWithText("早报").assertIsDisplayed()
            rule.onNodeWithText("科技早报").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_timeline_section_count, 1)).assertIsDisplayed()
            rule.onNodeWithText("每日巡检").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.task_timeline_section_count, 1)).performClick()
            rule.onNodeWithText("每日巡检").assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun externalSessionGroupsDefaultCollapsedPersistExpandAndRevealOnSearch() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val group = object : ExternalSessionGroup {
                override val id = "hapi_sessions"
                override val groupTitle = "HAPI"
                override suspend fun loadSessions(): List<ExternalSessionItem> = listOf(
                    ExternalSessionItem("s-1", "osaka-lab", "claude · ai-work", badge = "Running", active = true),
                )
                @Composable override fun SessionDetail(sessionId: String, onBack: () -> Unit) = Unit
            }
            var generation by mutableIntStateOf(0)
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    key(generation) {
                        ChatDrawerTestTheme {
                            DefaultChatSurface(
                                ChatUiSnapshot(
                                    ChatState(loading = false, sessionId = "s", historyRevision = 1),
                                    ModelSelectionState(),
                                    ChatApprovalSettings(),
                                    ChatPersonaState(busy = false),
                                    "",
                                    ChatDraftSnapshot("", emptyList(), null),
                                    enabledPlugins = 1,
                                    externalSessionGroups = listOf(group),
                                ),
                                actions(),
                            )
                        }
                    }
                }
            })
            fun openDrawer() {
                rule.onNodeWithContentDescription(activity.getString(R.string.chat_open_drawer)).performClick()
            }
            openDrawer()
            rule.onNodeWithText("HAPI").assertIsDisplayed()
            rule.waitUntil(5000) {
                rule.onAllNodesWithText("1").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("osaka-lab").assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.chat_search_sessions)).performClick()
            rule.onNode(hasSetTextAction() and isFocused()).performTextReplacement("osaka")
            rule.onNodeWithText("osaka-lab").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            rule.onNodeWithText("osaka-lab").assertDoesNotExist()
            rule.onNodeWithText("HAPI").performClick()
            rule.onNodeWithText("osaka-lab").assertIsDisplayed()
            rule.runOnIdle { generation++ }
            openDrawer()
            rule.waitUntil(5000) {
                rule.onAllNodesWithText("osaka-lab").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("osaka-lab").assertIsDisplayed()
            rule.onNodeWithText("HAPI").performClick()
            rule.onNodeWithText("osaka-lab").assertDoesNotExist()
            rule.runOnIdle { generation++ }
            openDrawer()
            rule.waitUntil(5000) {
                rule.onAllNodesWithText("1").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("osaka-lab").assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
