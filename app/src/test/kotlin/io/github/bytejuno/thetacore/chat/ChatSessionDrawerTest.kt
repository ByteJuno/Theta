package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.provider.ModelSelectionState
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
import java.time.LocalDate
import java.time.ZoneId

// Robolectric API 33 cannot compile the Hyper progressive blur shader on screenshot capture.
// Exercise the regular theme, including blur, in non-capture test runs.
@Composable
internal fun ChatDrawerTestTheme(
    systemDark: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    ThetaTheme(systemDark = systemDark) {
        if (System.getenv("THETA_UI_EVIDENCE") == null) content()
        else CompositionLocalProvider(LocalEnableBlur provides false, content = content)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatSessionDrawerTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-mdpi")
    fun runningFilterIncludesBackgroundMonitorsWithoutChangingFoldersOrModelState() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val watch = SessionWakeupSummary("ci", SessionWakeupKind.CONDITION_WATCH, "CI", null, null, 1)
            var state by mutableStateOf(ChatState(
                loading = false, sessionId = "idle",
                groups = listOf(SessionGroup("repo", "Theta", 0, 1)),
                activeSessionIds = setOf("build"),
                sessions = listOf(
                    SessionPreview("idle", "整理会议纪要"),
                    SessionPreview("ci", "跟进 Android 构建", groupId = "repo"),
                    SessionPreview("build", "检查版本变更"),
                ),
            ).withSessionWatches(mapOf("ci" to listOf(watch), "build" to listOf(watch))))
            var selected: String? = null
            val callbacks = actions().copy(selectSession = { selected = it })
            view.setContent {
                ChatDrawerTestTheme(systemDark = false) {
                    ChatDrawerSheet {
                        ChatSessionDrawer(ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(),
                            ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0),
                            callbacks, true, { it() }, {})
                    }
                }
            }
            val folder = rule.onNode(hasText("Theta") and hasStateDescription(activity.getString(R.string.drawer_group_running_state, 1)))
            val filter = rule.onNodeWithText(activity.getString(R.string.drawer_running_short, 2))
            val all = rule.onNodeWithText(activity.getString(R.string.session_group_all))
            val groups = rule.onNodeWithText(activity.getString(R.string.chat_drawer_groups))
            val center = filter.fetchSemanticsNode().boundsInRoot.center.y
            assertEquals(center, all.assertIsSelected().fetchSemanticsNode().boundsInRoot.center.y, 2f)
            assertEquals(center, groups.fetchSemanticsNode().boundsInRoot.center.y, 2f)
            val monitor = rule.onNodeWithText("跟进 Android 构建")
            monitor.assertIsDisplayed()
            monitor.assert(hasStateDescription(activity.getString(R.string.drawer_monitoring)))
            rule.onNodeWithText("检查版本变更").assert(hasStateDescription(activity.getString(R.string.drawer_running)))
            rule.onNodeWithText(activity.getString(R.string.drawer_monitoring)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.drawer_running)).assertDoesNotExist()
            System.getenv("THETA_UI_EVIDENCE")?.let { directory ->
                java.io.File(directory, "drawer-monitor.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            folder.performClick()
            monitor.assertDoesNotExist()
            filter.performClick()
            rule.onNodeWithText("整理会议纪要").assertDoesNotExist()
            monitor.assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals("ci", selected) }
            all.assertIsNotSelected().performClick()
            all.assertIsSelected()
            monitor.assertDoesNotExist()
            rule.onNodeWithText("整理会议纪要").assertIsDisplayed()
            folder.performClick()
            val watches = mapOf("ci" to listOf(watch))
            val batches = mapOf(delegationPresenceId() to "ci", delegationPresenceId() to "build")
            rule.runOnIdle { state = state.withSessionWatches(watches, batches) }
            monitor.assert(hasStateDescription(activity.getString(R.string.chat_background_delegation)))
            rule.onNodeWithText("检查版本变更").assert(hasStateDescription(activity.getString(R.string.drawer_running)))
            filter.assertIsDisplayed()
            rule.runOnIdle { state = state.withSessionWatches(watches) }
            monitor.assert(hasStateDescription(activity.getString(R.string.drawer_monitoring)))
            rule.runOnIdle { state = state.withSessionWatches(emptyMap()) }
            rule.onNodeWithText(activity.getString(R.string.drawer_running_short, 1)).assertIsDisplayed()
            rule.onNode(hasStateDescription(activity.getString(R.string.drawer_monitoring))).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun materialDrawerSearchGroupsAndFixedActions() = exercise(UiStyle.MATERIAL3)
    @Test fun hyperDrawerSearchGroupsAndFixedActions() = exercise(UiStyle.HYPER)

    @Test fun folderStateSurvivesDrawerRecreationAndRenameById() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            var generation by mutableIntStateOf(0)
            val rows = listOf(
                SessionPreview("a", "First chat", groupId = "one"),
                SessionPreview("b", "Second chat", groupId = "two"),
            )
            val callbacks = actions()
            view.setContent {
                ThetaTheme {
                    val groups = listOf(
                        SessionGroup("one", if (generation == 0) "First folder" else "Renamed folder", 0, 0L),
                        SessionGroup("two", "Second folder", 1, 0L),
                    )
                    key(generation) {
                        ChatDrawerSheet {
                            ChatSessionDrawer(ChatUiSnapshot(
                                ChatState(loading = false, sessions = rows, groups = groups),
                                ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                                ChatDraftSnapshot("", emptyList(), null), 0,
                            ), callbacks, true, { it() }, {})
                        }
                    }
                }
            }
            rule.onNodeWithText("First chat").assertIsDisplayed()
            rule.onNodeWithText("First folder").performClick()
            rule.onNodeWithText("First chat").assertDoesNotExist()
            rule.runOnIdle { generation++ }
            rule.onNodeWithText("First chat").assertDoesNotExist()
            rule.onNodeWithText("Second chat").assertIsDisplayed()
            rule.onNodeWithText("Renamed folder").performClick()
            rule.onNodeWithText("Second folder").performClick()
            rule.runOnIdle { generation++ }
            rule.onNodeWithText("First chat").assertIsDisplayed()
            rule.onNodeWithText("Second chat").assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }

    private fun exercise(style: UiStyle) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val zone = ZoneId.systemDefault()
            fun time(days: Long) = LocalDate.now(zone).minusDays(days).atStartOfDay(zone).toInstant().toEpochMilli()
            val rows = listOf(SessionPreview("today", "Preview needle", "Alpha", updatedAtMillis = time(0)),
                SessionPreview("week", "Week", updatedAtMillis = time(6)),
                SessionPreview("old", "Old", updatedAtMillis = time(30)))
            var selected: String? = null
            var settings = 0
            var plugins = 0
            var created = 0
            var folder: String? = null
            var searched: String? = null
            val shortcuts = listOf(R.string.drawer_tasks)
            val destinations = mutableListOf<Int>()
            var open by mutableStateOf(true)
            val callbacks = actions().copy(selectSession = { selected = it }, settings = { settings++ },
                plugins = { plugins++ }, newSession = { created++ }, createGroup = { name, _ -> folder = name },
                providers = { destinations.add(R.string.drawer_models) }, automation = { destinations.add(R.string.drawer_tasks) },
                characters = { destinations.add(R.string.character_shortcut) },
                workspace = { destinations.add(R.string.drawer_workspace) }, memory = { destinations.add(R.string.drawer_memory) },
                searchSessions = { searched = it })
            view.setContent {
                ThetaTheme {
                    CompositionLocalProvider(LocalThetaThemeTokens provides LocalThetaThemeTokens.current.copy(uiStyle = style)) {
                        val content: @Composable ColumnScope.() -> Unit = {
                            ChatSessionDrawer(ChatUiSnapshot(ChatState(loading = false, sessions = rows), ModelSelectionState(),
                                ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                                ChatDraftSnapshot("", emptyList(), null), 2), callbacks, open, { it() }, {})
                        }
                        ChatDrawerSheet(content = content)
                    }
                }
            }
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun icon(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
            val newChat = icon(R.string.chat_drawer_new_chat).fetchSemanticsNode().boundsInRoot
            icon(R.string.mascot_play).assertIsDisplayed().performClick()
            rule.runOnIdle {
                assertEquals(0, created); assertEquals(0, settings); assertNull(selected)
                open = false
            }
            icon(R.string.mascot_play).assertDoesNotExist()
            rule.runOnIdle { open = true }
            icon(R.string.mascot_play).assertHasClickAction()
            assertEquals(newChat, icon(R.string.chat_drawer_new_chat).fetchSemanticsNode().boundsInRoot)
            rule.onAllNodesWithContentDescription(activity.getString(R.string.chat_drawer_new_chat)).assertCountEquals(1)
            assertTrue(icon(R.string.chat_drawer_new_chat).fetchSemanticsNode().boundsInRoot.bottom <
                text(R.string.chat_search_sessions).fetchSemanticsNode().boundsInRoot.top)
            rule.onAllNodesWithContentDescription(activity.getString(R.string.chat_new)).assertCountEquals(0)
            // Only Tasks and Plugins shortcuts appear in the sidebar; Models, Roles, Workspace and Memory stay out.
            rule.onAllNodesWithText(activity.getString(R.string.drawer_models)).assertCountEquals(0)
            rule.onAllNodesWithText(activity.getString(R.string.character_shortcut)).assertCountEquals(0)
            rule.onAllNodesWithText(activity.getString(R.string.drawer_workspace)).assertCountEquals(0)
            rule.onAllNodesWithText(activity.getString(R.string.drawer_memory)).assertCountEquals(0)
            rule.onAllNodesWithText(activity.getString(R.string.chat_drawer_history)).assertCountEquals(0)
            rule.onAllNodesWithText("Preview needle").assertCountEquals(0)
            text(R.string.chat_drawer_groups).assertIsDisplayed()
            shortcuts.forEach { text(it).assertIsDisplayed().performClick() }
            rule.runOnIdle { assertEquals(shortcuts, destinations) }
            text(R.string.chat_today).assertIsDisplayed()
            text(R.string.chat_recent_days).performScrollTo().assertIsDisplayed()
            text(R.string.chat_earlier).performScrollTo().assertIsDisplayed()
            val footerSearchBounds = text(R.string.chat_search_sessions).fetchSemanticsNode().boundsInRoot
            val footerSettingsBounds = icon(R.string.chat_settings).fetchSemanticsNode().boundsInRoot
            assertEquals(footerSearchBounds.center.y, footerSettingsBounds.center.y, 8f)
            text(R.string.chat_search_sessions).performClick()
            val editor = rule.onNode(hasSetTextAction())
            editor.performTextReplacement("NEEDLE")
            shortcuts.forEach { text(it).assertDoesNotExist() }
            rule.onNodeWithText("Alpha").assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals("today", selected); assertEquals("NEEDLE", searched) }
            rule.onNodeWithText("Week").assertDoesNotExist()
            editor.performTextReplacement("nothing matches")
            text(R.string.chat_search_empty).assertIsDisplayed()
            assertEquals(footerSettingsBounds.top, icon(R.string.chat_settings).fetchSemanticsNode().boundsInRoot.top, 2f)
            icon(R.string.chat_settings).performClick()
            icon(R.string.chat_drawer_new_chat).performClick()
            rule.runOnIdle { assertEquals(1, settings); assertEquals(1, created) }
            icon(R.string.chat_search_clear).performClick()
            rule.onNodeWithText("Alpha").assertIsDisplayed()
            text(R.string.cancel).performClick()
            text(R.string.chat_plugins).performClick()
            rule.runOnIdle { assertEquals(1, plugins) }
            icon(R.string.group_switch).performClick()
            text(R.string.drawer_my_groups).assertIsDisplayed()
            text(R.string.session_group_create).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Folder")
            text(R.string.session_save).performClick()
            rule.runOnIdle { assertEquals("Folder", folder) }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun drawerShowsRunningBadgesForBackgroundSessionsAndProtectsActiveMenuActions() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val rows = listOf(
                SessionPreview("idle", "Idle chat", "Idle"),
                SessionPreview("running", "Running chat", "Busy"),
            )
            var selected: String? = null
            var created = 0
            val callbacks = actions().copy(selectSession = { selected = it }, newSession = { created++ })
            view.setContent {
                ThetaTheme {
                    ChatDrawerSheet {
                        ChatSessionDrawer(
                            ChatUiSnapshot(
                                ChatState(
                                    loading = false,
                                    sessionId = "idle",
                                    active = false,
                                    activeSessionIds = setOf("running"),
                                    sessions = rows,
                                ),
                                ModelSelectionState(),
                                ChatApprovalSettings(),
                                ChatPersonaState(busy = false),
                                "",
                                ChatDraftSnapshot("", emptyList(), null),
                                0,
                            ),
                            callbacks,
                            true,
                            { it() },
                            {},
                        )
                    }
                }
            }
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_drawer_new_chat))
                .assertIsEnabled()
                .performClick()
            rule.runOnIdle { assertEquals(1, created) }
            rule.onNode(hasStateDescription(activity.getString(R.string.drawer_running))).assertIsDisplayed()
            rule.onNodeWithText("Busy").assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals("running", selected) }
            val menus = rule.onAllNodesWithContentDescription(activity.getString(R.string.session_more))
            menus.assertCountEquals(2)
            assertTrue(rule.onNodeWithText("Busy").fetchSemanticsNode().boundsInRoot.top <
                rule.onNodeWithText("Idle").fetchSemanticsNode().boundsInRoot.top)
            menus[0].performClick()
            rule.onNodeWithText(activity.getString(R.string.session_rename)).assertIsEnabled()
            rule.onNodeWithText(activity.getString(R.string.session_export)).assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.chat_delete_session)).assertIsNotEnabled()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun runningSessionStaysInsideItsGroupAndHeaderShowsRunningStateWhenCollapsed() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val groups = listOf(SessionGroup("work", "Work", 0, 0))
            val rows = listOf(
                SessionPreview("g-idle", "Idle note", "Idle note", groupId = "work"),
                SessionPreview("g-run", "Active task", "Active task", groupId = "work"),
                SessionPreview("loose", "Loose chat", "Loose chat"),
            )
            view.setContent {
                ThetaTheme {
                    ChatDrawerSheet {
                        ChatSessionDrawer(
                            ChatUiSnapshot(
                                ChatState(
                                    loading = false,
                                    sessionId = "loose",
                                    active = false,
                                    activeSessionIds = setOf("g-run"),
                                    sessions = rows,
                                    groups = groups,
                                ),
                                ModelSelectionState(),
                                ChatApprovalSettings(),
                                ChatPersonaState(busy = false),
                                "",
                                ChatDraftSnapshot("", emptyList(), null),
                                0,
                            ),
                            actions(),
                            true,
                            { it() },
                            {},
                        )
                    }
                }
            }
            val workHeader = rule.onNodeWithText("Work")
            val activeTask = rule.onNodeWithText("Active task")
            val idleNote = rule.onNodeWithText("Idle note")
            workHeader.assertIsDisplayed()
            activeTask.assertIsDisplayed()
            idleNote.assertIsDisplayed()
            // Running session stays below its group header and floats above idle siblings in the same group.
            assertTrue(workHeader.fetchSemanticsNode().boundsInRoot.bottom <= activeTask.fetchSemanticsNode().boundsInRoot.top)
            assertTrue(activeTask.fetchSemanticsNode().boundsInRoot.top < idleNote.fetchSemanticsNode().boundsInRoot.top)
            // Collapsing the group hides the running row while keeping the group header's running state indicator.
            workHeader.performClick()
            activeTask.assertDoesNotExist()
            rule.onNode(
                hasText("Work") and hasStateDescription(activity.getString(R.string.drawer_group_running_state, 1)),
            ).assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-mdpi")
    fun enabledShortcutsFormCompactRowsAndAdaptToLargeText() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            val snapshot = ChatUiSnapshot(
                ChatState(loading = false, sessionId = "alpha", sessions = listOf(
                    SessionPreview("alpha", "整理会议纪要"),
                    SessionPreview("beta", "核对构建结果"),
                )),
                ModelSelectionState(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                ChatDraftSnapshot("", emptyList(), null), enabledPlugins = 12,
            )
            runBlocking { themePreferenceStore(activity).setUiStyle(UiStyle.HYPER) }
            var dark by mutableStateOf(false)
            var fontScale by mutableFloatStateOf(1f)
            view.setContent {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                    ChatDrawerTestTheme(systemDark = dark) {
                        ChatDrawerSheet {
                            ChatSessionDrawer(snapshot, actions(), true, { it() }, {})
                        }
                    }
                }
            }
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun bounds(id: Int) = text(id).assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode().boundsInRoot
            fun capture(name: String) {
                val directory = System.getenv("THETA_UI_EVIDENCE") ?: return
                java.io.File(directory, name).outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            val tasks = bounds(R.string.drawer_tasks)
            val plugins = bounds(R.string.chat_plugins)
            assertEquals(tasks.center.y, plugins.center.y, 1f)
            capture("shortcuts-default.png")

            rule.onNodeWithContentDescription(activity.getString(R.string.drawer_shortcuts_dialog_title)).performClick()
            listOf(R.string.drawer_models, R.string.drawer_workspace).forEach { id ->
                rule.onNode(hasText(activity.getString(id)) and hasAnyAncestor(isDialog())).performClick()
            }
            rule.onNode(hasText(activity.getString(R.string.chat_close)) and hasAnyAncestor(isDialog())).performClick()
            val models = bounds(R.string.drawer_models)
            val workspace = bounds(R.string.drawer_workspace)
            assertEquals(models.center.y, workspace.center.y, 1f)
            assertEquals(tasks.left, models.left, 1f)
            assertEquals(plugins.left, workspace.left, 1f)
            assertTrue(tasks.bottom <= models.top)
            capture("shortcuts-expanded.png")

            runBlocking { themePreferenceStore(activity).setUiStyle(UiStyle.MATERIAL3) }
            rule.runOnIdle {
                dark = true
                fontScale = 1.6f
            }
            var previousBottom = 0f
            listOf(R.string.drawer_tasks, R.string.chat_plugins, R.string.drawer_models, R.string.drawer_workspace).forEach { id ->
                val bounds = bounds(id)
                assertEquals(tasks.left, bounds.left, 1f)
                assertTrue(previousBottom <= bounds.top)
                previousBottom = bounds.bottom
            }
            capture("shortcuts-large-dark.png")
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun customizeSidebarShortcutsPersistsAndResetsToDefaults() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            var generation by mutableIntStateOf(0)
            var modelsOpened = 0
            val callbacks = actions().copy(
                providers = { modelsOpened++ },
                characters = {},
            )
            view.setContent {
                ThetaTheme {
                    key(generation) {
                        ChatDrawerSheet {
                            ChatSessionDrawer(
                                ChatUiSnapshot(
                                    ChatState(loading = false, sessions = emptyList()),
                                    ModelSelectionState(),
                                    ChatApprovalSettings(),
                                    ChatPersonaState(busy = false),
                                    "",
                                    ChatDraftSnapshot("", emptyList(), null),
                                    0,
                                ),
                                callbacks,
                                true,
                                { it() },
                                {},
                            )
                        }
                    }
                }
            }
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            // Heading row ("Shortcuts" / "快捷入口") is removed; defaults still show Tasks and Plugins only.
            rule.onAllNodesWithText("Shortcuts").assertCountEquals(0)
            rule.onAllNodesWithText("快捷入口").assertCountEquals(0)
            text(R.string.drawer_tasks).assertIsDisplayed()
            text(R.string.chat_plugins).assertIsDisplayed()
            rule.onAllNodesWithText(activity.getString(R.string.drawer_models)).assertCountEquals(0)

            // Open Customize dialog from top header icon and enable Models shortcut.
            rule.onNodeWithContentDescription(activity.getString(R.string.drawer_shortcuts_dialog_title)).performClick()
            rule.onNode(hasText(activity.getString(R.string.drawer_models)) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
                .performClick()
            rule.onNode(hasText(activity.getString(R.string.chat_close)) and hasAnyAncestor(isDialog())).performClick()
            text(R.string.drawer_models).assertIsDisplayed().performClick()
            rule.runOnIdle { assertEquals(1, modelsOpened) }

            // Selection persists across drawer recreation.
            rule.runOnIdle { generation++ }
            text(R.string.drawer_models).assertIsDisplayed()

            // Unchecking all shortcuts leaves top bar customize icon accessible and hides empty hint.
            rule.onNodeWithContentDescription(activity.getString(R.string.drawer_shortcuts_dialog_title)).performClick()
            rule.onNode(hasText(activity.getString(R.string.drawer_tasks)) and hasAnyAncestor(isDialog())).performClick()
            rule.onNode(hasText(activity.getString(R.string.chat_plugins)) and hasAnyAncestor(isDialog())).performClick()
            rule.onNode(hasText(activity.getString(R.string.drawer_models)) and hasAnyAncestor(isDialog())).performClick()
            rule.onNode(hasText(activity.getString(R.string.chat_close)) and hasAnyAncestor(isDialog())).performClick()
            rule.onAllNodesWithText(activity.getString(R.string.drawer_tasks)).assertCountEquals(0)
            rule.onAllNodesWithText(activity.getString(R.string.chat_plugins)).assertCountEquals(0)
            rule.onNodeWithContentDescription(activity.getString(R.string.drawer_shortcuts_dialog_title)).assertIsDisplayed().performClick()

            // Reset restores defaults (Tasks + Plugins only).
            rule.onNode(hasText(activity.getString(R.string.drawer_shortcuts_reset)) and hasAnyAncestor(isDialog())).performClick()
            rule.onNode(hasText(activity.getString(R.string.chat_close)) and hasAnyAncestor(isDialog())).performClick()
            rule.onAllNodesWithText(activity.getString(R.string.drawer_models)).assertCountEquals(0)
            text(R.string.drawer_tasks).assertIsDisplayed()
            text(R.string.chat_plugins).assertIsDisplayed()
        } finally { controller.pause().stop().destroy() }
    }
}
