package io.github.bytejuno.thetacore.settings

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.overlay.openFloatingPermissionSettings
import io.github.bytejuno.thetacore.root.*
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DevicePermissionsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private class Process(val confirmed: Boolean = true) : RootProcess {
        override val rootConfirmed = confirmed
        override val commandStarted = confirmed
        @Volatile override var actualExit = true
        override val outcome = if (confirmed) RootOutcome.COMPLETED else RootOutcome.DENIED
        override val exitCode = if (confirmed) 0 else null
        override val outputTruncated = false
        val stopped = CompletableDeferred<Unit>()
        var closed = false
        override fun requestStop() { stopped.complete(Unit) }
        override fun output() = (if (confirmed) "0\n" else "") to ""
        override fun close() { check(actualExit); closed = true }
    }

    @Test fun backendPriorityMatchesControlRuntimeForEveryPermissionCombination() {
        for (root in listOf(false, true)) for (accessibility in listOf(false, true)) for (overlay in listOf(null, false, true)) {
            assertEquals(when { root -> DeviceControlReadiness.ROOT; accessibility -> DeviceControlReadiness.ACCESSIBILITY
                else -> DeviceControlReadiness.NOT_READY }, DevicePermissionsStatus(root, accessibility, overlay).control)
        }
    }

    @Test fun explicitCheckPublishesRootReadinessAndReportsDenialAndUnavailable() = runBlocking {
        var starts = 0
        val process = Process()
        val backend = RootBackend { command -> assertEquals("id -u", command); starts++; process }
        RootRuntime.tool(context) // Metadata construction and passive reads must not start a backend.
        repeat(3) { DevicePermissionsStatus(RootRuntime.rootReady, false, false).control }
        assertEquals(0, starts)
        assertEquals(RootPermissionCheck.CONFIRMED, RootRuntime.checkPermission(context, backend))
        assertEquals(1, starts); assertTrue(process.closed); assertTrue(RootRuntime.readiness.value)
        assertEquals(RootPermissionCheck.DENIED, RootRuntime.checkPermission(context, RootBackend { Process(false) }))
        assertFalse(RootRuntime.rootReady)
        assertEquals(RootPermissionCheck.UNAVAILABLE, RootRuntime.checkPermission(context, RootBackend { throw java.io.IOException() }))
        assertFalse(RootRuntime.rootReady); assertFalse(RootRuntime.checking.value)
    }

    @Test fun duplicateCheckIsRejectedUntilCancelledWorkerActuallyExits() = runBlocking<Unit> {
        val process = Process().apply { actualExit = false }
        val started = CompletableDeferred<Unit>()
        val job = launch { RootRuntime.checkPermission(context, RootBackend { started.complete(Unit); process }) }
        started.await()
        assertTrue(RootRuntime.checking.value)
        assertNull(RootRuntime.checkPermission(context, RootBackend { error("Duplicate Root process") }))
        job.cancel(); process.stopped.await()
        assertFalse(job.isCompleted); assertTrue(RootRuntime.checking.value)
        process.actualExit = true; job.join()
        assertTrue(process.closed); assertFalse(RootRuntime.checking.value)
        RootRuntime.checkPermission(context, RootBackend { Process(false) })
    }

    @Test fun serviceConnectionAndDisconnectionPublishPassiveReadiness() {
        val service = Robolectric.buildService(ThetaAccessibilityService::class.java).create().get()
        assertFalse(ThetaAccessibilityService.readiness.value)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(service, "onServiceConnected")
        assertTrue(ThetaAccessibilityService.readiness.value)
        service.onUnbind(Intent())
        assertFalse(ThetaAccessibilityService.readiness.value)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(service, "onServiceConnected"); service.onDestroy()
        assertFalse(ThetaAccessibilityService.readiness.value)
    }

    @Test fun settingsIntentsHaveSafeFallbackAndNeverStartAnActivityOnRead() {
        val calls = mutableListOf<Intent>()
        var rejectAll = false
        val wrapped = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                calls += intent
                if (rejectAll || intent.action == Settings.ACTION_ACCESSIBILITY_SETTINGS) throw ActivityNotFoundException()
            }
        }
        assertTrue(calls.isEmpty())
        assertTrue(openAccessibilitySettings(wrapped))
        assertEquals(listOf(Settings.ACTION_ACCESSIBILITY_SETTINGS, Settings.ACTION_SETTINGS), calls.map { it.action })
        assertTrue(calls.all { it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0 })
        assertTrue(openFloatingPermissionSettings(wrapped))
        assertEquals("package:${context.packageName}", calls.last().data.toString())
        rejectAll = true
        assertFalse(openAccessibilitySettings(wrapped)); assertFalse(openFloatingPermissionSettings(wrapped))
    }
}
