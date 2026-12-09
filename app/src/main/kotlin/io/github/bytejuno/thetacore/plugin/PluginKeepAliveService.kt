package io.github.bytejuno.thetacore.plugin

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class PluginKeepAliveService : Service() {
    private val host get() = application as ThetaApplication
    internal var registryProvider: () -> PluginKeepAliveRegistry = { host.pluginKeepAlive }
    internal var recoveryRequired: () -> Boolean = {
        val policy = host.crashRecovery.policy
        policy.skipCode || policy.skipData
    }
    private val registry get() = registryProvider()
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var latestStartId = 0
    private var bootRestoreStarted = false
    private var bootGrace: Job? = null
    private var observation: Job? = null
    internal var restorePlugins: suspend () -> Unit = { host.plugins.restore() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.plugin_keepalive_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setSound(null, null) },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (recoveryRequired()) registry.suspendForCrashRecovery()
        val leases = registry.activeLeases.value
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(leases), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Android disallowed plugin keep-alive foreground promotion", error)
            stopSelfResult(startId)
            return START_NOT_STICKY
        } catch (error: SecurityException) {
            Log.w(TAG, "Plugin keep-alive foreground permission unavailable", error)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.getBooleanExtra(EXTRA_BOOT_WAKE, false) == true && !bootRestoreStarted &&
            registry.isBootRestoreEnabled()
        ) {
            bootRestoreStarted = true
            bootGrace = scope.launch {
                delay(BOOT_GRACE_MS)
                bootGrace = null
                stopIfIdle(clearBootRestore = true)
            }
            scope.launch {
                try {
                    restorePlugins()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "Could not restore plugins in the background", error)
                }
            }
        }
        if (observation == null) {
            observation = scope.launch {
                combine(registry.activeLeases, registry.recoverySuspended) { leases, suspended -> leases to suspended }
                    .collect { (leases, suspended) ->
                        if (leases.isNotEmpty() || suspended) {
                            bootGrace?.cancel()
                            bootGrace = null
                        }
                        if (leases.isEmpty()) {
                            if (bootGrace == null) stopIfIdle()
                        } else if (Build.VERSION.SDK_INT < 33 ||
                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                        ) {
                            notifications.notify(NOTIFICATION_ID, notification(leases))
                        }
                    }
            }
        } else if (leases.isEmpty() && bootGrace == null) {
            stopIfIdle()
        }
        return START_NOT_STICKY
    }

    private fun stopIfIdle(clearBootRestore: Boolean = false) = registry.stopIfIdle(clearBootRestore) {
        if (stopSelfResult(latestStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun notification(leases: List<ActiveKeepAliveLease>): Notification {
        val single = leases.singleOrNull()
        val detail = when {
            leases.isEmpty() -> getString(R.string.plugin_keepalive_restoring)
            single != null -> single.detail.takeIf { it.isNotBlank() }
            else -> resources.getQuantityString(R.plurals.plugin_keepalive_connections, leases.size, leases.size)
        }
        val open = PendingIntent.getActivity(
            this, NOTIFICATION_ID,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_chat_task)
            .setContentTitle(single?.title?.takeIf { it.isNotBlank() } ?: getString(R.string.plugin_keepalive_title))
            .setContentText(detail)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        const val EXTRA_BOOT_WAKE = "theta_plugin_keepalive_boot_wake"
        const val BOOT_GRACE_MS = 15_000L
        private const val CHANNEL = "plugin_keepalive"
        private const val NOTIFICATION_ID = 8303
        private const val TAG = "ThetaPluginKeepAlive"
    }
}
