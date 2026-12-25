package io.github.bytejuno.thetacore.automation

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import io.github.bytejuno.thetacore.notification.NotificationRuntime
import io.github.bytejuno.thetacore.notification.RecentNotification
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * Dynamically observes only the system event sources required by currently enabled event-driven tasks.
 * Registers zero receivers or callbacks when no event tasks are active.
 */
internal class EventTriggerMonitor(
    private val context: Context,
    private val tasks: ScheduledTasks,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val activeEventTasks = AtomicReference<List<ScheduledTask>>(emptyList())
    private var started = false
    private var registeredPower = false
    private var registeredBluetooth = false
    private var registeredNetwork = false
    private var registeredNotification = false
    private var registeredForeground = false

    @Volatile private var lastBatteryPercent: Int? = null
    @Volatile private var lastForegroundPackage: String? = null
    @Volatile private var initialNetworkObserved = false
    @Volatile private var lastNetworkTransport: NetworkTransportFilter? = null

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> dispatchEvent(
                    AutomationEvent(EventTriggerKind.CHARGING, TriggerEdge.CONNECTED, occurredAtMs = now()),
                )
                Intent.ACTION_POWER_DISCONNECTED -> dispatchEvent(
                    AutomationEvent(EventTriggerKind.CHARGING, TriggerEdge.DISCONNECTED, occurredAtMs = now()),
                )
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level < 0 || scale <= 0) return
                    val percent = ((level * 100) / scale).coerceIn(1, 100)
                    val previous = lastBatteryPercent
                    lastBatteryPercent = percent
                    // First sticky broadcast establishes baseline without firing immediately on startup.
                    if (previous == null || previous == percent) return
                    val edge = if (percent < previous) TriggerEdge.AT_OR_BELOW else TriggerEdge.AT_OR_ABOVE
                    dispatchEvent(
                        AutomationEvent(
                            kind = EventTriggerKind.BATTERY_LEVEL,
                            edge = edge,
                            occurredAtMs = now(),
                            batteryPercent = percent,
                        ),
                        previousBatteryPercent = previous,
                    )
                }
            }
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val edge = when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> TriggerEdge.CONNECTED
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> TriggerEdge.DISCONNECTED
                else -> return
            }
            val device = runCatching {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            }.getOrNull()
            val canReadName = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
            val name = if (canReadName) runCatching { device?.name.orEmpty() }.getOrDefault("") else ""
            val address = if (canReadName) runCatching { device?.address.orEmpty() }.getOrDefault("") else ""
            dispatchEvent(
                AutomationEvent(
                    kind = EventTriggerKind.BLUETOOTH,
                    edge = edge,
                    occurredAtMs = now(),
                    deviceName = name,
                    deviceAddress = address,
                ),
            )
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val transport = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransportFilter.WIFI
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransportFilter.CELLULAR
                else -> NetworkTransportFilter.ANY
            }
            val previous = lastNetworkTransport
            lastNetworkTransport = transport
            if (!initialNetworkObserved) {
                initialNetworkObserved = true
                return
            }
            if (previous == transport) return
            dispatchEvent(
                AutomationEvent(
                    kind = EventTriggerKind.NETWORK,
                    edge = TriggerEdge.CONNECTED,
                    occurredAtMs = now(),
                    networkTransport = transport,
                ),
            )
        }

        override fun onLost(network: Network) {
            val previous = lastNetworkTransport ?: NetworkTransportFilter.ANY
            lastNetworkTransport = null
            if (!initialNetworkObserved) {
                initialNetworkObserved = true
                return
            }
            dispatchEvent(
                AutomationEvent(
                    kind = EventTriggerKind.NETWORK,
                    edge = TriggerEdge.DISCONNECTED,
                    occurredAtMs = now(),
                    networkTransport = previous,
                ),
            )
        }
    }

    private val notificationListener: (RecentNotification) -> Unit = { item ->
        if (item.packageName != context.packageName) {
            dispatchEvent(
                AutomationEvent(
                    kind = EventTriggerKind.NOTIFICATION,
                    edge = TriggerEdge.CONNECTED,
                    occurredAtMs = item.postedAtEpochMs.takeIf { it > 0 } ?: now(),
                    packageName = item.packageName,
                    appName = item.appName,
                    title = item.title,
                    text = item.text,
                ),
            )
        }
    }

    private val foregroundListener: (String) -> Unit = { pkg ->
        if (pkg.isNotBlank() && pkg != context.packageName && pkg != lastForegroundPackage) {
            lastForegroundPackage = pkg
            dispatchEvent(
                AutomationEvent(
                    kind = EventTriggerKind.FOREGROUND_APP,
                    edge = TriggerEdge.CONNECTED,
                    occurredAtMs = now(),
                    packageName = pkg,
                ),
            )
        }
    }

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        scope.launch {
            tasks.store.data.collectLatest { book ->
                val enabledEvents = book.tasks.filter { it.enabled && it.trigger != null && !it.notebookNeedsReview }
                activeEventTasks.set(enabledEvents)
                syncSubscriptions(enabledEvents.mapNotNull { it.trigger?.kind }.toSet())
            }
        }
    }

    internal fun onSharedContent(sourcePackage: String, mimeType: String, title: String, text: String) {
        if (title.isBlank() && text.isBlank() && mimeType.isBlank()) return
        dispatchEvent(
            AutomationEvent(
                kind = EventTriggerKind.SHARED_CONTENT,
                edge = TriggerEdge.CONNECTED,
                occurredAtMs = now(),
                packageName = sourcePackage.trim(),
                mimeType = mimeType.trim(),
                title = title.trim(),
                text = text.trim(),
            ),
        )
    }

    internal fun dispatchEvent(event: AutomationEvent, previousBatteryPercent: Int? = null) {
        val candidates = activeEventTasks.get().filter { it.trigger?.kind == event.kind }
        if (candidates.isEmpty()) return
        scope.launch {
            candidates.forEach { task ->
                runCatching { tasks.triggerEvent(task.id, event, previousBatteryPercent) }
            }
        }
    }

    private fun syncSubscriptions(kinds: Set<EventTriggerKind>) = synchronized(lock) {
        val needPower = EventTriggerKind.CHARGING in kinds || EventTriggerKind.BATTERY_LEVEL in kinds
        if (needPower && !registeredPower) {
            lastBatteryPercent = null
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
            }
            if (runCatching { context.registerReceiver(powerReceiver, filter, Context.RECEIVER_EXPORTED) }.isSuccess) {
                registeredPower = true
            }
        } else if (!needPower && registeredPower) {
            runCatching { context.unregisterReceiver(powerReceiver) }
            registeredPower = false
            lastBatteryPercent = null
        }

        val needBt = EventTriggerKind.BLUETOOTH in kinds
        if (needBt && !registeredBluetooth) {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            if (runCatching { context.registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED) }.isSuccess) {
                registeredBluetooth = true
            }
        } else if (!needBt && registeredBluetooth) {
            runCatching { context.unregisterReceiver(bluetoothReceiver) }
            registeredBluetooth = false
        }

        val needNetwork = EventTriggerKind.NETWORK in kinds
        if (needNetwork && !registeredNetwork) {
            initialNetworkObserved = false
            lastNetworkTransport = null
            val cm = context.getSystemService(ConnectivityManager::class.java)
            if (cm != null && runCatching { cm.registerDefaultNetworkCallback(networkCallback) }.isSuccess) {
                registeredNetwork = true
            }
        } else if (!needNetwork && registeredNetwork) {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            runCatching { cm?.unregisterNetworkCallback(networkCallback) }
            registeredNetwork = false
            initialNetworkObserved = false
            lastNetworkTransport = null
        }

        val needNotification = EventTriggerKind.NOTIFICATION in kinds
        if (needNotification && !registeredNotification) {
            runCatching { NotificationRuntime.history(context).addListener(notificationListener) }
            registeredNotification = true
        } else if (!needNotification && registeredNotification) {
            runCatching { NotificationRuntime.history(context).removeListener(notificationListener) }
            registeredNotification = false
        }

        val needForeground = EventTriggerKind.FOREGROUND_APP in kinds
        if (needForeground && !registeredForeground) {
            lastForegroundPackage = null
            ThetaAccessibilityService.addForegroundListener(foregroundListener)
            registeredForeground = true
        } else if (!needForeground && registeredForeground) {
            ThetaAccessibilityService.removeForegroundListener(foregroundListener)
            registeredForeground = false
            lastForegroundPackage = null
        }
    }
}
