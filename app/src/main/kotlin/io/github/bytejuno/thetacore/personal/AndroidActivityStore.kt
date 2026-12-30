package io.github.bytejuno.thetacore.personal

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageStatsManager
import android.content.Context
import androidx.core.content.edit
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import kotlinx.serialization.json.JsonObject

internal fun ActivityKind.permission(): String? = when {
    this == ActivityKind.LOCATION -> Manifest.permission.ACCESS_COARSE_LOCATION
    isUsage || this == ActivityKind.ENVIRONMENT -> null
    else -> "android.permission.health." + checkNotNull(healthPermission)
}

internal class AndroidActivityStore(private val app: Context) : ActivityStore {
    private val prefs get() = app.getSharedPreferences("activity_sources", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    fun granted(kind: ActivityKind): Boolean {
        if (kind == ActivityKind.ENVIRONMENT) return true
        if (kind.isUsage) {
            return app.getSystemService(AppOpsManager::class.java)?.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName) == AppOpsManager.MODE_ALLOWED
        }
        if (kind.healthPermission != null && Build.VERSION.SDK_INT < 34) return false
        return app.checkSelfPermission(requireNotNull(kind.permission())) == PackageManager.PERMISSION_GRANTED
    }

    fun toggle(kind: ActivityKind, value: Boolean) {
        prefs.edit { putBoolean(kind.key, value && granted(kind)) }
    }

    override fun allowed(kind: ActivityKind) = prefs.getBoolean(kind.key, false) && granted(kind)

    override suspend fun read(query: ActivityQuery, start: Long, end: Long): JsonObject {
        check(allowed(query.kind))
        return when {
            query.kind == ActivityKind.ENVIRONMENT -> readEnvironment(app)
            query.kind.isUsage -> {
                val manager = checkNotNull(app.getSystemService(UsageStatsManager::class.java))
                // Look back to account for an app already visible when the requested window began.
                val durations = query.kind == ActivityKind.USAGE
                val events = checkNotNull(manager.queryEvents(if (durations) start - 3600000L else start, end))
                val changes = sequence {
                    val event = Event()
                    while (events.getNextEvent(event)) {
                        val time = event.timeStamp
                        if (!durations) {
                            if (event.eventType == Event.ACTIVITY_RESUMED) {
                                event.packageName?.let { yield(UsageChange(it, time, true)) }
                            }
                            continue
                        }
                        when (event.eventType) {
                            Event.ACTIVITY_RESUMED, Event.ACTIVITY_PAUSED, Event.ACTIVITY_STOPPED ->
                                event.packageName?.let {
                                    yield(UsageChange(it, time, event.eventType == Event.ACTIVITY_RESUMED, event.className.orEmpty()))
                                }
                            Event.DEVICE_SHUTDOWN, Event.DEVICE_STARTUP, Event.SCREEN_NON_INTERACTIVE ->
                                yield(UsageChange("", time, false))
                        }
                    }
                }
                usageReport(changes, query, start, end)
            }
            query.kind == ActivityKind.LOCATION -> {
                check(app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                val manager = checkNotNull(app.getSystemService(LocationManager::class.java))
                val positions = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER).mapNotNull { provider ->
                    if (!manager.hasProvider(provider)) return@mapNotNull null
                    val item = manager.getLastKnownLocation(provider) ?: return@mapNotNull null
                    CachedPosition(item.time, SystemClock.elapsedRealtime() - item.elapsedRealtimeNanos / 1000000L,
                        item.latitude, item.longitude, item.accuracy)
                }
                positionReport(positions, start, end)
            }
            Build.VERSION.SDK_INT >= 34 -> readHealthSummary(app, query.kind, start, end)
            else -> error("Health Connect unavailable")
        }
    }
}
