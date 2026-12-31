package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.screen.*
import io.github.bytejuno.thetacore.overlay.ControlTarget
import io.github.bytejuno.thetacore.overlay.activeControl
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

    @Test fun actualRouteWinsOverPreferenceAndAnAllocatedDisplayAndLateEventsCannotResurrectIt() = runTest {
        val routes = ScreenControlRoutes()
        routes.bind("run-1", "exec")
        val session = VirtualDisplaySession(FakeTransport(), scope = backgroundScope, executionId = routes::executionId)
        var allow = false
        val route = VirtualDisplayRoute({ true }, session, { _, _ -> null }, { "com.example.app/.Main" },
            ownPackage = "io.test.theta", confirmMainSwitch = { allow }, routed = routes::routed)
        suspend fun launch(pkg: String, screen: String) = route.execute(ScreenAction("app_launch", buildJsonObject {
            put("packageName", pkg); put("display", screen)
        }), env())
        fun active(vararg ids: String) = activeControl(ids.toSet(), routes.active.value, session.state.value)
        assertTrue(launch("io.test.theta", "main")!!.isError)
        assertNull(active("exec"))
        assertFalse(launch("com.example.app", "virtual")!!.isError)
        assertEquals("exec" to ControlTarget.VIRTUAL, active("exec"))
        assertNull(active("other"))
        assertTrue(launch("io.test.theta", "main")!!.isError)
        assertEquals("exec" to ControlTarget.VIRTUAL, active("exec"))
        assertNull(launch("io.test.theta", "auto"))
        assertNotNull(session.state.value.displayId)
        assertFalse(session.state.value.activeFor(routes.active.value))
        assertEquals("exec" to ControlTarget.MAIN, active("other", "exec"))
        assertFalse(launch("com.example.app", "virtual")!!.isError)
        assertTrue(session.state.value.activeFor(routes.active.value))
        assertEquals("exec" to ControlTarget.VIRTUAL, active("exec"))
        routes.bind("another", "parallel")
        routes.routed("another", RequestedDisplay.MAIN)
        assertEquals("parallel" to ControlTarget.MAIN, active("exec", "parallel"))
        routes.finish("another")
        assertEquals("exec" to ControlTarget.VIRTUAL, active("exec", "parallel"))
        session.stop()
        assertNull(active("exec"))
        allow = true
        assertNull(launch("io.test.theta", "main"))
        assertEquals("exec" to ControlTarget.MAIN, active("exec"))
        routes.finish("run-1")
        routes.routed("run-1", RequestedDisplay.MAIN)
        assertNull(active("exec"))
        assertEquals(ScreenControlTargets(), routes.active.value)
    }

    @Test fun pausedOwnerKeepsResumeButtonWhenAnotherRunLeavesApproval() {
        val routes = ScreenControlRoutes()
        routes.bind("a", "owner")
        routes.bind("b", "awaiting")
        routes.routed("a", RequestedDisplay.MAIN)
        routes.routed("b", RequestedDisplay.MAIN)
        val ids = setOf("owner", "awaiting")
        val display = VirtualDisplayState()
        assertEquals("owner" to ControlTarget.MAIN, activeControl(ids, routes.active.value, display) { it == "awaiting" })
        assertTrue(routes.pause("owner"))
        assertEquals("owner" to ControlTarget.MAIN, activeControl(ids, routes.active.value, display))
        assertTrue(routes.resume("owner"))
        assertEquals("awaiting" to ControlTarget.MAIN, activeControl(ids, routes.active.value, display))
    }

    @Test fun pausedMainIsReservedAcrossConsentAndBackgroundRoutesStillWork() = runTest {
        val routes = ScreenControlRoutes()
        routes.bind("run-1", "owner")
        routes.bind("other", "second")
        routes.routed("other", RequestedDisplay.MAIN)
        routes.routed("run-1", RequestedDisplay.MAIN)
        val session = VirtualDisplaySession(FakeTransport(), scope = backgroundScope, executionId = routes::executionId)
        val route = VirtualDisplayRoute({ true }, session, { _, _ -> null }, { "com.example.app/.Main" },
            confirmMainSwitch = { assertTrue(routes.pause("owner")); true }, routed = routes::routed)
        val action = ScreenAction("app_launch", buildJsonObject {
            put("packageName", "com.example.shop"); put("display", "main")
        })
        val denied = checkNotNull(route.execute(action, env("other")))
        assertTrue(denied.isError)
        assertEquals(ToolEffect.NONE, denied.effect)
        assertFalse(routes.pause("second"))
        assertFalse(routes.routed("run-1", RequestedDisplay.VIRTUAL))
        assertNull(routes.beginAction("other", false))
        assertNull(routes.beginAction("standalone", true))
        val virtual = action.copy(args = buildJsonObject {
            put("packageName", "com.example.shop"); put("display", "virtual")
        })
        assertFalse(checkNotNull(route.execute(virtual, env("other"))).isError)
        assertEquals(setOf("second"), routes.active.value.virtual)
        assertEquals("owner" to ControlTarget.MAIN,
            activeControl(setOf("owner", "second"), routes.active.value, session.state.value))
        assertTrue(routes.resume("owner"))
        assertTrue(routes.needsObservation("other"))
        assertTrue(routes.routed("other", RequestedDisplay.MAIN))
        assertFalse(routes.canDispatch("other", true))
    }

    @Test fun latestPhysicalActionOwnsTheIndicatorEvenWhenBothRunsAlreadyUsedMain() {
        val routes = ScreenControlRoutes()
        val display = VirtualDisplayState(displayId = 5, executionId = "a")
        val ids = setOf("a", "b")
        fun owner() = activeControl(ids, routes.active.value, display)
        routes.bind("first", "a")
        routes.bind("second", "b")
        routes.routed("first", RequestedDisplay.MAIN)
        routes.routed("second", RequestedDisplay.MAIN)
        assertEquals("b" to ControlTarget.MAIN, owner())
        routes.routed("first", RequestedDisplay.MAIN)
        assertEquals("a" to ControlTarget.MAIN, owner())
        routes.routed("first", RequestedDisplay.VIRTUAL)
        assertEquals("b" to ControlTarget.MAIN, owner())
        assertEquals("a" to ControlTarget.VIRTUAL, activeControl(ids, routes.active.value, display) { it == "b" })
        assertNull(activeControl(ids, routes.active.value, display) { true })
        routes.finish("second")
        assertEquals("a" to ControlTarget.VIRTUAL, owner())
        routes.finish("first")
        assertNull(owner())
        assertFalse(display.activeFor(routes.active.value))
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
