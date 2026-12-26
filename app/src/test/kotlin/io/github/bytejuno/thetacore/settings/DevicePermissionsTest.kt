package io.github.bytejuno.thetacore.settings

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import io.github.bytejuno.thetacore.notification.TaskChannel
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.overlay.openFloatingPermissionSettings
import io.github.bytejuno.thetacore.root.*
import io.github.bytejuno.thetacore.screen.RootScreenBackend
import io.github.bytejuno.thetacore.screen.ScreenAction
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import kotlinx.serialization.json.buildJsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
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

    @Test fun notificationStatusDoesNotCreateChannelsAndOpeningOnlyCreatesTheRequestedOne() {
        val app = context
        val manager = app.getSystemService(NotificationManager::class.java)
        val initial = deliveryStatus(app, true)
        assertTrue(initial.channels.values.all { it == DeliveryState.NEW })
        assertNull(initial.live)
        val opened = mutableListOf<Intent>()
        val task = TaskChannel.RUNNING
        assertTrue(openDeliverySettings(app, task) { opened += it })
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, opened.single().action)
        assertEquals(app.packageName, opened.single().getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals("chat_task", opened.single().getStringExtra(Settings.EXTRA_CHANNEL_ID))
        val after = deliveryStatus(app, true)
        assertEquals(DeliveryState.LOW, after.channels[task])
        assertEquals(4, after.channels.values.count { it == DeliveryState.NEW })
        val result = TaskChannel.RESULTS
        manager.createNotificationChannel(NotificationChannel(result.id, "Test", NotificationManager.IMPORTANCE_NONE))
        assertEquals(DeliveryState.OFF, deliveryStatus(app, true).channels[result])
        assertTrue(openDeliverySettings(app, result) { opened += it })
        assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel(result.id).importance)
        assertEquals(DeliveryState.OFF, deliveryStatus(app, false).channels[result])
        assertEquals(DeliveryState.LOW, deliveryStatus(app, false).channels[task])
    }

    @Test @Config(sdk = [36]) fun android16AlsoReadsLiveUpdateEligibility() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val expected = if (manager.canPostPromotedNotifications()) DeliveryState.ON else DeliveryState.OFF
        assertEquals(expected, deliveryStatus(context, true).live)
        assertTrue(manager.notificationChannels.isEmpty())
    }

    @Test fun notificationChannelLinksFallBackToAppNotificationSettingsThenDetails() {
        val actions = mutableListOf<String?>()
        assertTrue(openDeliverySettings(context, TaskChannel.SCHEDULES) {
            actions += it.action
            if (it.action != Settings.ACTION_APPLICATION_DETAILS_SETTINGS) throw ActivityNotFoundException()
        })
        assertEquals(listOf(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS), actions)
        assertFalse(openDeliverySettings(context, TaskChannel.RESULTS) { throw SecurityException() })
        assertTrue(openDeliverySettings(context, null) { assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, it.action) })
    }

    @Test fun overviewReadsPermissionsSeparatelyAndLinksToTheRightSettings() {
        val app = context
        val shadow = org.robolectric.Shadows.shadowOf(app)
        shadow.denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        assertEquals(false, deviceAccessSnapshot(app)[DeviceAccess.MICROPHONE])
        shadow.grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        shadow.denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val access = deviceAccessSnapshot(app)
        assertEquals(true, access[DeviceAccess.MICROPHONE])
        assertEquals(false, access[DeviceAccess.NOTIFICATIONS])
        val targets = listOf(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Settings.ACTION_VOICE_INPUT_SETTINGS,
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        val opened = mutableListOf<Intent>()
        for (key in DeviceAccess.entries) assertTrue(openDeviceAccess(app, key) { opened += it })
        assertEquals(targets, opened.map { it.action })
        assertEquals(app.packageName, opened[3].getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals("package:" + app.packageName, opened[2].dataString)
        for (key in DeviceAccess.entries) {
            assertTrue(openDeviceAccess(app, key) { if (it.action != Settings.ACTION_APPLICATION_DETAILS_SETTINGS) throw SecurityException() })
            assertFalse(openDeviceAccess(app, key) { throw ActivityNotFoundException() })
        }
    }

    @Test fun backendPriorityMatchesControlRuntimeForEveryPermissionCombination() {
        for (root in listOf(false, true)) for (accessibility in listOf(false, true)) for (overlay in listOf(null, false, true)) {
            assertEquals(when { root -> DeviceControlReadiness.ROOT; accessibility -> DeviceControlReadiness.ACCESSIBILITY
                else -> DeviceControlReadiness.NOT_READY }, DevicePermissionsStatus(root, accessibility, mapOf(DeviceAccess.OVERLAY to overlay)).control)
        }
    }

    @Test fun explicitCheckPublishesRootReadinessAndReportsDenialAndUnavailable() = runBlocking {
        var starts = 0
        val process = Process()
        val backend = RootBackend { command -> assertEquals("id -u", command); starts++; process }
        RootRuntime.tool(context) // Metadata construction and passive reads must not start a backend.
        repeat(3) { DevicePermissionsStatus(RootRuntime.rootReady, false).control }
        assertEquals(0, starts)
        assertEquals(RootPermissionCheck.CONFIRMED, RootRuntime.checkPermission(context, backend))
        assertEquals(1, starts); assertTrue(process.closed); assertTrue(RootRuntime.readiness.value)
        assertEquals(RootPermissionCheck.DENIED, RootRuntime.checkPermission(context, RootBackend { Process(false) }))
        assertFalse(RootRuntime.rootReady)
        assertEquals(RootPermissionCheck.UNAVAILABLE, RootRuntime.checkPermission(context, RootBackend { throw java.io.IOException() }))
        assertFalse(RootRuntime.rootReady); assertFalse(RootRuntime.permissionCheck.value.inFlight)
    }

    @Test fun captureAfterRootDenialClearsPreviousReadiness() = runBlocking {
        assertEquals(RootPermissionCheck.CONFIRMED, RootRuntime.checkPermission(context, RootBackend { Process() }))
        val root = RootScreenBackend(context, RootBridge(RootBackend { Process(false) }))
        val reply = root.execute(ScreenAction("screen_capture", buildJsonObject {}))
        assertTrue(reply.unavailableBeforeStart)
        assertFalse(root.ready)
    }

    @Test fun duplicateCheckIsRejectedUntilCancelledWorkerActuallyExits() = runBlocking<Unit> {
        val process = Process().apply { actualExit = false }
        val started = CompletableDeferred<Unit>()
        val job = launch { RootRuntime.checkPermission(context, RootBackend { started.complete(Unit); process }) }
        started.await()
        assertTrue(RootRuntime.permissionCheck.value.checking)
        assertNull(RootRuntime.checkPermission(context, RootBackend { error("Duplicate Root process") }))
        job.cancel(); process.stopped.await()
        assertFalse(job.isCompleted); assertTrue(RootRuntime.permissionCheck.value.cleanupPending)
        assertEquals(RootPermissionCheck.CANCELLED, RootRuntime.permissionCheck.value.result)
        process.actualExit = true; job.join()
        assertTrue(process.closed); assertFalse(RootRuntime.permissionCheck.value.inFlight)
        assertEquals(RootPermissionCheck.CANCELLED, RootRuntime.permissionCheck.value.result)
        RootRuntime.checkPermission(context, RootBackend { Process(false) })
    }

    /** Dead su with no supervisor receipts must not be treated as safe denial or exit. */
    private class DeniedClient : java.lang.Process() {
        override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream() = ByteArrayInputStream("Permission denied".toByteArray())
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun waitFor() = 1
        override fun exitValue() = 1
        override fun destroy() = Unit
    }

    @Test fun missingReceiptPublishesRealDeadlineAndRetainsGuardUntilLateCleanup() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("theta-permission-receipt-").toFile()
        val process = SuRootProcess(DeniedClient(), directory)
        val started = CompletableDeferred<Unit>()
        val job = async { RootRuntime.checkPermission(context, RootBackend { started.complete(Unit); process }) }
        try {
            started.await()
            // Exercise the unchanged production 30-second deadline, not a shortened fixture timeout.
            val timedOut = withTimeout(35_000) {
                RootRuntime.permissionCheck.first { it.result == RootPermissionCheck.TIMED_OUT }
            }
            assertFalse(timedOut.checking); assertTrue(timedOut.cleanupPending)
            assertFalse(job.isCompleted); assertFalse(process.actualExit)
            assertFalse(RootRuntime.rootReady)
            assertNull(RootRuntime.checkPermission(context, RootBackend { error("Unsafe retry") }))
            // RootBridge publishes cleanupPending before requestStop writes the marker.
            val marker = directory.resolve("stop")
            withTimeout(5_000) {
                while (marker.length() < 4L) delay(10)
            }
            assertEquals("stop", marker.readText())
            directory.resolve("clean").writeText("clean")
            assertEquals(RootPermissionCheck.TIMED_OUT, withTimeout(5_000) { job.await() })
            assertFalse(RootRuntime.permissionCheck.value.inFlight)
            assertEquals(RootPermissionCheck.TIMED_OUT, RootRuntime.permissionCheck.value.result)
            assertEquals(RootPermissionCheck.DENIED, RootRuntime.checkPermission(context, RootBackend { Process(false) }))
        } finally {
            if (!job.isCompleted) { directory.resolve("clean").writeText("clean"); job.cancelAndJoin() }
            directory.deleteRecursively()
        }
    }

    @Test fun logicalCancellationIsPublishedBeforeCleanupCompletes() = runBlocking<Unit> {
        // Test the bridge callback contract without permanently occupying the singleton runtime.
        val process = Process().apply { actualExit = false }
        var logical: RootOutcome? = null
        var cleaned = false
        val job = launch {
            RootBridge(RootBackend { process }, nowNanos = { Long.MAX_VALUE / 2 },
                onCleanupPending = { logical = it }, onCleanupComplete = { cleaned = true }).execute("id -u")
        }
        yield(); job.cancel(); process.stopped.await()
        assertEquals(RootOutcome.CANCELLED, logical); assertFalse(cleaned)
        process.actualExit = true; job.join()
        assertTrue(cleaned)
    }

    @Test fun serviceConnectionAndDisconnectionPublishPassiveReadiness() {
        val service = Robolectric.buildService(ThetaAccessibilityService::class.java).create().get()
        val generation = ThetaAccessibilityService.connectionGeneration.value
        assertFalse(ThetaAccessibilityService.readiness.value)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(service, "onServiceConnected")
        assertTrue(ThetaAccessibilityService.readiness.value)
        assertEquals(generation + 1, ThetaAccessibilityService.connectionGeneration.value)
        service.onUnbind(Intent())
        assertFalse(ThetaAccessibilityService.readiness.value)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(service, "onServiceConnected")
        assertEquals(generation + 2, ThetaAccessibilityService.connectionGeneration.value)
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
