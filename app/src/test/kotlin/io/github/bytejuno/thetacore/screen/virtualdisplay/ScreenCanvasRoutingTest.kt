package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenCanvasRoutingTest {
    private class FakeTransport : VirtualDisplayTransport, VirtualDisplayConnection {
        override var ready = true
        var opens = 0
        val commands = mutableListOf<String>()
        override suspend fun open(): VirtualDisplayConnection { opens++; return this }
        override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject {
            commands += command.operation
            return buildJsonObject {
                put("ok", true)
                if (command.operation == "create") put("displayId", 11)
            }
        }
        override fun requestStop() = Unit
        override suspend fun close() = Unit
    }

    private fun env(runId: String = "run-1", unattended: Boolean = false) =
        ToolEnv(runId, "session", "call", unattended, { _, _ -> })

    @Test fun decideCanvasRouteRespectsExplicitOverridesMainOnlyAndForegroundApps() {
        assertFalse(decideCanvasRoute(true, RequestedDisplay.MAIN, null, null, null, "io.test.theta").useVirtual)
        assertEquals("requested_main", decideCanvasRoute(true, RequestedDisplay.MAIN, null, null, null, "io.test.theta").reason)

        assertFalse(decideCanvasRoute(true, RequestedDisplay.AUTO, null, "io.test.theta", null, "io.test.theta").useVirtual)
        assertEquals("main_only_package", decideCanvasRoute(true, RequestedDisplay.VIRTUAL, null, "com.android.systemui", null, "io.test.theta").reason)

        val alreadyMain = decideCanvasRoute(true, RequestedDisplay.AUTO, null, "com.example.broker", "com.example.broker", "io.test.theta")
        assertFalse(alreadyMain.useVirtual)
        assertEquals("already_on_main", alreadyMain.reason)

        val stickyMain = decideCanvasRoute(true, RequestedDisplay.AUTO, RequestedDisplay.MAIN, null, null, "io.test.theta")
        assertFalse(stickyMain.useVirtual)
        assertEquals("sticky_main", stickyMain.reason)

        assertTrue(decideCanvasRoute(true, RequestedDisplay.VIRTUAL, RequestedDisplay.MAIN, "com.example.broker", "com.example.broker", "io.test.theta").useVirtual)
        assertFalse(decideCanvasRoute(false, RequestedDisplay.AUTO, null, "com.example.broker", null, "io.test.theta").useVirtual)
        assertNull(RequestedDisplay.parse("invalid"))
        assertEquals(RequestedDisplay.MAIN, RequestedDisplay.parse("main"))
        assertEquals(RequestedDisplay.AUTO, RequestedDisplay.parse(null))
    }

    @Test fun explicitMainRequestsApprovalOnceAndSticksUntilSwitchedBackToVirtual() = runTest {
        val fake = FakeTransport()
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        val approvals = AtomicInteger()
        var allowMain = true
        var mainCalls = 0
        val main = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply {
                mainCalls++
                return ScreenReply(ToolResult(effect = ToolEffect.APPLIED))
            }
        }
        val route = VirtualDisplayRoute(
            preferred = { true },
            session = session,
            collect = { _, n -> compactScreenTreeWithNodes(emptyList(), false, n) },
            component = { "com.example.app/.Main" },
            confirmMainSwitch = { approvals.incrementAndGet(); allowMain },
        )
        val controller = ScreenController(main, main, { "missing" }, preferredRoute = route)

        // Denied switch stays off Display 0.
        allowMain = false
        val denied = controller.execute(
            ScreenAction("screen_key", buildJsonObject { put("key", "back"); put("display", "main") }),
            env("run-denied"),
        )
        assertTrue(denied.isError)
        assertEquals(ToolEffect.NONE, denied.effect)
        assertEquals(0, mainCalls)
        assertEquals(1, approvals.get())

        // Approved switch asks once, sticks for auto calls in same run, and can switch back to virtual.
        allowMain = true
        val switched = controller.execute(
            ScreenAction("screen_key", buildJsonObject { put("key", "back"); put("display", "main") }),
            env("run-ok"),
        )
        assertEquals(ToolEffect.APPLIED, switched.effect)
        assertEquals(1, mainCalls)
        assertEquals(2, approvals.get())

        val stickyFollowup = controller.execute(
            ScreenAction("screen_key", buildJsonObject { put("key", "enter") }),
            env("run-ok"),
        )
        assertEquals(ToolEffect.APPLIED, stickyFollowup.effect)
        assertEquals(2, mainCalls)
        assertEquals(2, approvals.get())
        assertEquals(0, fake.opens)

        val backToVirtual = controller.execute(
            ScreenAction("app_launch", buildJsonObject { put("packageName", "com.example.app"); put("display", "virtual") }),
            env("run-ok"),
        )
        assertEquals(ToolEffect.APPLIED, backToVirtual.effect)
        assertEquals(1, fake.opens)
        session.stop()
    }

    @Test fun launchingForegroundAppAutomaticallyRoutesToMainDisplayAndSticks() = runTest {
        val fake = FakeTransport()
        val session = VirtualDisplaySession(fake, scope = backgroundScope)
        var mainCalls = 0
        val main = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction): ScreenReply {
                mainCalls++
                return ScreenReply(ToolResult(effect = ToolEffect.APPLIED))
            }
        }
        val route = VirtualDisplayRoute(
            preferred = { true },
            session = session,
            collect = { _, _ -> null },
            component = { "com.example.broker/.Main" },
            mainForegroundPackage = { "com.example.broker" },
            confirmMainSwitch = { fail("Auto already_on_main should not prompt") ; false },
        )
        val controller = ScreenController(main, main, { "missing" }, preferredRoute = route)
        val launch = controller.execute(
            ScreenAction("app_launch", buildJsonObject { put("packageName", "com.example.broker") }),
            env("run-fg"),
        )
        assertEquals(ToolEffect.APPLIED, launch.effect)
        assertEquals(1, mainCalls)
        assertEquals(0, fake.opens)

        val followup = controller.execute(
            ScreenAction("screen_key", buildJsonObject { put("key", "back") }),
            env("run-fg"),
        )
        assertEquals(ToolEffect.APPLIED, followup.effect)
        assertEquals(2, mainCalls)
        assertEquals(0, fake.opens)
    }
}
