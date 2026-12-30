package io.github.bytejuno.thetacore.utility

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import androidx.annotation.RequiresApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal class AndroidDeviceSettings(private val app: Context) : DeviceSettingsBackend {
    override fun nextAlarm() = checkNotNull(app.getSystemService(AlarmManager::class.java)).nextAlarmClock?.triggerTime
    override fun canWrite() = Settings.System.canWrite(app)
    override fun screenTimeoutMs(): Long =
        Settings.System.getLong(app.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)

    override fun setScreenTimeout(seconds: Int) {
        require(seconds in screenTimeoutRange)
        check(canWrite() && Settings.System.putLong(
            app.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, seconds * 1000L,
        ))
    }

    override fun brightness() = Brightness(
        Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS),
        Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC,
    )
    override fun setLevel(value: Int) {
        require(value in 1..255)
        check(canWrite() && Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value))
    }
    override fun setAutomatic(value: Boolean) {
        val mode = if (value) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        check(canWrite() && Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode))
    }
    override fun supportsHotspot() = Build.VERSION.SDK_INT >= 36
    override suspend fun hotspotState(expected: Boolean?): Boolean {
        if (Build.VERSION.SDK_INT < 36) throw UnsupportedOperationException()
        return SystemHotspot.observe(app, expected)
    }
    override suspend fun hotspot(enabled: Boolean): Int {
        if (Build.VERSION.SDK_INT < 36 || !canWrite()) throw SecurityException()
        return SystemHotspot.request(app, enabled)
    }
    override fun show(action: String) {
        val intent = Intent(when (action) {
            "show_alarms" -> AlarmClock.ACTION_SHOW_ALARMS
            "show_timers" -> AlarmClock.ACTION_SHOW_TIMERS
            "show_display" -> Settings.ACTION_DISPLAY_SETTINGS
            "show_bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "show_internet" -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            "show_network" -> Settings.ACTION_WIRELESS_SETTINGS
            else -> throw IllegalArgumentException()
        })
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@RequiresApi(36)
private object SystemHotspot {
    suspend fun observe(app: Context, expected: Boolean?): Boolean {
        val manager = checkNotNull(app.getSystemService(TetheringManager::class.java))
        val observations = Channel<Boolean>(Channel.CONFLATED)
        val callback = object : TetheringManager.TetheringEventCallback {
            override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
                observations.trySend(interfaces.any { it.type == TetheringManager.TETHERING_WIFI })
            }
        }
        manager.registerTetheringEventCallback(app.mainExecutor, callback)
        try {
            var value = observations.receive()
            while (expected != null && expected != value) value = observations.receive()
            return value
        } finally {
            observations.cancel()
            manager.unregisterTetheringEventCallback(callback)
        }
    }

    suspend fun request(app: Context, enable: Boolean): Int = suspendCancellableCoroutine { pending ->
        val manager = checkNotNull(app.getSystemService(TetheringManager::class.java))
        val request = TetheringManager.TetheringRequest.Builder(TetheringManager.TETHERING_WIFI).build()
        fun finish(code: Int) { if (pending.isActive) pending.resume(code) }
        if (!pending.isActive) return@suspendCancellableCoroutine
        if (enable) manager.startTethering(request, app.mainExecutor, object : TetheringManager.StartTetheringCallback {
            override fun onTetheringStarted() = finish(0)
            override fun onTetheringFailed(error: Int) = finish(error)
        }) else manager.stopTethering(request, app.mainExecutor, object : TetheringManager.StopTetheringCallback {
            override fun onStopTetheringSucceeded() = finish(0)
            override fun onStopTetheringFailed(error: Int) = finish(error)
        })
    }
}
