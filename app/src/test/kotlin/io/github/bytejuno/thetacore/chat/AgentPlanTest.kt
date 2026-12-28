package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentPlanTest {
    private fun row(status: String, title: String = "task", note: String = "", child: Boolean = false) = buildJsonObject {
        put("title", title); put("status", status); put("note", note); put("child", child)
    }
    private fun plan(vararg items: JsonObject) = buildJsonObject { put("items", JsonArray(items.toList())) }

    @Test fun groupsAreDerivedAndReportsCannotExecuteTasks() = runBlocking<Unit> {
        val args = plan(row("pending"), row("completed", "Build", "APK", true), row("in_progress", "Test", child = true),
            row("skipped", "Publish", "Not requested"), row("blocked", "Review", "Awaiting approval"))
        val parsed = requireNotNull(parseAgentPlan(args))
        assertEquals(PlanStatus.IN_PROGRESS, parsed.items.first().status)
        assertEquals("APK", parsed.items[1].note)
        val tool = AgentPlanTool()
        fun env(unattended: Boolean) = ToolEnv("run", "session", "id", unattended, { _, _ -> error("no progress") })
        val report = tool.call(args, env(false))
        assertFalse(report.isError)
        assertEquals(ToolEffect.NONE, report.effect)
        assertTrue(tool.call(args, env(true)).isError)
        assertTrue(tool.call(plan(row("completed")), env(false)).isError)
    }

    @Test fun invalidOrAmbiguousSnapshotsAreRejectedInFull() {
        val pending = row("pending")
        for (args in listOf(plan(), plan(row("pending", child = true)), plan(row("in_progress"), row("in_progress")),
            plan(row("completed", note = "ok"), row("pending", child = true)), plan(row("unknown")),
            plan(pending, row("blocked")), plan(row("skipped", note = "  ")), plan(row("completed", note = "a".repeat(241))),
            plan(row("pending", "x".repeat(121))), plan(row("pending", "a\nb")), plan(row("pending", "\u202eabc")),
            plan(JsonObject(pending + ("child" to JsonPrimitive("false")))), plan(*Array(25) { pending }),
            JsonObject(plan(pending) + ("session" to JsonPrimitive("another"))))) assertNull(args.toString(), parseAgentPlan(args))
        assertEquals(24, parseAgentPlan(plan(*Array(24) { pending }))?.items?.size)
    }
}
