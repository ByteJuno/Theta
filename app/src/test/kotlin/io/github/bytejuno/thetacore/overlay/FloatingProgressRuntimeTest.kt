package io.github.bytejuno.thetacore.overlay

import android.app.Application
import android.app.KeyguardManager
import android.os.PowerManager
import io.github.bytejuno.thetacore.automation.AUTOMATION_SESSION
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import android.app.Activity
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
import io.github.bytejuno.thetacore.screen.virtualdisplay.RequestedDisplay
import io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime
import org.robolectric.Robolectric
import android.os.Looper
import android.view.WindowManager
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FloatingProgressRuntimeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val windows get() = (shadowOf(app.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl).views
    private val schema = Json.parseToJsonElement("""{"type":"object","additionalProperties":false}""").jsonObject

    @Test fun homeGestureWaitsForApprovalEvenBeforeTheProgressCallback() = scenario {
        val root = Files.createTempDirectory("foreground-pending").toFile()
        val hold = CompletableDeferred<Unit>()
        val f = fixture(root, writeTool(AtomicInteger()), hold)
        val activity = withContext(Dispatchers.Main) { Robolectric.buildActivity(Activity::class.java).setup().visible() }
        try {
            f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            withContext(Dispatchers.Main) {
                val foreground = mutableListOf<Boolean>()
                f.runtime.observeForeground { foreground += it }
                assertTrue(f.owner.state.value.active)
                f.runtime.onUserLeavingForeground(activity.get())
                assertEquals("Approval is already in chat, but not in the progress callback", listOf(true), foreground)
            }
        } finally {
            hold.complete(Unit)
            withContext(Dispatchers.Main) { activity.destroy() }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun homeGestureOnlyRequestsEarlyPromotionForOrdinaryRunningTasks() = scenario {
        val root = Files.createTempDirectory("foreground-routing").toFile()
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        val tool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                entered.complete(env.runId)
                release.await()
                return ToolResult("done", effect = ToolEffect.APPLIED)
            }
        }
        val f = fixture(root, tool)
        val activity = withContext(Dispatchers.Main) { Robolectric.buildActivity(Activity::class.java).setup().visible() }
        val foreground = mutableListOf<Boolean>()
        try {
            withContext(Dispatchers.Main) {
                f.runtime.observeForeground { foreground += it }
                f.runtime.onUserLeavingForeground(activity.get())
                assertEquals(listOf(true), foreground)
            }
            f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            withContext(Dispatchers.Main) {
                f.runtime.onUserLeavingForeground(activity.get())
                assertEquals(listOf(true), foreground)
            }
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            val runId = withTimeout(10_000) { entered.await() }
            withContext(Dispatchers.Main) {
                val second = Robolectric.buildActivity(Activity::class.java).setup().visible()
                f.runtime.onUserLeavingForeground(second.get())
                assertEquals(listOf(true), foreground)
                second.pause().stop().destroy()
                f.runtime.onUserLeavingForeground(second.get())
                assertEquals(listOf(true), foreground)
                f.runtime.onUserLeavingForeground(activity.get())
                f.runtime.onUserLeavingForeground(activity.get())
                assertEquals(listOf(true, false), foreground)
                activity.pause().resume()
                assertTrue(foreground.last())
                val before = foreground.toList()
                assertTrue(VirtualDisplayRuntime.controlRoutes.routed(runId, RequestedDisplay.MAIN))
                f.runtime.onUserLeavingForeground(activity.get())
                assertEquals("The active screen route takes priority even in the same frame", before, foreground)
            }
            awaitPresentation("screen control", { windows.any { it is FloatingProgressView } }) {
                val before = foreground.toList()
                f.runtime.onUserLeavingForeground(activity.get())
                assertEquals(before, foreground)
                activity.pause().stop()
                assertFalse(foreground.last())
            }
        } finally {
            release.complete(Unit)
            withContext(Dispatchers.Main) { activity.destroy() }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun actualRunShowsSelfAndMainHintsAcrossForegroundPermissionAndCompletion() = scenario {
        val root = Files.createTempDirectory("control-visibility").toFile()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val tool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                VirtualDisplayRuntime.controlRoutes.routed(env.runId, RequestedDisplay.MAIN)
                entered.complete(Unit)
                release.await()
                return ToolResult("done", effect = ToolEffect.APPLIED)
            }
        }
        val f = fixture(root, tool)
        val activity = withContext(Dispatchers.Main) { Robolectric.buildActivity(Activity::class.java).setup().visible() }
        val events = CopyOnWriteArrayList<ControlNotice?>()
        try {
            withContext(Dispatchers.Main) { f.runtime.observeControl { events += it } }
            f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            withContext(Dispatchers.Main) { assertNull(events.last()) }
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            withTimeout(10_000) { entered.await() }
            val execution = requireNotNull(f.owner.state.value.executionId)
            suspend fun shown(target: ControlTarget) {
                val expected = ControlNotice(execution, target, true)
                awaitPresentation("overlay for $target", { events.last() == expected }) {
                    val card = windows.filterIsInstance<FloatingProgressView>().single()
                    assertEquals(app.getString(target.label), card.status.text.toString())
                    assertNull(f.runtime.inAppControl.value)
                }
            }
            shown(ControlTarget.SELF)
            withContext(Dispatchers.Main) {
                // The fallback flow and observer are published consecutively on Main. Never
                // sample one from IO while the other is still being updated.
                f.runtime.setEnabled(false)
                assertEquals(ControlTarget.SELF, f.runtime.inAppControl.value)
                assertEquals(ControlNotice(execution, ControlTarget.SELF, false), events.last())
                assertTrue(windows.none { it is FloatingProgressView })
                ShadowSettings.setCanDrawOverlays(false)
                f.runtime.setEnabled(true)
                assertEquals(ControlTarget.SELF, f.runtime.inAppControl.value)
                ShadowSettings.setCanDrawOverlays(true)
                f.runtime.setEnabled(true)
            }
            shown(ControlTarget.SELF)
            withContext(Dispatchers.Main) {
                f.runtime.setEnabled(false)
                f.runtime.liveUpdate(execution)
                assertEquals(ControlTarget.SELF, f.runtime.inAppControl.value)
                activity.pause().stop()
                assertNull(f.runtime.inAppControl.value)
                assertEquals(ControlNotice(execution, ControlTarget.MAIN, false), events.last())
                activity.restart().start().resume()
                assertEquals(ControlTarget.SELF, f.runtime.inAppControl.value)
                f.runtime.liveUpdate(null)
                f.runtime.setEnabled(true)
                activity.pause().stop()
            }
            shown(ControlTarget.MAIN)
            release.complete(Unit)
            awaitPresentation("completed execution releases its window", {
                !f.owner.state.value.active && events.last() == null && windows.none { it is FloatingProgressView }
            }) { assertNull(f.runtime.inAppControl.value) }
            assertFalse(execution in VirtualDisplayRuntime.controlRoutes.active.value.main)
        } finally {
            release.complete(Unit)
            withContext(Dispatchers.Main) { activity.destroy() }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun finishedPhysicalControlOpensOriginalChatWithoutOverlayPermission() = controlReturn()

    @Test fun queuedFollowUpDefersReturnToTheLastTurn() = controlReturn(queue = true)

    @Test fun visibleChatDoesNotOpenAnotherActivity() = controlReturn(visible = true)

    @Test fun sleepingPhoneDoesNotWakeToShowAResult() = controlReturn(asleep = true)

    @Test fun lockedPhoneNeverOpensTheChat() = controlReturn(locked = true)

    @Test fun differentSelectedConversationDoesNotGetReplaced() = controlReturn(switch = true)

    @Test fun unverifiedToolOutcomeLeavesThePageOpenForInspection() = controlReturn(unknown = true)

    @Test fun readOnlyMainRoutingDoesNotBringTheAppBack() = controlReturn(write = false)

    private fun controlReturn(queue: Boolean = false, locked: Boolean = false, switch: Boolean = false,
        write: Boolean = true, visible: Boolean = false, asleep: Boolean = false, unknown: Boolean = false) = scenario {
        val root = Files.createTempDirectory("control-return").toFile()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val tool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                val routes = VirtualDisplayRuntime.controlRoutes
                check(routes.routed(env.runId, RequestedDisplay.MAIN))
                val action = checkNotNull(routes.beginAction(env.runId, write))
                routes.endAction(action, observed = !write, appliedMainInput = write)
                entered.complete(Unit)
                release.await()
                if (unknown) return ToolResult("verify", effect = ToolEffect.UNKNOWN)
                return ToolResult("done", effect = if (write) ToolEffect.APPLIED else ToolEffect.NONE)
            }
        }
        val f = fixture(root, tool)
        val activity = if (visible) withContext(Dispatchers.Main) {
            Robolectric.buildActivity(Activity::class.java).setup().visible()
        } else null
        try {
            withContext(Dispatchers.Main) {
                f.deliverResult = true
                ShadowSettings.setCanDrawOverlays(false)
                f.runtime.setEnabled(false)
                shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(!asleep)
                shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(locked)
            }
            val owner = f.owner
            owner.open().join()
            owner.send("control").join()
            await { owner.state.value.records.values.any { it.pending != null } }
            val session = requireNotNull(owner.state.value.sessionId)
            val record = owner.state.value.records.values.single()
            owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            withTimeout(10_000) { entered.await() }
            if (queue) {
                val draft = owner.composerDrafts[session]
                draft.edit("follow up")
                assertTrue(owner.transferDraft(owner.state.value, draft))
            }
            if (switch) {
                owner.newSession().join()
                assertNotEquals(session, owner.state.value.sessionId)
            }
            release.complete(Unit)
            await { f.results.size == if (queue) 2 else 1 }
            if (queue) {
                assertEquals(3, f.models.get())
                assertEquals(listOf(false, true), f.results.sortedBy { it.messages.size }.map { it.returnFromMainScreen })
            }
            assertFalse(owner.state.value.returnFromMainScreen)
            assertTrue(f.failures.toString(), f.failures.isEmpty())
            withContext(Dispatchers.Main) {
                if (!locked && !switch && write && !visible && !asleep && !unknown) {
                    val launch = requireNotNull(shadowOf(app).nextStartedActivity)
                    assertEquals(QuickEntryContract.ACTION_FULL_CHAT, launch.action)
                    assertEquals(session, launch.getStringExtra(AUTOMATION_SESSION))
                    assertFalse(launch.hasExtra(QuickEntryContract.START_NEW))
                }
                assertNull(shadowOf(app).nextStartedActivity)
            }
        } finally {
            release.complete(Unit)
            withContext(Dispatchers.Main) { activity?.destroy() }
            f.close()
            root.deleteRecursively()
        }
    }

    @Test fun explicitPauseSurvivesOverlayLossAndResumesTheSameRun() = pausedRun(stop = false)

    @Test fun stopCanStillCancelAPausedRun() = pausedRun(stop = true)

    private fun pausedRun(stop: Boolean) = scenario {
        val root = Files.createTempDirectory("manual-pause").toFile()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val routes = VirtualDisplayRuntime.controlRoutes
        val tool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                routes.routed(env.runId, RequestedDisplay.MAIN)
                entered.complete(Unit)
                release.await()
                return ToolResult("done", effect = ToolEffect.APPLIED)
            }
        }
        val f = fixture(root, tool)
        val activity = withContext(Dispatchers.Main) { Robolectric.buildActivity(Activity::class.java).setup().visible() }
        try {
            f.owner.open().join()
            f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            withTimeout(10_000) { entered.await() }
            val execution = requireNotNull(f.owner.state.value.executionId)
            fun card() = windows.filterIsInstance<FloatingProgressView>().singleOrNull()
            awaitPresentation("explicit pause", { card()?.pauseButton?.visibility == android.view.View.VISIBLE }) {
                val view = requireNotNull(card())
                view.setExpanded(true)
                view.pauseButton.performClick()
            }
            awaitPresentation("paused task", { card()?.status?.text == app.getString(R.string.main_screen_paused) }) {
                assertEquals(ScreenPause.PAUSED, routes.active.value.pauses[execution])
            }
            release.complete(Unit)
            await { f.owner.state.value.records.values.any { it.state == Status.SUCCEEDED } }
            assertTrue(f.owner.state.value.active)
            assertEquals(1, f.models.get())
            withContext(Dispatchers.Main) {
                if (stop) {
                    assertEquals(android.view.View.GONE, requireNotNull(card()).stopButton.visibility)
                    val live = f.owner.state.value
                    val task = requireNotNull(live.screenTask(routes.active.value))
                    task.perform(ScreenTaskAction.STOP, live, routes) { f.owner.stop(it) }
                } else {
                    ShadowSettings.setCanDrawOverlays(false)
                    f.runtime.setEnabled(true)
                    val fallback = requireNotNull(f.runtime.inAppTask.value)
                    assertNull(card())
                    assertEquals(ScreenPause.PAUSED, fallback.pause)
                    f.runtime.changePause(fallback.copy(taskId = "another"))
                    assertEquals(ScreenPause.PAUSED, routes.active.value.pauses[execution])
                    f.runtime.changePause(fallback)
                }
            }
            await { !f.owner.state.value.active && execution !in routes.active.value.main }
            assertFalse(execution in routes.active.value.pauses)
            assertEquals(if (stop) 1 else 2, f.models.get())
        } finally {
            release.complete(Unit)
            withContext(Dispatchers.Main) { activity.destroy(); ShadowSettings.setCanDrawOverlays(true) }
            f.close(); root.deleteRecursively()
        }
    }

    @Test fun coldApprovalAppearsWithoutProgressAndClearsOnSwitchDecisionAndStop() = scenario {
        val root = Files.createTempDirectory("floating-cold").toFile()
        val calls = AtomicInteger()
        val tool = writeTool(calls)
        val seedStore = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val seedBudget = PluginExecutionBudget()
        val seedHost = HostToolBridgeRoot(seedBudget, tool).initialize(
            policy = ApprovalPolicy(mode = { ApprovalMode.STRICT }),
        ) { seedStore }
        val definition = seedHost.catalog.freeze("saved-run").getValue("host_clock")
        val binding = callBinding("test", "request", "response", 0, "wire")
        seedStore.createHistory("saved").use { history ->
            history.append(0, listOf(message(Role.USER, textPart("goal"))))
            history.prepareStep(history.revision(), RunIdentity("chain", "saved", "saved-run"), "step",
                message(Role.ASSISTANT, toolCallPart(binding, definition.modelName, "{}")))
            assertTrue(seedHost.prepare(InvocationInput(BindingValue.copyOf(binding), "chain", "saved",
                "saved-run", "step", 0, "{}", definition, false, Risk.WRITE)) is Mutation.Applied)
        }
        val original = seedHost.ledger.get(binding.callId)!!
        seedBudget.close(); seedStore.close()
        val f = fixture(root, tool)
        try {
            // Runtime is installed before open(), as in ThetaApplication.onCreate().
            f.owner.open().join()
            assertTrue(f.owner.state.value.pending)
            assertFalse(f.owner.state.value.active)
            assertEquals(original, f.host.ledger.get(binding.callId))
            assertEquals(0, f.events.get()); assertEquals(0, calls.get())
            val stale = attention(R.string.floating_progress_approval)
            withContext(Dispatchers.Main) {
                stale.status.performClick()
                assertEquals(floatingTaskIntent(app).component, shadowOf(app).nextStartedActivity.component)
            }
            f.owner.newSession().join(); emptyWindow()
            withContext(Dispatchers.Main) { stale.stopButton.performClick() }
            f.owner.latest().join()
            assertEquals(original, f.host.ledger.get(binding.callId))
            f.owner.select("saved").join(); attention(R.string.floating_progress_approval)
            f.owner.decide(binding.callId, original.pending!!.id, Decision.DENY).join()
            await { !f.owner.state.value.active }; emptyWindow()
            assertFalse(f.owner.state.value.pending)
            assertEquals(Status.REJECTED, f.host.ledger.get(binding.callId)!!.state)
            assertEquals(0, calls.get()); assertEquals(0, f.models.get())

            // A new saved request in the same session must not be cancelled by the old view.
            val nextBinding = callBinding("test", "next-request", "next-response", 0, "next-wire")
            val nextDefinition = f.host.catalog.freeze("next-run").getValue("host_clock")
            f.owner.newSession().join()
            f.store.openHistory("saved").use { history ->
                history.prepareStep(history.revision(), RunIdentity("chain", "saved", "next-run"), "next-step",
                    message(Role.ASSISTANT, toolCallPart(nextBinding, nextDefinition.modelName, "{}")))
                assertTrue(f.host.prepare(InvocationInput(BindingValue.copyOf(nextBinding), "chain", "saved",
                    "next-run", "next-step", 0, "{}", nextDefinition, false, Risk.WRITE)) is Mutation.Applied)
            }
            f.owner.select("saved").join()
            val next = attention(R.string.floating_progress_approval)
            withContext(Dispatchers.Main) { stale.stopButton.performClick() }
            f.owner.latest().join()
            assertNotNull(f.host.ledger.get(nextBinding.callId)!!.pending)
            withContext(Dispatchers.Main) { next.stopButton.performClick() }
            await { !f.owner.state.value.pending }; emptyWindow()
            assertEquals(Status.CANCELLED, f.host.ledger.get(nextBinding.callId)!!.state)
            assertEquals(0, calls.get()); assertEquals(0, f.models.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    @Test fun lateExitRecoveryAppearsAfterIdleAndClearsOnSwitchAndResolutionWithoutReplay() = lateExit(false)

    @Test fun timedOutToolLateExitShowsRecoveryWithoutRestartingExecution() = lateExit(true)

    private fun lateExit(timeout: Boolean) = scenario {
        val root = Files.createTempDirectory("floating-late").toFile()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val tool = object : Tool {
            override val id = "write"
            override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE,
                timeoutMs = if (timeout) 250 else 30_000)
            override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
                calls.incrementAndGet()
                withContext(NonCancellable) { entered.complete(Unit); release.await() }
                return ToolResult("late", effect = ToolEffect.UNKNOWN)
            }
        }
        val f = fixture(root, tool)
        try {
            f.owner.open().join(); f.owner.send("goal").join()
            await { f.owner.state.value.records.values.any { it.pending != null } }
            val record = f.owner.state.value.records.values.single()
            f.owner.decide(record.callId, record.pending!!.id, Decision.ALLOW_ONCE).join()
            withTimeout(10_000) { entered.await() }
            if (!timeout) f.owner.stop().join()
            await { !f.owner.state.value.active }; emptyWindow()
            assertEquals(if (timeout) Status.TIMED_OUT else Status.CANCELLED, f.host.ledger.get(record.callId)!!.state)
            assertFalse(f.owner.state.value.pending)
            assertTrue(f.owner.state.value.recoveries.isEmpty())
            val eventsBeforeExit = f.events.get()
            val modelsBeforeExit = f.models.get()
            release.complete(Unit); f.host.awaitObservedExit(record.callId)
            await { f.owner.state.value.records[record.callId]?.instance?.state == InstanceState.EXIT_CONFIRMED }
            // Under Open-1, exited UNKNOWN effects do not trigger blocking floating recovery cards or replay execution.
            emptyWindow()
            assertTrue(f.owner.state.value.recoveries.isEmpty())
            assertEquals(eventsBeforeExit, f.events.get())
            assertFalse(f.owner.state.value.active); assertFalse(f.owner.state.value.pending)
            assertEquals(1, calls.get()); assertEquals(modelsBeforeExit, f.models.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { release.complete(Unit); f.close(); root.deleteRecursively() }
    }

    @Test fun queuedSavedStopMustNotCancelReplacementRequest() = scenario {
        val root = Files.createTempDirectory("floating-queued-stop").toFile()
        val calls = AtomicInteger()
        val f = fixture(root, writeTool(calls))
        try {
            val session = "saved"
            f.store.createHistory(session).close()
            suspend fun prepare(run: String): String {
                val definition = f.host.catalog.freeze(run).getValue("host_clock")
                val binding = callBinding("test", run, run, 0, run)
                f.store.openHistory(session).use { history ->
                    history.prepareStep(history.revision(), RunIdentity("chain", session, run), run,
                        message(Role.ASSISTANT, toolCallPart(binding, definition.modelName, "{}")))
                    assertTrue(f.host.prepare(InvocationInput(BindingValue.copyOf(binding), "chain", session,
                        run, run, 0, "{}", definition, false, Risk.WRITE)) is Mutation.Applied)
                }
                return binding.callId
            }
            prepare("first")
            f.owner.open().join()
            attention(R.string.floating_progress_approval)
            // Capture the exact asynchronous owner callback arguments sent by a valid click.
            // Delay its execution to model IO scheduling after the main-thread identity check.
            val oldState = f.owner.state.value
            val entry = floatingAttention(oldState)!!
            var queued: Triple<String?, String?, String?>? = null
            stopFloatingTask(FloatingTask(entry.taskId, entry.phase, entry.toolName), session, oldState) { execution, saved, request ->
                queued = Triple(execution, saved, request)
            }
            assertNotNull(queued)
            f.owner.stop(expectedPendingSessionId = session).join()
            f.owner.newSession().join()
            val next = prepare("second")
            f.owner.select(session).join()
            val newRequest = f.host.ledger.get(next)!!.pending!!.id
            attention(R.string.floating_progress_approval)
            f.owner.stop(queued!!.first, queued!!.second, queued!!.third).join()
            val current = f.host.ledger.get(next)!!
            assertEquals("A stop admitted for the previous saved request must preserve its replacement", newRequest, current.pending?.id)
            assertEquals(Status.WAITING_APPROVAL, current.state)
            withContext(Dispatchers.Main) { attention(R.string.floating_progress_approval).stopButton.performClick() }
            await { !f.owner.state.value.pending }; emptyWindow()
            assertEquals(Status.CANCELLED, f.host.ledger.get(next)!!.state)
            assertEquals(0, calls.get()); assertEquals(0, f.models.get())
            assertTrue(f.failures.toString(), f.failures.isEmpty())
        } finally { f.close(); root.deleteRecursively() }
    }

    private fun writeTool(calls: AtomicInteger) = object : Tool {
        override val id = "write"
        override val spec = ToolSpec(id, "test write", schema, risk = ToolRisk.WRITE)
        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            calls.incrementAndGet(); return ToolResult("done", effect = ToolEffect.APPLIED)
        }
    }

    private suspend fun fixture(root: File, tool: Tool, approvalGate: Deferred<Unit>? = null): Fixture {
        val store = AndroidAgentStore.open(root, BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val host = HostToolBridgeRoot(budget, tool).initialize(
            policy = ApprovalPolicy(mode = { ApprovalMode.STRICT }),
        ) { store }
        return Fixture(store, budget, host, approvalGate).also { f ->
            withContext(Dispatchers.Main) {
                ShadowSettings.setCanDrawOverlays(true)
                f.runtime.install(); f.runtime.setEnabled(true)
            }
        }
    }

    private inner class Fixture(val store: AndroidAgentStore, val budget: PluginExecutionBudget,
        val host: HostToolExecutionService, approvalGate: Deferred<Unit>?) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val failures = CopyOnWriteArrayList<Throwable>()
        val models = AtomicInteger()
        val results = CopyOnWriteArrayList<ChatState>()
        var deliverResult = false
        val events = AtomicInteger()
        val runtime = FloatingProgressRuntime(app) { owner }
        val owner: ChatSessionOwner = ChatSessionOwner(scope, { host }, {
            OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "model"), ApiKeyCredentials("test-key"))
        }, diagnostic = { failures += it }, targetForRun = {
            ModelTarget("test", object : ModelProvider {
                override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
                override fun chat(request: ChatRequest, auth: Credentials) = flow {
                    val number = models.incrementAndGet()
                    emit(Events.started("response-$number", "model"))
                    if (number == 1) {
                        emit(Events.toolStart(0, "wire", "host_clock")); emit(Events.toolDelta(0, "{}")); emit(Events.end(0))
                        emit(Events.finished(FinishReason.TOOL_CALLS))
                    } else {
                        emit(Events.text(0, "done")); emit(Events.end(0)); emit(Events.finished(FinishReason.STOP))
                    }
                }
            }, Credentials { "test-key" })
        }, presence = object : ChatTaskPresence {
            override suspend fun update(executionId: String, progress: ChatTaskProgress) = publish(executionId, progress)
            override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = publish(executionId, waiting)

            override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
                withContext(Dispatchers.Main) {
                    if (deliverResult) runtime.presentResult(sessionId, executionId, state, notice, attention)
                    results += state
                }
            }

            private suspend fun publish(executionId: String, progress: ChatTaskProgress?) {
                if (progress == ChatTaskProgress.Approval) approvalGate?.await()
                withContext(Dispatchers.Main) {
                    events.incrementAndGet(); runtime.present(progress?.outputTask(executionId))
                }
            }
        })
        suspend fun close() {
            owner.stop().join(); await { !owner.state.value.active }
            withContext(Dispatchers.Main) { runtime.setEnabled(false) }
            scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close()
        }
    }

    private suspend fun attention(text: Int): FloatingProgressView {
        return awaitPresentation("attention window", { windows.singleOrNull() is FloatingProgressView }) {
            (windows.single() as FloatingProgressView).also { assertEquals(app.getString(text), it.status.text.toString()) }
        }
    }
    private suspend fun emptyWindow() = awaitPresentation("empty window manager", { windows.isEmpty() }) { Unit }
    private suspend fun <T : Any> awaitPresentation(label: String, predicate: () -> Boolean, inspect: () -> T): T =
        withTimeoutOrNull(10_000) {
            withContext(Dispatchers.IO) {
                var result: T? = null
                while (result == null) {
                    result = withContext(Dispatchers.Main.immediate) { if (predicate()) inspect() else null }
                    if (result == null) delay(10)
                }
                result
            }
        } ?: throw AssertionError("Timed out waiting for $label")
    private suspend fun await(predicate: () -> Boolean) = withTimeout(10_000) { while (!predicate()) delay(10) }

    // Pump the real Android main queue while SQLite/owner/tool work runs on its normal dispatchers.
    private fun scenario(block: suspend () -> Unit) = runBlocking {
        val work = async(Dispatchers.IO) { block() }
        while (!work.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); delay(10) }
        work.await()
    }
}
