package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.sdk.ToolResult
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Test

class AccessibilityEnhancerTest {
    private val packageName = "io.github.bytejuno.thetacore"
    private val className = "$packageName.screen.ThetaAccessibilityService"
    private val own = "$packageName/.screen.ThetaAccessibilityService"
    private class Settings : AccessibilitySettings {
        override var hasPermission = true
        override var connected = false
        override var connectionGeneration = 0L
        var raw = ""
        var accepted = true
        var ready = true
        var denied = false
        var onAwait: suspend () -> Unit = {
            if (ready && !connected) {
                connected = true
                connectionGeneration++
            }
        }
        val events = mutableListOf<String>()
        override fun services(): String {
            if (denied) throw SecurityException()
            return raw
        }
        override fun writeServices(value: String): Boolean {
            events += "services:$value"
            if (accepted) raw = value
            return accepted
        }
        override fun enableAccessibility(): Boolean { events += "enabled:1"; return accepted }
        override suspend fun awaitReady(afterGeneration: Long): Boolean {
            events += "await"
            onAwait()
            return connected && connectionGeneration > afterGeneration
        }
    }
    private fun enhancer(settings: Settings, allowed: () -> Boolean = { true },
        pause: suspend (Long) -> Unit = { settings.events += "pause:$it" },
        clock: () -> Long = { 0L },
    ) = AccessibilityEnhancer(packageName, className, settings, allowed, clock, pause)

    @Test fun componentsPreserveOtherServicesAndOrder() {
        for (raw in listOf("", "other/.Service", "other/.Service:second/second.Full", ":other/.Service::")) {
            assertEquals(raw, withoutOwnAccessibilityService(raw, packageName, className))
            val expected = if (raw.isEmpty()) own else "$raw:$own"
            assertEquals(expected, withOwnAccessibilityService(raw, packageName, className))
        }
        val raw = "other/.Service:$own:second/second.Full:$packageName/$className"
        assertEquals("other/.Service:second/second.Full", withoutOwnAccessibilityService(raw, packageName, className))
        assertEquals("other/.Service:second/second.Full:$own", withOwnAccessibilityService(raw, packageName, className))
        assertFalse(isOwnAccessibilityComponent("other/$className", packageName, className))
        assertFalse(isOwnAccessibilityComponent("$own/extra", packageName, className))
    }

    @Test fun ghostRecoveryReReadsOtherServicesAfterThePause() = runTest {
        val settings = Settings().apply { raw = "other/.Service:$own" }
        val engine = enhancer(settings, pause = {
            settings.events += "pause:$it"
            settings.raw += ":new/.Service"
        })
        assertEquals(AccessibilityEnhancementResult.ENABLED, engine.ensureReady())
        assertEquals(listOf("services:other/.Service", "pause:150",
            "services:other/.Service:new/.Service:$own", "enabled:1", "await"), settings.events)
    }

    @Test fun ungrantedDisabledAndConnectedDoNotWrite() = runTest {
        val settings = Settings().apply { hasPermission = false }
        val engine = enhancer(settings)
        assertEquals(AccessibilityEnhancementResult.MISSING_PERMISSION, engine.ensureReady())
        settings.hasPermission = true
        settings.connected = true
        assertEquals(AccessibilityEnhancementResult.ALREADY_CONNECTED, engine.ensureReady())
        settings.connected = false
        assertEquals(AccessibilityEnhancementResult.DISABLED, enhancer(settings, { false }).ensureReady(automatic = true))
        assertTrue(settings.events.isEmpty())
    }

    @Test fun permissionLossWriteFailureAndTimeoutHaveDistinctResults() = runTest {
        val settings = Settings().apply { denied = true }
        assertEquals(AccessibilityEnhancementResult.MISSING_PERMISSION, enhancer(settings).ensureReady())
        settings.denied = false
        settings.accepted = false
        assertEquals(AccessibilityEnhancementResult.WRITE_FAILED, enhancer(settings).ensureReady())
        settings.accepted = true
        settings.ready = false
        assertEquals(AccessibilityEnhancementResult.REBIND_TIMED_OUT, enhancer(settings).ensureReady())
    }

    @Test fun turningOffDuringRebindStopsFurtherAutomaticWrites() = runTest {
        var allowed = true
        val settings = Settings().apply { raw = "other/.Service:$own" }
        val engine = enhancer(settings, { allowed }, { allowed = false })
        assertEquals(AccessibilityEnhancementResult.DISABLED, engine.ensureReady(automatic = true))
        assertEquals(listOf("services:other/.Service"), settings.events)
        assertEquals(AccessibilityEnhancementResult.DISABLED, engine.ensureReady(automatic = true))
        assertEquals(1, settings.events.size)
    }

    @Test fun automaticAttemptsAreSerializedAndCooledButManualRetryIsAllowed() = runTest {
        var now = 0L
        val settings = Settings().apply { raw = own; ready = false }
        val engine = enhancer(settings, pause = { delay(it) }, clock = { now })
        val attempts = List(3) { async { engine.ensureReady(automatic = true) } }.awaitAll()
        assertEquals(1, attempts.count { it == AccessibilityEnhancementResult.REBIND_TIMED_OUT })
        assertEquals(2, attempts.count { it == AccessibilityEnhancementResult.COOLING_DOWN })
        now = 15_000
        assertEquals(AccessibilityEnhancementResult.REBIND_TIMED_OUT, engine.ensureReady(automatic = true))
        settings.ready = true
        assertEquals(AccessibilityEnhancementResult.ENABLED, engine.ensureReady())
    }

