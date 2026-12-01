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
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Only the opt-in bit is persisted, in Android's non-backup directory. */
internal class NotificationPreference(directory: File) {
    private val file = File(directory, "notification-history-enabled")
    fun read(): Boolean = try {
        file.inputStream().use { it.read() == 1 && it.read() == -1 }
    } catch (_: IOException) { false }

    fun write(enabled: Boolean) {
        val pending = File(file.parentFile, "${file.name}.pending")
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(pending).use { stream ->
                stream.write(if (enabled) 1 else 0)
                stream.fd.sync()
            }
            // Same atomic replacement used by the host's existing preference stores. Fail closed
            // on unsupported filesystems; do not fall back to a torn overwrite of the opt-in bit.
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (error: IOException) {
            // Do not leave a previously enabled preference after a failed disable write.
            if (!enabled) file.delete()
            throw error
        } finally { pending.delete() }
    }
}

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
