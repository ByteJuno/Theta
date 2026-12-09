package io.github.bytejuno.thetacore.plugin

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class PluginKeepAliveTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private class Host(base: Context, private val directory: File) : ContextWrapper(base) {
        val starts = mutableListOf<Intent>()
        var stops = 0
        var startFailure: RuntimeException? = null
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
        override fun getNoBackupFilesDir() = directory
        override fun startForegroundService(service: Intent): ComponentName {
            startFailure?.let { throw it }
            starts += service
            return checkNotNull(service.component)
        }
        override fun stopService(service: Intent): Boolean { stops++; return true }
    }

    private fun fixture(block: (Host, PluginKeepAliveRegistry) -> Unit) {
        val directory = Files.createTempDirectory("theta-keepalive-").toFile()
        try {
            val host = Host(app, directory)
            block(host, PluginKeepAliveRegistry(host))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun acquireUpdateReplaceAndReleaseAreScopedAndIdempotent() = fixture { host, registry ->
        val bridge = registry.bridgeFor("first")
        assertTrue(bridge.supported)
        val old = bridge.acquire("connection", "Connecting")
        assertTrue(registry.isBootRestoreEnabled())
        assertEquals(1, host.starts.size)
        assertFalse(host.starts.single().getBooleanExtra(PluginKeepAliveService.EXTRA_BOOT_WAKE, true))
        old.updateStatus("Connected", "Desktop")
        assertEquals(ActiveKeepAliveLease("first", "connection", "Connected", "Desktop"),
            registry.activeLeases.value.single())
        val replacement = bridge.acquire("connection", "Reconnected")
        old.updateStatus("Stale")
        old.release()
        assertEquals("Reconnected", registry.activeLeases.value.single().title)
        assertEquals(setOf("connection"), bridge.activeLeaseIds())
        replacement.release()
        replacement.release()
        assertTrue(registry.activeLeases.value.isEmpty())
        assertFalse(registry.isBootRestoreEnabled())
        assertEquals(1, host.stops)
    }

    @Test fun revocationIsolatesPluginsAndInvalidatesOldBridges() = fixture { host, registry ->
        val first = registry.bridgeFor("first")
        val second = registry.bridgeFor("second")
        first.acquire("same", "First")
        first.acquire("other", "Other")
        val survivor = second.acquire("same", "Second")
        registry.revokeAllForPlugin("first")
        assertFalse(first.supported)
        first.acquire("late", "Disabled plugin")
        assertTrue(first.activeLeaseIds().isEmpty())
        assertEquals(setOf("same"), second.activeLeaseIds())
        assertEquals(0, host.stops)
        val newBridge = registry.bridgeFor("first")
        newBridge.acquire("same", "Enabled again")
        first.acquire("late", "Stale worker")
        assertEquals(setOf("same"), newBridge.activeLeaseIds())
        registry.revokeAllForPlugin("first")
        survivor.release()
        assertEquals(1, host.stops)
    }

    @Test fun concurrentAcquisitionsAndReleasesKeepOneServiceAndConsistentMarker() = fixture { host, registry ->
        val pool = Executors.newFixedThreadPool(4)
        try {
            val bridge = registry.bridgeFor("parallel")
            val leases = (1..32).map { id -> pool.submit<io.github.bytejuno.thetacore.sdk.KeepAliveLease> {
                bridge.acquire(id.toString(), "Connection $id")
            } }.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(32, registry.activeLeases.value.size)
            assertEquals(1, host.starts.size)
            leases.map { lease -> pool.submit { lease.release() } }.forEach { it.get(10, TimeUnit.SECONDS) }
            assertTrue(registry.activeLeases.value.isEmpty())
            assertFalse(registry.isBootRestoreEnabled())
            assertEquals(1, host.stops)
        } finally { pool.shutdownNow() }
    }

    @Test fun managerDisableRevokesLeasesBeforePluginCleanup() = fixture { host, _ ->
        val manager = PluginManager(host)
        // Seed an already-restored inventory without loading a test dex APK.
        PluginManager::class.java.getDeclaredMethod("setRestored", java.lang.Boolean.TYPE).apply {
            isAccessible = true
            invoke(manager, true)
        }
        val manifest = PluginManifest("test.keepalive", "Keep alive", "1", 1, 2, "test.Entry")
        val plugin = ManagedPlugin(manifest, PluginState())
        manager.plugins += plugin
        val registry = manager.keepAliveRegistry
        val bridge = registry.bridgeFor(manifest.id)
        bridge.acquire("connection", "Connected")
        registry.bridgeFor("other").acquire("connection", "Other")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val disabled = scope.async { manager.setEnabled(manifest.id, false) }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!disabled.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(1)
            }
            assertTrue("Plugin disable must complete", disabled.isCompleted)
            runBlocking { disabled.await() }
            assertFalse(plugin.enabled)
            assertFalse(PluginStateStore(host.filesDir).read(manifest.id).enabled)
            assertFalse(bridge.supported)
            bridge.acquire("late", "After disable")
            assertEquals(listOf("other"), registry.activeLeases.value.map { it.pluginId })
            assertTrue(registry.isBootRestoreEnabled())
        } finally { scope.cancel() }
    }

    @Test fun recoverySuspendsCurrentAndFutureLeasesAndBootWake() = fixture { host, registry ->
        val bridge = registry.bridgeFor("plugin")
        val lease = bridge.acquire("connection", "Connected")
        registry.suspendForCrashRecovery()
        registry.suspendForCrashRecovery()
        lease.updateStatus("Late")
        bridge.acquire("late", "Late")
        registry.setBootRestoreEnabled(true)
        registry.startBootRestore()
        assertTrue(registry.recoverySuspended.value)
        assertTrue(registry.activeLeases.value.isEmpty())
        assertFalse(registry.bridgeFor("other").supported)
        assertFalse(registry.isBootRestoreEnabled())
        assertFalse(PluginKeepAliveRegistry(host).isBootRestoreEnabled())
        assertEquals(1, host.starts.size)
        assertEquals(1, host.stops)
    }

    @Test fun crashRecoveryPolicyAutomaticallySuspendsRegistry() = fixture { host, registry ->
        registry.bridgeFor("plugin").acquire("connection", "Connected")
        val recovery = PluginCrashRecovery(
            FilePluginRecoveryStorage(File(host.noBackupFilesDir, "recovery")),
            object : PluginRecoveryClock {
                override fun wallMillis() = 1_000L
                override fun elapsedMillis() = 100L
            }, pid = 1, onRecoveryRequired = registry::suspendForCrashRecovery,
        )
        assertTrue(recovery.restorePolicy(skipPlugins = true).skipCode)
        assertTrue(registry.activeLeases.value.isEmpty())
        assertFalse(registry.isBootRestoreEnabled())
        assertEquals(1, host.stops)
    }

    @Test fun markerSurvivesColdRegistryAndRejectsCorruptionOrInterruptedWrites() = fixture { host, registry ->
        val marker = File(host.noBackupFilesDir, "has_active_leases")
        assertFalse(registry.isBootRestoreEnabled())
        registry.setBootRestoreEnabled(true)
        assertArrayEquals(byteArrayOf(1), marker.readBytes())
        assertTrue(PluginKeepAliveRegistry(host).isBootRestoreEnabled())
        registry.startBootRestore()
        assertTrue(host.starts.single().getBooleanExtra(PluginKeepAliveService.EXTRA_BOOT_WAKE, false))
        for (bytes in listOf(byteArrayOf(), byteArrayOf(2), byteArrayOf(1, 0), "true".toByteArray())) {
            marker.writeBytes(bytes)
            assertFalse(PluginKeepAliveRegistry(host).isBootRestoreEnabled())
        }
        assertTrue(marker.delete())
        File(host.noBackupFilesDir, "plugin-keepalive-interrupted.tmp").writeBytes(byteArrayOf(1))
        assertFalse(PluginKeepAliveRegistry(host).isBootRestoreEnabled())
        registry.setBootRestoreEnabled(true)
        registry.setBootRestoreEnabled(false)
        assertArrayEquals(byteArrayOf(0), marker.readBytes())
        assertEquals(setOf("has_active_leases", "plugin-keepalive-interrupted.tmp"),
            host.noBackupFilesDir.list()!!.toSet())
    }

    @Test fun atomicReplacementDoesNotFollowMarkerSymlink() = fixture { host, registry ->
        val target = File(host.noBackupFilesDir, "unrelated").apply { writeBytes(byteArrayOf(1)) }
        val marker = File(host.noBackupFilesDir, "has_active_leases").toPath()
        try {
            Files.createSymbolicLink(marker, target.toPath())
        } catch (error: IOException) {
            org.junit.Assume.assumeNoException("Windows symlink creation requires developer mode", error)
        }
        assertFalse(registry.isBootRestoreEnabled())
        registry.setBootRestoreEnabled(false)
        assertFalse(Files.isSymbolicLink(marker))
        assertArrayEquals(byteArrayOf(1), target.readBytes())
        assertFalse(registry.isBootRestoreEnabled())
    }

    @Test fun deniedServiceStartStillAllowsSafeLeaseRelease() = fixture { host, registry ->
        for (failure in listOf(IllegalStateException("background start denied"), SecurityException("permission denied"))) {
            host.startFailure = failure
            val lease = registry.bridgeFor("plugin").acquire("connection", "Connected")
            assertTrue(registry.isBootRestoreEnabled())
            registry.startBootRestore()
            lease.release()
            assertFalse(registry.isBootRestoreEnabled())
        }
        assertTrue(host.starts.isEmpty())
    }

    @Test fun markerWriteFailureLeavesLeaseLifecycleUsableAndNoTemporaryFiles() = fixture { host, registry ->
        val marker = File(host.noBackupFilesDir, "has_active_leases").apply { mkdir() }
        File(marker, "occupied").writeText("block replacement")
        val lease = registry.bridgeFor("plugin").acquire("connection", "Connected")
        assertEquals(1, registry.activeLeases.value.size)
        assertFalse(registry.isBootRestoreEnabled())
        lease.release()
        assertEquals(1, host.stops)
        assertTrue(host.noBackupFilesDir.list()!!.none { it.endsWith(".tmp") })
    }

    private fun service(registry: PluginKeepAliveRegistry, restore: suspend () -> Unit = {}) =
        Robolectric.buildService(PluginKeepAliveService::class.java).apply {
            get().registryProvider = { registry }
            get().recoveryRequired = { false }
            get().restorePlugins = restore
            create()
        }

    private fun bootIntent() = Intent(app, PluginKeepAliveService::class.java)
        .putExtra(PluginKeepAliveService.EXTRA_BOOT_WAKE, true)

    @Test fun bootWakeWithoutLeaseStopsAfterGraceAndRemovesNotification() = fixture { _, registry ->
        registry.setBootRestoreEnabled(true)
        var restores = 0
        val controller = service(registry) { restores++ }
        try {
            val service = controller.get()
            service.onStartCommand(bootIntent(), 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, restores)
            assertFalse(shadowOf(service).isStoppedBySelf)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PluginKeepAliveService.BOOT_GRACE_MS - 1))
            assertFalse(shadowOf(service).isStoppedBySelf)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertTrue(shadowOf(service).isForegroundStopped)
            assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
            assertFalse(registry.isBootRestoreEnabled())
        } finally { controller.destroy() }
    }

    @Test fun bootWakeReacquiresLeaseOnceAndSurvivesGraceThenRecoveryStopsIt() = fixture { _, registry ->
        registry.setBootRestoreEnabled(true)
        var restores = 0
        val controller = service(registry) {
            restores++
            registry.bridgeFor("plugin").acquire("connection", "Connected")
        }
        try {
            val service = controller.get()
            service.onStartCommand(bootIntent(), 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            service.onStartCommand(bootIntent(), 0, 2)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PluginKeepAliveService.BOOT_GRACE_MS))
            assertEquals(1, restores)
            assertFalse(shadowOf(service).isStoppedBySelf)
            assertTrue(registry.isBootRestoreEnabled())
            registry.suspendForCrashRecovery()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally { controller.destroy() }
    }

    @Test fun failedBootInitializationAlsoExpires() = fixture { _, registry ->
        registry.setBootRestoreEnabled(true)
        val controller = service(registry) { throw IOException("initialization failed") }
        try {
            controller.get().onStartCommand(bootIntent(), 0, 1)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PluginKeepAliveService.BOOT_GRACE_MS))
            assertTrue(shadowOf(controller.get()).isStoppedBySelf)
            assertFalse(registry.isBootRestoreEnabled())
        } finally { controller.destroy() }
    }

    @Test fun silentNotificationUpdatesWithNotificationPermission() = fixture { _, registry ->
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val lease = registry.bridgeFor("first").acquire("connection", "Connecting", "Desktop")
        val controller = service(registry)
        try {
            controller.get().onStartCommand(Intent(), 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            lease.updateStatus("Connected", "Ready")
            shadowOf(Looper.getMainLooper()).idle()
            val manager = app.getSystemService(NotificationManager::class.java)
            val notification = manager.activeNotifications.single().notification
            assertEquals("Connected", notification.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("Ready", notification.extras.getString(Notification.EXTRA_TEXT))
            assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(notification.channelId).importance)
            assertNull(manager.getNotificationChannel(notification.channelId).sound)
            assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertEquals(MainActivity::class.java.name, shadowOf(notification.contentIntent).savedIntent.component!!.className)
            registry.bridgeFor("second").acquire("connection", "Second")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(app.resources.getQuantityString(R.plurals.plugin_keepalive_connections, 2, 2),
                manager.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TEXT))
        } finally { controller.destroy() }
    }
}
