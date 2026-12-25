package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

class ScheduledTaskManageToolTest {
    @get:Rule val temp = TemporaryFolder()

    private class RecordingScheduler : TaskScheduler {
        val enqueued = mutableListOf<Triple<String, String, Boolean>>()
        val cancelled = mutableListOf<String>()
        override suspend fun enqueue(task: ScheduledTask, token: String, at: Long, trial: Boolean) {
            enqueued += Triple(task.id, token, trial)
        }
        override suspend fun cancelTrial(id: String, token: String) = Unit
        override suspend fun cancel(id: String) { cancelled += id }
    }

    private fun env(unattended: Boolean = false) = ToolEnv("run", "session", "call", unattended, { _, _ -> })

    private fun setup(model: ModelRef? = ModelRef("p", "m")): Pair<ScheduledTaskManageTool, RecordingScheduler> {
        val scheduler = RecordingScheduler()
        val tasks = ScheduledTasks(ScheduledTaskStore(temp.newFolder()), scheduler) { 1_700_000_000_000L }
        val tool = ScheduledTaskManageTool(
            tasks = tasks,
            defaultModel = { model },
            defaultZone = { ZoneId.of("Asia/Shanghai") },
            now = { 1_700_000_000_000L },
        )
        return tool to scheduler
    }

    @Test fun createListUpdateRunNowAndDeleteWorkEndToEnd() = runBlocking {
        val (tool, scheduler) = setup()

        val created = tool.call(
            buildJsonObject {
                put("action", "create")
                put("name", "Daily bond check")
                put("prompt", "Open broker app and remind user about new bonds")
                put("trigger_kind", "weekdays")
                put("hour", 10)
                put("minute", 0)
                put("allow_gui", true)
                put("delivery", "important")
            },
            env(),
        )
        assertFalse(created.isError)
        assertEquals(ToolEffect.APPLIED, created.effect)
        val taskJson = (created.structured as JsonObject).getValue("task").jsonObject
        val id = taskJson.getValue("id").jsonPrimitive.content
        val groups = taskJson.getValue("toolGroups").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertTrue(TaskToolGroup.SCREEN_READ.name in groups)
        assertTrue(TaskToolGroup.SCREEN_INPUT.name in groups)
        assertTrue(TaskToolGroup.DEVICE_ACTION.name in groups)
        assertEquals(TaskDelivery.IMPORTANT.name, taskJson.getValue("delivery").jsonPrimitive.content)

        val listed = tool.call(buildJsonObject { put("action", "list") }, env())
        assertEquals(ToolEffect.NONE, listed.effect)
        assertEquals(1, (listed.structured as JsonObject).getValue("count").jsonPrimitive.int)

        val updated = tool.call(
            buildJsonObject {
                put("action", "update")
                put("task_id", id)
                put("name", "Updated bond check")
                put("allow_gui", false)
                put("hour", 9)
                put("minute", 30)
            },
            env(),
        )
        assertFalse(updated.isError)
        val updatedTask = (updated.structured as JsonObject).getValue("task").jsonObject
        assertEquals("Updated bond check", updatedTask.getValue("name").jsonPrimitive.content)
        val updatedGroups = updatedTask.getValue("toolGroups").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertFalse(TaskToolGroup.SCREEN_INPUT.name in updatedGroups)
        assertTrue(TaskToolGroup.WEB.name in updatedGroups)

        val paused = tool.call(
            buildJsonObject {
                put("action", "update")
                put("task_id", id)
                put("enabled", false)
            },
            env(),
        )
        assertFalse(paused.isError)
        assertFalse((paused.structured as JsonObject).getValue("task").jsonObject.getValue("enabled").jsonPrimitive.boolean)

        val trial = tool.call(buildJsonObject { put("action", "run_now"); put("task_id", id) }, env())
        assertFalse(trial.isError)
        assertTrue(scheduler.enqueued.any { it.first == id && it.third })

        val deleted = tool.call(buildJsonObject { put("action", "delete"); put("task_id", id) }, env())
        assertFalse(deleted.isError)
        assertEquals(ToolEffect.APPLIED, deleted.effect)
        val afterDelete = tool.call(buildJsonObject { put("action", "list") }, env())
        assertEquals(0, (afterDelete.structured as JsonObject).getValue("count").jsonPrimitive.int)
    }

