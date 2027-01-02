package io.github.bytejuno.thetacore.automation

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import io.github.bytejuno.thetacore.modalCaptureTarget
import io.github.bytejuno.thetacore.settings.chooseSetting
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.TaskArchiveItem
import io.github.bytejuno.thetacore.agent.ledger.TaskArchiveKey
import io.github.bytejuno.thetacore.agent.ledger.TaskArchivePage
import io.github.bytejuno.thetacore.agent.ledger.TaskChannelPreview
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.themePreferenceStore
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TaskCenterTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun task(i: Int) = ScheduledTask(
        name = when (i) { 0 -> "早间简报"; 1 -> "项目进度汇总"; 2 -> "每周计划"; else -> "阅读笔记 $i" },
        prompt = if (i == 1) "整理工作区本周的交付清单" else "汇总本周的阅读笔记",
        schedule = TaskSchedule(if (i == 2) ScheduleKind.WEEKLY else ScheduleKind.DAILY, "Asia/Shanghai", "09:00"),
        model = ModelRef("local", if (i == 1) "Aurora" else "Atlas"), enabled = i != 1 && i != 99,
        nextAt = 1797296400000L + i * 86400000L, lastAt = if (i == 1) 1797206400000L else null,
        status = if (i == 1) ScheduledStatus.FAILED else ScheduledStatus.READY,
        summary = if (i == 1) "模型暂时不可用，请重新选择。" else "", sessionId = if (i == 1) "source" else null,
        activeToken = if (i == 0) "active" else null,
    )
    private var result: String? = null
    private var opened: TaskPreset? = null
    private var edited: String? = null
    private var toggled: Pair<String, Boolean>? = null
    private var stopped: ScheduledTask? = null
    private val controls = TaskControls({ opened = it }, { edited = it.id }, { t, on -> toggled = t.id to on },
        { fail("unexpected trial") }, { fail("unexpected deletion") }, { result = it }, { stopped = it })

    private fun render(scale: Float = 1f, dark: Boolean = false, content: @Composable () -> Unit, style: UiStyle = UiStyle.HYPER,
        verify: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            runBlocking {
                themePreferenceStore(activity).setUiStyle(style)
                // Robolectric's native renderer cannot compile the Miuix blur shader during capture.
                if (System.getenv("THETA_UI_EVIDENCE") != null) themePreferenceStore(activity).setEnableBlur(false)
            }
            activity.setContentView(ComposeView(activity).apply { setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = dark) { content() }
                }
            } })
            rule.waitForIdle()
            verify(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun capture(name: String) {
        val root = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(root, name).outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun readinessCountsEnabledAlarmsAndReturnsToFilteredTasks() {
        val rows = (1..3).map { n -> task(n).let { it.copy(schedule = it.schedule.copy(exactWakeup = n < 3)) } }
        val book = TaskBook(rows)
        render(scale = 1.25f, dark = true, content = { TaskCenter(book, false, null, null, {}, controls) }) { activity ->
            rule.onNode(hasSetTextAction()).performTextInput("Aurora")
            rule.onNodeWithContentDescription(activity.getString(R.string.task_health_title)).performClick()
            rule.onNodeWithText(activity.getString(R.string.task_health_count, 2, 1)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_alarm_title)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_health_channel)).performScrollTo().assertIsDisplayed()
            rule.waitForIdle()
            System.getenv("THETA_UI_EVIDENCE")?.let { root ->
                File(root, "task-health-zh-dark.png").outputStream().use {
                    check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.onNodeWithContentDescription(activity.getString(R.string.close)).performClick()
            rule.onNodeWithText(rows.first().name).assertIsDisplayed()
            rule.onNodeWithText(rows.last().name).assertDoesNotExist()
        }
    }

    @Test fun orderPrioritizesRunningThenReviewThenUpcomingAndSearchMatchesEveryTerm() {
        val tasks = List(100, ::task).reversed()
        assertEquals(listOf(0, 1, 2, 3), tasks.directory(TaskScope.ALL, "").take(4).map { 99 - tasks.indexOf(it) })
        assertEquals(listOf("项目进度汇总"), tasks.directory(TaskScope.REVIEW, "交付 auROra 不可用").map { it.name })
        assertEquals(98, tasks.directory(TaskScope.ACTIVE, "").size)
        assertEquals(2, tasks.directory(TaskScope.PAUSED, "").size)
        assertTrue(tasks.directory(TaskScope.ACTIVE, "Aurora").isEmpty())
        assertEquals(R.string.task_center_pending, task(1).copy(pendingTrial = "trial").shortStatus())
    }

    @Test fun compareBothNotesAfterRecreationAndRecoverTheNewerCopy() {
        var visible by mutableStateOf(true)
        var current by mutableStateOf(task(2).copy(notebook = TaskNotebook("读到第 18 期")))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent {
                val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                if (visible) {
                    holder.SaveableStateProvider(current.id) {
                        ThetaTheme(systemDark = false) {
                            TaskNotebookScreen(current, { _, _ -> error("unexpected save") }, {})
                        }
                    }
                }
            } })
            rule.onNode(hasSetTextAction()).performTextReplacement("从第 19 期开始")
            rule.runOnIdle { visible = false }
            rule.onNode(hasSetTextAction()).assertDoesNotExist()
            rule.runOnIdle {
                current = current.copy(notebook = TaskNotebook("周一已读到第 20 期"))
                visible = true
            }
            rule.onNodeWithText("保存记事本").assertIsNotEnabled()
            rule.onNodeWithText("从第 19 期开始").assertExists()
            rule.onNodeWithText("周一已读到第 20 期").performScrollTo()
            rule.onNodeWithText("保留备注并刷新进度").performScrollTo()
            capture("notebook-compare.png")
            rule.onNodeWithText("改用已保存的备注").performScrollTo().performClick()
            rule.onNode(hasSetTextAction()).assertTextContains("周一已读到第 20 期")
            rule.onNodeWithText("保存记事本").assertIsNotEnabled()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun notebookCanUndoClearAndKeepsTypedNotesWhenANewResultArrives() {
        val note = TaskNotebook("沿用上周的阅读清单", true).withResult("已读完第 18 期，共 6 篇。", 1797296400000L)
        var current by mutableStateOf(task(2).copy(notebook = note))
        var saved: TaskNotebook? = null
        var closed = false
        render(dark = true, content = {
            TaskNotebookScreen(current, { snapshot, value ->
                assertEquals(current, snapshot)
                saved = value
                true
            }) { closed = true }
        }) {
            rule.onNodeWithText("保存记事本").assertIsNotEnabled()
            capture("notebook-dark.png")
            rule.onNodeWithText("清除进度").performScrollTo().performClick()
            rule.onNodeWithText("撤销清除").performScrollTo().performClick()
            rule.onNodeWithText(note.result).assertExists()
            rule.onNode(hasSetTextAction()).performTextReplacement("补看新刊")
            rule.runOnIdle { current = current.copy(notebook = note.withResult("第 19 期", 1797382800000L)) }
            rule.onNodeWithText("保存记事本").assertIsNotEnabled()
            rule.onNodeWithText("保留备注并刷新进度").performScrollTo().performClick()
            rule.onNodeWithText("第 19 期").assertExists()
            rule.onNodeWithText("补看新刊").assertExists()
            rule.onNodeWithText("保存记事本").performScrollTo().performClick()
            rule.waitForIdle()
            assertTrue(closed)
            assertEquals(current.notebook.copy(note = "补看新刊"), saved)
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun notebookEntryRemainsReachableWithLargeTextAndProtectsOverLimitEdits() {
        val book = TaskBook(listOf(task(2)))
        render(scale = 1.25f, content = { TaskCenter(book, false, null, null, {}, controls) }) {
            rule.onNodeWithText("每周计划").performClick()
            rule.onNodeWithText("Task notebook").performScrollTo().performClick()
            rule.onNodeWithText("Remember progress").performScrollTo().performClick()
            rule.onNodeWithText("Save notebook").performScrollTo().assertIsEnabled()
            capture("notebook-large.png")
            rule.onNode(hasSetTextAction()).performTextReplacement("a".repeat(2001))
            rule.onNodeWithText("Save notebook").performScrollTo().assertIsNotEnabled()
            rule.onNode(hasSetTextAction()).performTextReplacement("chapter 2")
            rule.onNodeWithText("Save notebook").performScrollTo().assertIsEnabled()
        }
    }

    @Test fun hundredTasksFilterOpenDetailsAndPreserveSearchOnReturn() {
        val book = TaskBook(List(100, ::task))
        render(content = { TaskCenter(book, false, null, null, {}, controls) }) { activity ->
            rule.onNodeWithText("已启用 98 / 100").assertIsDisplayed()
            rule.onNodeWithText("早间简报").assertIsDisplayed()
            capture("tasks-hundred.png")
            rule.onNodeWithText("需处理").performClick()
            rule.onNodeWithText("早间简报").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextInput("交付 Aurora")
            rule.onNodeWithText("项目进度汇总").performClick()
            rule.onNodeWithText("任务详情").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.automation_failed)).assertIsDisplayed()
            capture("tasks-detail.png")
            rule.onNodeWithText("查看结果会话").performScrollTo().performClick()
            assertEquals("source", result)
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithText("交付 Aurora").assertExists()
            rule.onNodeWithContentDescription("清除搜索").performClick()
            rule.onNodeWithText("早间简报").assertDoesNotExist()
            rule.onNodeWithText("全部").performClick()
            rule.onNodeWithText("早间简报").assertIsDisplayed()
            rule.onNode(hasSetTextAction()).performTextInput("笔记 99")
            rule.onNodeWithText("阅读笔记 99").assertIsDisplayed()
            rule.onNodeWithContentDescription("启用阅读笔记 99").performClick()
            assertEquals(book.tasks.last().id to true, toggled)
            rule.onNodeWithText("任务详情").assertDoesNotExist()
        }
    }

    @Test fun waitingAndRunningTrialsHaveSeparateActionsEvenWhenTheScheduleIsOff() {
        val waiting = task(2).copy(enabled = false, pendingTrial = "trial-1")
        val state = mutableStateOf(TaskBook(listOf(waiting)))
        render(scale = 1.35f, content = { TaskCenter(state.value, false, null, null, {}, controls) }) { activity ->
            rule.onNodeWithText(waiting.name).performClick()
            rule.onNodeWithText(activity.getString(R.string.task_stop_pending)).performScrollTo().performClick()
            assertEquals(waiting, stopped)
            val running = waiting.copy(activeToken = waiting.pendingTrial, pendingTrial = null, status = ScheduledStatus.RUNNING)
            rule.runOnIdle { state.value = TaskBook(listOf(running)) }
            rule.onNodeWithText(activity.getString(R.string.task_stop_running)).performScrollTo().performClick()
            assertEquals(running, stopped)
            rule.onNodeWithText(activity.getString(R.string.task_stop_pending)).assertDoesNotExist()
        }
    }

    @Test fun changingRunUpdatesTheOpenDetailAndDeletingItRestoresTheDirectory() {
        val state = mutableStateOf(TaskBook(listOf(task(0))))
        render(dark = true, content = { TaskCenter(state.value, false, null, null, {}, controls) }) { activity ->
            rule.onNodeWithText("早间简报").performClick()
            rule.onNodeWithText(activity.getString(R.string.automation_trial)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.task_stop_pause)).performClick()
            assertEquals(state.value.tasks.single(), stopped)
            capture("task-stop-zh.png")
            rule.onNodeWithText("编辑任务").assertIsNotEnabled()
            val finished = state.value.tasks.single().copy(status = ScheduledStatus.COMPLETE,
                activeToken = null, enabled = false, summary = "简报已生成")
            rule.runOnIdle { state.value = TaskBook(listOf(finished)) }
            rule.onNodeWithText("已完成").assertIsDisplayed()
            rule.onNodeWithText("简报已生成").assertIsDisplayed()
            rule.onNodeWithText("编辑任务").performClick()
            assertEquals(finished.id, edited)
            rule.runOnIdle { state.value = TaskBook() }
            rule.onNodeWithText("任务详情").assertDoesNotExist()
            rule.onNodeWithText("每周计划").performClick()
            assertEquals(TaskPreset.WEEKLY, opened)
        }
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun largeTextKeepsSearchAndClearReachable() {
        val book = TaskBook(listOf(task(1), task(2), task(3)))
        render(1.6f, true, { TaskCenter(book, false, null, null, {}, controls) }) {
            rule.onNode(hasSetTextAction()).performTextInput("不可匹配的关键词")
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("清除筛选"))
            rule.onNodeWithText("清除筛选").performClick()
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("项目进度汇总"))
            rule.onNodeWithText("项目进度汇总").assertIsDisplayed()
            capture("tasks-large-dark.png")
        }
    }

    private fun captureArchive(name: String) {
        val folder = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(folder, name).outputStream().use {
            check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun archiveGroupsSameDayAndKeepsActionsSeparate() {
        val clock = java.time.LocalDate.now().atTime(15, 20).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val key = TaskArchiveKey(task(1).id, "项目进度汇总", clock, true)
        val summary = "已完成 **3 项测试**，构建产物已上传。"
        val rows = listOf(
            TaskArchiveItem(4, "recent", key, summary, status = "COMPLETE", changed = true),
            TaskArchiveItem(3, "retry", key.copy(startedAt = clock - 3600000), "构建超时，请检查运行日志。", status = "FAILED", opened = true),
            TaskArchiveItem(2, "report", key.copy(startedAt = clock - 7200000), "构建报告\n" + "检查通知、搜索与归档预览。\n".repeat(6), status = "COMPLETE"),
        )
        var deleted: String? = null
        var followed: String? = null
        render(content = {
            TaskArchiveSheet({ _, _, _, _ -> TaskArchivePage(rows, null) }, key.taskId, key.name, true,
                { fail("unexpected preview") }, {}, null, onFollowUp = { followed = it }, onDeleteItem = { deleted = it })
        }) { activity ->
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            text(R.string.task_date_today).assertIsDisplayed()
            rule.onNodeWithText("已完成 3 项测试，构建产物已上传。").assertIsDisplayed()
            text(R.string.task_timeline_changed_badge).assertIsDisplayed()
            captureArchive("task-timeline-light.png")
            rule.onAllNodesWithText(activity.getString(R.string.task_timeline_filter_promoted)).onFirst().performClick()
            text(R.string.task_timeline_changed_badge).assertDoesNotExist()
            text(R.string.task_center_failed).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.item_actions, key.name)).performClick()
            text(R.string.task_timeline_delete_item).performClick()
            text(R.string.task_timeline_delete_confirm).assertIsDisplayed()
            text(R.string.cancel).performClick()
            assertNull(deleted)
            text(R.string.task_timeline_filter_all).performClick()
            text(R.string.chat_nav_expand_message).performScrollTo().performClick()
            text(R.string.chat_nav_collapse_message).performScrollTo().performClick()
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            rule.onAllNodesWithText(activity.getString(R.string.task_timeline_follow_up)).onFirst().performClick()
            assertEquals("recent", followed)
        }
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun archiveLargeTextKeepsLongNamesAndActionsReachable() {
        // The modal sheet creates its own window with the system density.
        RuntimeEnvironment.setFontScale(1.6f)
        val clock = java.time.LocalDate.now().atTime(10, 15).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val key = TaskArchiveKey(task(1).id, "安卓客户端每周构建结果与进度汇总", clock, true)
        val item = TaskArchiveItem(1, "build", key, "上传构建产物失败，请检查网络连接后重试。", status = "FAILED",
            changed = true, opened = true)
        var deleted: String? = null
        render(1.6f, true, {
            TaskArchiveSheet({ _, _, _, _ -> TaskArchivePage(listOf(item), null) }, null, null, false,
                { fail("unexpected preview") }, {}, null, onDeleteItem = { deleted = it })
        }, style = UiStyle.MATERIAL3) { activity ->
            rule.onNodeWithText(key.name).assertIsDisplayed().assertHeightIsAtLeast(30.dp)
            rule.onNodeWithText(activity.getString(R.string.task_center_failed)).assertIsDisplayed()
            captureArchive("task-timeline-dark-large.png")
            rule.onNodeWithContentDescription(activity.getString(R.string.item_actions, key.name)).performClick()
            rule.onNodeWithText(activity.getString(R.string.task_timeline_delete_item)).performClick()
            rule.onNodeWithText(activity.getString(R.string.automation_delete)).performClick()
            assertEquals("build", deleted)
            rule.onNodeWithText(key.name).assertDoesNotExist()
        }
    }

    @Test fun archiveDirectoryFiltersByNameAndOpensOneOccurrenceFromTheSelectedChannel() {
        val clock = 1797206400000L
        val channels = (0..22).map { val t = task(it); TaskChannelPreview(t.id, t.name, 3, clock) }
        val wanted = channels[1]
        val examples = listOf("已核对本周交付清单，三项完成，一项等待验收。", "已补齐离线搜索记录，明天继续复查导出功能。", "已整理本周归档，补充了两条使用说明。")
        val read: ReadTaskArchive = { id, only, query, _ ->
            assertEquals(wanted.id, id)
            assertTrue(only)
            TaskArchivePage(examples.mapIndexed { i, example ->
                TaskArchiveItem(8L - i, "session-$i", TaskArchiveKey(wanted.id, wanted.title, clock - i * 86400000L, true), example)
            }.filter { it.excerpt.contains(query) }, null)
        }
        var dismissed = false
        render(dark = true, content = {
            TaskArchiveSheet(read, null, null, true, { result = it }, { dismissed = true }, null, channels)
        }) {
            captureArchive("task-channels-zh.png")
            rule.onNode(hasSetTextAction()).performTextInput("进度")
            rule.onNodeWithText(wanted.title).performClick()
            rule.onNodeWithText(examples[0]).assertIsDisplayed()
            captureArchive("task-archive-zh.png")
            rule.onNode(hasSetTextAction()).performTextInput("离线")
            rule.mainClock.advanceTimeBy(350)
            rule.onNodeWithText(examples[0]).assertDoesNotExist()
            rule.onNodeWithText(examples[1]).performClick()
            assertTrue(dismissed)
            assertEquals("session-1", result)
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun archiveRetainsTheFirstPageWhenRetryingAndLoadsTheNextResultAtLargeType() {
        val item = TaskArchiveItem(2L, "first", TaskArchiveKey(task(2).id, "Weekly", 1797206400000L, false), "Plan")
        var fail = true
        val read: ReadTaskArchive = { _, _, _, cursor ->
            if (cursor == null) TaskArchivePage(listOf(item), 2L)
            else if (fail) { fail = false; error("fixture") }
            else TaskArchivePage(listOf(item.copy(seq = 1L, sessionId = "second", excerpt = "Done")), null)
        }
        render(scale = 1.4f, style = UiStyle.MATERIAL3, content = {
            TaskArchiveSheet(read, null, null, false, { result = it }, {}, null)
        }) { activity ->
            fun tap(label: String) {
                rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
                rule.onNodeWithText(label).performClick()
            }
            tap(activity.getString(R.string.task_archive_more))
            rule.onNodeWithText("Plan").assertExists()
            tap(activity.getString(R.string.task_archive_retry))
            tap("Done")
            assertEquals("second", result)
        }
    }

    @Test fun customTaskToolsCanBeEditedCancelledAndSavedWithinTheTask() {
        val choices = AutomationChoices(ProviderCatalog(listOf(ConfiguredProvider(
            ProviderConnection("local", "本地", "https://example.invalid/v1"), listOf(EnabledModel("Atlas")))),
            ModelBindings(ModelRef("local", "Atlas"))), emptyList())
        var saved: ScheduledTask? = null
        render(dark = true, content = { AutomationEditor({ choices }, task(2), false, null, {}, { saved = it }) }) { activity ->
            fun tap(id: Int) = rule.onNodeWithText(activity.getString(id)).performScrollTo().performClick()
            fun option(id: Int) = rule.onNode(hasText(activity.getString(id)) and hasAnyAncestor(isDialog()))
            tap(R.string.task_tools_title)
            option(R.string.task_tools_only).performClick()
            option(R.string.task_tools_custom).performClick()
            option(R.string.task_tools_read).performScrollTo().performClick()
            System.getenv("THETA_UI_EVIDENCE")?.let { root ->
                File(root, "task-scope-zh.png").outputStream().use {
                    check(rule.modalCaptureTarget().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            option(R.string.task_tools_confirm).performClick()
            assertNull(saved)
            tap(R.string.task_tools_title)
            option(R.string.task_tools_none).performClick()
            rule.onNode(hasContentDescription(activity.getString(R.string.close)) and hasAnyAncestor(isDialog())).performClick()
            tap(R.string.task_archive_channel)
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().performClick()
            assertEquals(true, saved?.channel)
            assertEquals(setOf(TaskToolGroup.WEB, TaskToolGroup.FILE_READ), saved?.toolScope?.groups)
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun narrowTaskToolsHaveReachableActionsAndScrollToLastGroup() {
        var saved: TaskToolScope? = null
        render(scale = 1.4f, content = { TaskToolSheet(TaskToolScope(), {}, { saved = it }) }) { activity ->
            fun item(id: Int) = rule.onNodeWithText(activity.getString(id))
            item(R.string.task_tools_custom).performScrollTo().performClick()
            item(R.string.task_tools_root).performScrollTo().performClick()
            item(R.string.task_tools_confirm).assertIsDisplayed().performClick()
            assertEquals(setOf(TaskToolGroup.ROOT), saved?.groups)
        }
    }

    @Test fun scheduledModelPickerCanFollowDefaultAndResetUnsupportedReasoning() {
        val choices = AutomationChoices(ProviderCatalog(listOf(ConfiguredProvider(
            ProviderConnection("local", "本地", "https://example.invalid/v1"), listOf(
                EnabledModel("Atlas", reasoningLevels = listOf("low", "medium", "high")),
                EnabledModel("River", reasoningLevels = listOf("low", "high"))))),
            ModelBindings(ModelRef("local", "Atlas"))), emptyList())
        var saved: ScheduledTask? = null
        render(dark = true, content = { AutomationEditor({ choices }, task(2), false, null, {}, { saved = it }) }) { activity ->
            rule.onNodeWithText("绑定模型").performScrollTo().performClick()
            val follow = activity.getString(R.string.task_route_follow)
            rule.onNodeWithText(follow).performClick()
            rule.chooseSetting("推理强度", "中")
            val save = rule.onNodeWithTag(AutomationUiKeys.SAVE)
            save.performScrollTo().performClick()
            assertTrue(saved!!.followDefault)
            assertEquals("medium", saved!!.reasoning)
            rule.onNodeWithText(follow).performScrollTo()
            capture("task-model-zh-dark.png")
            rule.onNodeWithText(follow).performClick()
            rule.onNodeWithText("River").performClick()
            rule.onNodeWithText("中").assertDoesNotExist()
            save.performScrollTo().performClick()
            assertFalse(saved!!.followDefault)
            assertEquals(ModelRef("local", "River"), saved!!.model)
            assertEquals(QuickModelChoice.CONFIGURED, saved!!.reasoning)
            rule.chooseSetting("推理强度", "模型默认")
            save.performScrollTo().performClick()
            assertNull(saved!!.reasoning)
        }
    }

    @Test fun historyShowsTheSelectedToolsEvenWhenTheCurrentTaskHasChanged() {
        val run = TaskRun(1797206400000L, 1797206404800L, true, ScheduledStatus.COMPLETE, "original", "Atlas",
            "Asia/Shanghai", "", toolScope = TaskToolScope(setOf(TaskToolGroup.FILE_READ, TaskToolGroup.WEB)))
        render(dark = true, content = { TaskHistory(task(2).copy(runs = listOf(run)), {}, {}) }) { activity ->
            val read = activity.getString(R.string.task_tools_read)
            val web = activity.getString(R.string.task_tools_web)
            val label = activity.getString(R.string.task_center_run_info, web, read)
            rule.onNodeWithText(label).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.task_history_search)).performClick()
            rule.onNode(hasSetTextAction()).performTextInput("$read $web")
            rule.onNodeWithText(label).assertIsDisplayed()
        }
    }

    @Test fun historySearchMatchesProviderEffortAndTheModelRequestedAtTheTime() {
        val run = TaskRun(1797206400000L, 1797206404800L, true, ScheduledStatus.COMPLETE, "original", "Atlas",
            "Asia/Shanghai", "进度已保存", requested = TaskRunModel("本地", "Atlas", "medium"),
            toolScope = TaskToolScope.WEB_ONLY)
        val changed = task(2).copy(model = ModelRef("new", "River"), runs = listOf(run))
        render(dark = true, content = { TaskHistory(changed, { result = it }, {}) }) { activity ->
            rule.onNodeWithContentDescription(activity.getString(R.string.task_history_search)).performClick()
            rule.onNode(hasSetTextAction()).performTextInput("本地 中 Atlas 联网")
            rule.onNodeWithText("进度已保存").assertIsDisplayed()
            capture("task-model-history.png")
            rule.onNode(hasSetTextAction()).performTextReplacement("River")
            rule.onNodeWithText("进度已保存").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextReplacement("medium")
            rule.onNodeWithText(activity.getString(R.string.automation_result)).performClick()
            assertEquals("original", result)
        }
    }

    @Test fun templateRequiresSavingAndCannotBindDisabledOrImageOnlyProviders() {
        val off = ProviderConnection("off", "停用", "https://example.invalid/v1", enabled = false)
        val choices = AutomationChoices(ProviderCatalog(listOf(
            ConfiguredProvider(off, listOf(EnabledModel("ghost"))),
            ConfiguredProvider(off.copy(providerId = "on", enabled = true, displayName = "本地"),
                listOf(EnabledModel("art", chat = false, image = true)) + List(12) { EnabledModel("atlas-$it") })
        ), ModelBindings(ModelRef("off", "ghost"))), List(10) { "role-$it" to "助手 $it" })
        var saved: ScheduledTask? = null
        render(content = { AutomationEditor({ choices }, null, false, null, {}, { saved = it }, TaskPreset.WEEKLY) }) {
            rule.onNodeWithText("每周计划").assertExists()
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("绑定模型").performScrollTo().performClick()
            rule.onNodeWithText("ghost").assertDoesNotExist()
            rule.onNodeWithText("art").assertDoesNotExist()
            rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("atlas-11")
            rule.onAllNodesWithText("atlas-11").onLast().performClick()
            rule.onNodeWithText("绑定人设").performScrollTo().performClick()
            rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("助手 8")
            rule.onAllNodesWithText("助手 8").onLast().performClick()
            assertNull(saved)
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().performClick()
            assertEquals(ModelRef("on", "atlas-11"), saved?.model)
            assertEquals("role-8", saved?.personaId)
            assertEquals(ScheduleKind.WEEKLY, saved?.schedule?.kind)
            assertEquals(1, saved?.schedule?.weekday)
        }
    }

    @Test fun materialRestoresTheVisibleRowAfterOpeningAnOffscreenTask() {
        val book = TaskBook(List(100, ::task))
        render(style = UiStyle.MATERIAL3, content = { TaskCenter(book, false, null, null, {}, controls) }) {
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(78)
            rule.onNodeWithText("阅读笔记 77").assertIsDisplayed().performClick()
            rule.onNodeWithText("任务详情").assertIsDisplayed()
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithText("阅读笔记 77").assertIsDisplayed()
            rule.onNodeWithText("早间简报").assertDoesNotExist()
        }
    }

    @Test fun expiredOnceTaskBlocksEnablingInBothSurfaces() {
        val row = task(3).copy(enabled = false, schedule = TaskSchedule(ScheduleKind.ONCE, "UTC", "09:00", "2001-01-01"))
        render(content = { TaskCenter(TaskBook(listOf(row)), false, null, null, {}, controls) }) { activity ->
            rule.onNodeWithContentDescription("启用阅读笔记 3").assertIsNotEnabled()
            rule.onNodeWithText(row.name).performClick()
            rule.onNodeWithText(activity.getString(R.string.task_center_expired)).assertIsDisplayed()
            rule.onNodeWithText("启用").assertIsNotEnabled()
            rule.onNodeWithText("编辑任务").assertIsEnabled()
        }
    }

    @Test fun historyShowsTheWinningSourceAndActualDelayWithoutGuessingForOlderRuns() {
        val at = 1797206400000L
        val run = TaskRun(at, at + 4000, false, ScheduledStatus.COMPLETE, null, "Atlas", "Asia/Shanghai",
            "已整理四项进展。", dispatch = TaskDispatch(at - 63000L, true))
        val rows = listOf(run, run.copy(startedAt = at - 86400000L, finishedAt = null,
            status = ScheduledStatus.MISSED, preview = "", dispatch = TaskDispatch(at - 87000000L, false)),
            run.copy(dispatch = null))
        render(dark = true, content = { TaskHistory(task(2).copy(runs = rows), {}, {}) }) { activity ->
            rule.onNodeWithText("闹钟唤醒 · 延迟 1 分 3 秒").assertIsDisplayed()
            rule.onNodeWithText("后台调度 · 延迟 10 分 0 秒").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.task_trigger_plan, dispatchTime(at - 63000, "Asia/Shanghai"))).assertIsDisplayed()
            capture("task-dispatch-zh.png")
            rule.onNodeWithContentDescription(activity.getString(R.string.task_history_search)).performClick()
            rule.onNodeWithText("闹钟唤醒").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("ATLas 07:58:57 四项")
            rule.onNodeWithText("已整理四项进展。").assertIsDisplayed()
            rule.onNodeWithText("后台调度 · 延迟 10 分 0 秒").assertDoesNotExist()
            capture("task-dispatch-search.png")
            rule.onNodeWithText("后台调度").performClick()
            rule.onNodeWithText(activity.getString(R.string.task_history_none)).assertExists()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_search_clear)).performClick()
            rule.onNodeWithText("后台调度 · 延迟 10 分 0 秒").assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.close)).performClick()
            rule.onNodeWithText("闹钟唤醒 · 延迟 1 分 3 秒").assertIsDisplayed()
        }
    }

    @Test fun scheduledResultPreviewKeepsEmphasisAndCodeWithoutAddingLinkActions() {
        val preview = formatTaskPreview("Local test reply from **qwen3:8b**. [Details](https://example.org) `x_1`")
        assertEquals("Local test reply from qwen3:8b. Details x_1", preview.text)
        assertTrue(preview.spanStyles.any { it.item.fontWeight == androidx.compose.ui.text.font.FontWeight.SemiBold })
        assertTrue(preview.getLinkAnnotations(0, preview.length).isEmpty())
        assertEquals("---", formatTaskPreview("---").text)
    }

    @Test fun historyFiltersOpenTheSpecificOlderSessionAndDoNotClaimAnActiveScheduleIsPaused() {
        val run = TaskRun(1797206400000L, 1797206404800L, true, ScheduledStatus.FAILED, "first", "Atlas",
            "Asia/Shanghai", "需要检查模型是否可用。")
        val active = task(1).copy(enabled = true, runs = listOf(run, run.copy(status = ScheduledStatus.COMPLETE,
            sessionId = "second", trial = false, preview = "已整理四项进展。", report = TaskReport(false, "项目状态与上周一致。"))))
        render(dark = true, content = { TaskCenter(TaskBook(listOf(active)), false, null, null, {}, controls) }) { activity ->
            rule.onNodeWithText(active.name).performClick()
            rule.onNodeWithText(activity.getString(R.string.automation_failed)).assertDoesNotExist()
            rule.onNodeWithText("运行记录").performScrollTo().performClick()
            rule.onAllNodesWithText("Atlas · 4 秒").assertCountEquals(2)
            rule.onNodeWithText("手动试跑").assertIsDisplayed()
            rule.onNodeWithText("计划执行").assertIsDisplayed()
            rule.onNodeWithText("模型报告无重要变化").assertExists()
            capture("notebook-history.png")
            capture("tasks-history.png")
            rule.onAllNodesWithText("查看结果会话").onLast().performClick()
            assertEquals("second", result)
            rule.onNodeWithText("需处理").performClick()
            rule.onNodeWithText("计划执行").assertDoesNotExist()
            rule.onNodeWithText("查看结果会话").performClick()
            assertEquals("first", result)
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithText("任务详情").assertExists()
        }
    }

    @Test fun newTaskOpensEvenWhenFilteredOutAndReturningKeepsTheSearch() {
        val before = TaskBook(listOf(task(1)))
        val added = task(2)
        val state = mutableStateOf(before)
        val created = mutableStateOf<String?>(null)
        render(content = { TaskCenter(state.value, false, null, null, {}, controls,
            createdId = created.value, onCreatedShown = { created.value = null }) }) {
            rule.onNode(hasSetTextAction()).performTextInput("Aurora")
            rule.runOnIdle { created.value = added.id }
            rule.waitForIdle()
            rule.runOnIdle { state.value = TaskBook(before.tasks + added) }
            rule.onNodeWithText("任务详情").assertIsDisplayed()
            rule.onNodeWithText("每周计划").assertIsDisplayed()
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithText("每周计划").assertDoesNotExist()
            rule.onNode(hasSetTextAction() and hasText("Aurora")).assertExists()
            assertNull(created.value)
        }
    }

    @Test fun editingAnExistingSchedulePreservesItsLatePolicyUntilChanged() {
        val choices = AutomationChoices(ProviderCatalog(listOf(ConfiguredProvider(
            ProviderConnection("local", "本地", "https://example.invalid/v1"), listOf(EnabledModel("Atlas")))),
            ModelBindings(ModelRef("local", "Atlas"))), emptyList())
        var saved: ScheduledTask? = null
        val source = task(2)
        render(content = { AutomationEditor({ choices }, source, false, null, {}, { saved = it }) }) {
            rule.onNodeWithText("不限时补跑一次").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("免打扰时段").performScrollTo().performClick()
            rule.onNodeWithText("23:00").assertExists()
            rule.onNodeWithText("07:30").assertExists()
            rule.onNodeWithText("错过计划时").performScrollTo().performClick()
            rule.onNodeWithText("限时补跑一次").performClick()
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(AutomationUiKeys.WINDOW)))
            field.performScrollTo().performTextReplacement("4")
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().assertIsNotEnabled()
            field.performScrollTo().performTextReplacement("60")
            rule.onNodeWithText("免打扰时段").performScrollTo()
            capture("tasks-timing.png")
            rule.onNodeWithTag(AutomationUiKeys.SAVE).performScrollTo().performClick()
            assertEquals(60, saved?.schedule?.catchUpMinutes)
            assertEquals("23:00", saved?.schedule?.quiet?.start?.toString())
            assertEquals("07:30", saved?.schedule?.quiet?.end?.toString())
        }
    }

    @Test fun editorValidatesScheduleAndSavesThePreviewedRule() {
        val choices = AutomationChoices(ProviderCatalog(listOf(ConfiguredProvider(
            ProviderConnection("local", "本地", "https://example.invalid/v1"), listOf(EnabledModel("Atlas")))),
            ModelBindings(ModelRef("local", "Atlas"))), emptyList())
        var saved: ScheduledTask? = null
        render(content = { AutomationEditor({ choices }, task(2), false, null, {}, { saved = it }) }) {
            val save = rule.onNodeWithTag(AutomationUiKeys.SAVE)
            rule.onNodeWithText("星期一").performScrollTo().performClick()
            save.performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("星期三").performScrollTo().performClick()
            rule.onNodeWithText("星期五").performScrollTo().performClick()
            capture("tasks-weekdays.png")
            save.performScrollTo().performClick()
            assertEquals(setOf(3, 5), saved?.schedule?.weekdays)
            rule.onNodeWithText("每周").performScrollTo().performClick()
            rule.onNodeWithText("固定间隔").performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(AutomationUiKeys.INTERVAL))).performScrollTo().performTextReplacement("2")
            save.performScrollTo().assertIsNotEnabled()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(AutomationUiKeys.INTERVAL))).performScrollTo().performTextReplacement("45")
            save.performScrollTo().performClick()
            assertEquals(45, saved?.schedule?.intervalMinutes)
            rule.onNodeWithText("固定间隔").performScrollTo().performClick()
            rule.onNodeWithText("Cron").performClick()
            val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(AutomationUiKeys.CRON)))
            field.performScrollTo().performTextReplacement("0 9 31 2 *")
            save.performScrollTo().assertIsNotEnabled()
            field.performScrollTo().performTextReplacement("30 8 * * 1-5")
            rule.onNodeWithText("查看时区与夏令时规则").performScrollTo()
            capture("tasks-cron.png")
            rule.onNodeWithText("结果通知").performScrollTo().performClick()
            rule.onNodeWithText("仅结果变化时").performClick()
            save.performScrollTo().performClick()
            assertEquals(ScheduleKind.CRON, saved?.schedule?.kind)
            assertEquals("30 8 * * 1-5", saved?.schedule?.cron)
            assertEquals(TaskDelivery.CHANGED, saved?.delivery)
            rule.onNodeWithText("结果通知").performScrollTo().performClick()
            rule.onNodeWithText("仅重要变化时").performClick()
            save.performScrollTo().assertIsEnabled()
            capture("notebook-notifications.png")
            save.performClick()
            assertEquals(TaskDelivery.IMPORTANT, saved?.delivery)
        }
    }
}
