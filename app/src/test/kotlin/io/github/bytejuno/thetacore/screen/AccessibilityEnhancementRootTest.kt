package io.github.bytejuno.thetacore.screen

import android.Manifest
import android.app.Application
import io.github.bytejuno.thetacore.root.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AccessibilityEnhancementRootTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private class Process : RootProcess {
        override var rootConfirmed = true
        override var commandStarted = true
        @Volatile override var actualExit = true
        override var outcome = RootOutcome.COMPLETED
        override var exitCode: Int? = 0
        override val outputTruncated = false
        val stopped = CompletableDeferred<Unit>()
        var closed = false
        override fun requestStop() { stopped.complete(Unit) }
        override fun output() = "" to ""
        override fun close() { check(actualExit); closed = true }
    }

    @Test fun explicitGrantChecksTheRealPermissionAndRefreshesRootState() = runBlocking {
        val process = Process()
        val result = RootRuntime.grantAccessibilityEnhancement(context, RootBackend { command ->
            assertEquals(accessibilityGrantCommand(context.packageName), command)
            shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
            process
        })
        assertEquals(RootPermissionCheck.CONFIRMED, result)
        assertTrue(process.closed)
        assertTrue(RootRuntime.rootReady)
        assertFalse(RootRuntime.permissionCheck.value.inFlight)
        shadowOf(context).denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        assertEquals(RootPermissionCheck.FAILED, RootRuntime.grantAccessibilityEnhancement(context, RootBackend { Process() }))
        assertFalse(RootRuntime.rootReady)
    }

    @Test fun deniedGrantDoesNotBecomePermissionOrReadiness() = runBlocking {
        shadowOf(context).denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        val process = Process().apply { rootConfirmed = false; commandStarted = false; outcome = RootOutcome.DENIED; exitCode = null }
        assertEquals(RootPermissionCheck.DENIED, RootRuntime.grantAccessibilityEnhancement(context, RootBackend { process }))
        assertTrue(process.closed)
        assertFalse(RootRuntime.rootReady)
        assertFalse(hasWriteSecureSettings(context))
    }

    @Test fun disabledRuntimeAndUnrecognizedBroadcastNeverWriteSettings() = runBlocking {
        requireAccessibilityAtomicReplacement()
        val runtime = AccessibilityEnhancerRuntime.get(context)
        runtime.store.setEnabled(false)
        shadowOf(context).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        val key = android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        android.provider.Settings.Secure.putString(context.contentResolver, key, "other/.Service")
        assertFalse(runtime.ensureAutomatically())
        runtime.store.setEnabled(true)
        shadowOf(context).denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        assertFalse(runtime.ensureAutomatically())
        AccessibilityKeepAliveReceiver().onReceive(context, android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED))
        AccessibilityKeepAliveReceiver().onReceive(context, android.content.Intent("unexpected.action"))
        assertEquals("other/.Service", android.provider.Settings.Secure.getString(context.contentResolver, key))
        runtime.store.setEnabled(false)
    }

    @Test fun timedOutGrantRetainsItsGuardUntilTheWorkerActuallyExits() = runBlocking {
        val process = Process().apply { actualExit = false }
        val result = async { RootRuntime.grantAccessibilityEnhancement(context, RootBackend { process }, timeoutMs = 1) }
        withTimeout(5_000) { process.stopped.await() }
        assertTrue(RootRuntime.permissionCheck.value.cleanupPending)
        assertFalse(result.isCompleted)
        assertNull(RootRuntime.grantAccessibilityEnhancement(context, RootBackend { error("second process") }))
        process.actualExit = true
        assertEquals(RootPermissionCheck.TIMED_OUT, withTimeout(5_000) { result.await() })
        assertTrue(process.closed)
        assertFalse(RootRuntime.permissionCheck.value.inFlight)
    }
}