    @Test fun forcedRestartDoesNotTreatTheOldConnectionAsNewSuccess() = runTest {
        val settings = Settings().apply { raw = own; connected = true }
        assertEquals(AccessibilityEnhancementResult.REBIND_TIMED_OUT, enhancer(settings).ensureReady(forceRestart = true))
        assertTrue(settings.events.contains("await"))
        assertEquals(AccessibilityEnhancementResult.ENABLED,
            enhancer(settings, pause = { settings.connected = false }).ensureReady(forceRestart = true))
    }

    @Test fun manualRestartFinishesRestoringOtherServicesAfterPageCancellation() = runTest {
        val entered = CompletableDeferred<Unit>()
        val settings = Settings().apply { raw = "other/.Service:$own" }
        val engine = enhancer(settings, pause = { entered.complete(Unit); delay(it) })
        val page = launch { engine.ensureReady(forceRestart = true) }
        entered.await()
        assertEquals("other/.Service", settings.raw)
        page.cancel()
        settings.raw += ":new/.Service"
        page.join()
        assertTrue(page.isCancelled)
        assertEquals("other/.Service:new/.Service:$own", settings.raw)
        assertEquals(listOf("services:other/.Service", "services:other/.Service:new/.Service:$own",
            "enabled:1", "await"), settings.events)
        assertEquals(AccessibilityEnhancementResult.ALREADY_CONNECTED, engine.ensureReady())
    }

    @Test fun manualCancellationRemainsBoundedAndReleasesTheMutex() = runTest {
        val awaiting = CompletableDeferred<Unit>()
        val settings = Settings().apply {
            raw = own
            onAwait = { awaiting.complete(Unit); awaitCancellation() }
        }
        val engine = enhancer(settings, pause = { delay(it) })
        val started = testScheduler.currentTime
        val page = launch { engine.ensureReady(forceRestart = true) }
        awaiting.await()
        page.cancelAndJoin()
        assertEquals(2_000L, testScheduler.currentTime - started)
        assertEquals(own, settings.raw)
        settings.hasPermission = false
        assertEquals(AccessibilityEnhancementResult.MISSING_PERMISSION, engine.ensureReady())
    }

    @Test fun restartWaitsForDelayedDisconnectAndNewConnectionCallback() = runTest {
        val settings = Settings().apply {
            raw = own
            connected = true
            connectionGeneration = 4
            onAwait = {
                delay(100)
                connected = false
                delay(100)
                connected = true
                connectionGeneration++
            }
        }
        val started = testScheduler.currentTime
        assertEquals(AccessibilityEnhancementResult.ENABLED,
            enhancer(settings, pause = { delay(it) }).ensureReady(forceRestart = true))
        assertEquals(350L, testScheduler.currentTime - started)
        assertEquals(5L, settings.connectionGeneration)
    }

    @Test fun grantCommandRejectsShellSyntax() {
        assertEquals("pm grant $packageName android.permission.WRITE_SECURE_SETTINGS", accessibilityGrantCommand(packageName))
        for (invalid in listOf("", "pkg", "pkg.;id", "pkg.name\n", "pkg.name x", "pkg.name\$()", "pkg..name")) {
            assertThrows(IllegalArgumentException::class.java) { accessibilityGrantCommand(invalid) }
        }
    }

    @Test fun queuedRecoveryRespectsOptOutAndCancellationReleasesTheMutex() = runTest {
        var allowed = true
        val entered = CompletableDeferred<Unit>()
        val settings = Settings().apply { raw = own }
        val engine = enhancer(settings, { allowed }, { entered.complete(Unit); awaitCancellation() })
        val first = launch { engine.ensureReady(automatic = true) }
        entered.await()
        val queued = async { engine.ensureReady(automatic = true) }
        allowed = false
        first.cancelAndJoin()
        assertEquals(AccessibilityEnhancementResult.DISABLED, queued.await())
        assertEquals(listOf("services:"), settings.events)
    }

    @Test fun deniedDuringRebindDoesNotWriteAgain() = runTest {
        val settings = Settings().apply { raw = "other/.Service:$own" }
        val engine = enhancer(settings, pause = { settings.hasPermission = false })
        assertEquals(AccessibilityEnhancementResult.MISSING_PERMISSION, engine.ensureReady())
        assertEquals(listOf("services:other/.Service"), settings.events)
    }

    @Test fun unavailableRootCanStillRecoverAccessibilityWithoutReplayingAnAction() = runTest {
        var connected = false
        var recoveries = 0
        val root = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction) = unavailableScreenReply("missing")
        }
        val access = object : ScreenControlBackend {
            override val ready get() = connected
            override suspend fun execute(action: ScreenAction) = ScreenReply(ToolResult("access"))
        }
        val controller = ScreenController(root, access, { "missing" },
            ensureAccessibilityReady = { recoveries++; connected = true; true })
        assertFalse(controller.execute(ScreenAction("screen_tap", buildJsonObject {})).isError)
        assertEquals(1, recoveries)
    }

    @Test fun screenRecoversBeforeRootApprovalAndDoesNotRecoverReadyBackends() = runTest {
        var connected = false
        var recoveries = 0
        val root = object : ScreenControlBackend {
            override val ready = false
            override suspend fun execute(action: ScreenAction): ScreenReply = error("Unexpected Root")
        }
        val access = object : ScreenControlBackend {
            override val ready get() = connected
            override suspend fun execute(action: ScreenAction) = ScreenReply(ToolResult("access"))
        }
        val controller = ScreenController(root, access, { "missing" },
            ensureAccessibilityReady = { recoveries++; connected = true; true })
        assertFalse(controller.execute(ScreenAction("screen_tap", buildJsonObject {})).isError)
        assertFalse(controller.execute(ScreenAction("screen_tap", buildJsonObject {})).isError)
        assertEquals(1, recoveries)
    }
}
