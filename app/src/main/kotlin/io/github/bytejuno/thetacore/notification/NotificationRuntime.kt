package io.github.bytejuno.thetacore.notification

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings

internal object NotificationRuntime {
    @Volatile private var instance: NotificationHistory? = null
    fun history(context: Context): NotificationHistory = instance ?: synchronized(this) {
        instance ?: create(context.applicationContext).also { instance = it }
    }

    private fun create(app: Context): NotificationHistory {
        val preference = NotificationPreference(app.noBackupFilesDir)
        val history = NotificationHistory(permission = {
            app.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(
                ComponentName(app, ThetaNotificationListenerService::class.java)) == true
        }, initiallyEnabled = preference.read(), persistEnabled = preference::write)
        // Android does not require a device operation or prompt to observe this passive setting.
        app.contentResolver.registerContentObserver(Settings.Secure.getUriFor("enabled_notification_listeners"),
            false, object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { history.refresh() }
            })
        history.retainDismissed(io.github.bytejuno.thetacore.personal.AndroidPersonalStore(app)
            .enabled(io.github.bytejuno.thetacore.personal.PersonalSource.HISTORY))
        history.refresh()
        return history
    }
}

internal fun openNotificationAccessSettings(context: Context): Boolean {
    for (action in listOf(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, Settings.ACTION_SETTINGS)) {
        try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (_: ActivityNotFoundException) {
            // Some vendor Settings apps do not expose the specialized activity.
        } catch (_: SecurityException) {
            // Fall back to the ordinary Settings entry without bypassing the platform policy.
        }
    }
    return false
}