    @Test fun createOnceWithDelayAndMissingModelBehavior() = runBlocking {
        val (tool, _) = setup()
        val once = tool.call(
            buildJsonObject {
                put("action", "create")
                put("name", "One-shot check")
                put("prompt", "Check status")
                put("trigger_kind", "once")
                put("delay_minutes", 30)
            },
            env(),
        )
        assertFalse(once.isError)
        val schedule = (once.structured as JsonObject).getValue("task").jsonObject.getValue("schedule").jsonObject
        assertEquals(ScheduleKind.ONCE.name, schedule.getValue("kind").jsonPrimitive.content)

        val (noModelTool, _) = setup(model = null)
        val missing = noModelTool.call(
            buildJsonObject {
                put("action", "create")
                put("name", "No model")
                put("prompt", "Do something")
                put("trigger_kind", "daily")
                put("hour", 8)
            },
            env(),
        )
        assertTrue(missing.isError)
        assertEquals(ToolEffect.NONE, missing.effect)
        assertEquals("NO_MODEL", (missing.structured as JsonObject).getValue("code").jsonPrimitive.content)
    }

    @Test fun unattendedRunsCannotAccessOrInvokeScheduledTaskManagement() = runBlocking {
        val (tool, _) = setup()
        val rejected = tool.call(buildJsonObject { put("action", "list") }, env(unattended = true))
        assertTrue(rejected.isError)
        assertEquals(ToolEffect.NONE, rejected.effect)

        val def = FrozenDefinition(
            SCHEDULED_TASKS_KEY,
            "host_scheduled_tasks",
            "scheduled_tasks",
            "Manage scheduled tasks",
            "{}",
            Risk.WRITE,
            Source.FIRST_PARTY,
            "host",
            "1",
            1,
            false,
            "scheduled-tasks",
            false,
            null,
        )
        assertFalse(TaskToolScope().allows(def))
        assertFalse(TaskToolScope(TaskToolGroup.entries.toSet()).allows(def))
    }

    @Test fun createAndUpdateSupportGroupBindingReuseAndGuardrails() = runBlocking {
        val scheduler = RecordingScheduler()
        val tasks = ScheduledTasks(ScheduledTaskStore(temp.newFolder()), scheduler) { 1_700_000_000_000L }
        val tool = ScheduledTaskManageTool(
            tasks = tasks,
            defaultModel = { ModelRef("p", "m") },
            defaultZone = { ZoneId.of("Asia/Shanghai") },
            now = { 1_700_000_000_000L },
            validateGroup = { it == "group-1" },
        )
        val badGroup = tool.call(
            buildJsonObject {
                put("action", "create")
                put("name", "Bad")
                put("prompt", "Check")
                put("trigger_kind", "daily")
                put("hour", 8)
                put("group_id", "missing")
            },
            env(),
        )
        assertTrue(badGroup.isError)
        assertEquals("INVALID_GROUP", (badGroup.structured as JsonObject).getValue("code").jsonPrimitive.content)

        val ok = tool.call(
            buildJsonObject {
                put("action", "create")
                put("name", "Morning Brief")
                put("prompt", "Summarize")
                put("trigger_kind", "daily")
                put("hour", 8)
                put("group_id", "group-1")
                put("retention_limit", 10)
                put("reuse_session", false)
                put("skip_unchanged_archive", true)
            },
            env(),
        )
        assertFalse(ok.isError)
        val taskJson = (ok.structured as JsonObject).getValue("task").jsonObject
        assertEquals("group-1", taskJson.getValue("groupId").jsonPrimitive.content)
        assertTrue(taskJson.getValue("showInSidebar").jsonPrimitive.boolean)
        assertEquals(10, taskJson.getValue("retentionLimit").jsonPrimitive.int)
        assertFalse(taskJson.getValue("reuseSession").jsonPrimitive.boolean)
        assertTrue(taskJson.getValue("skipUnchangedArchive").jsonPrimitive.boolean)
    }
}
