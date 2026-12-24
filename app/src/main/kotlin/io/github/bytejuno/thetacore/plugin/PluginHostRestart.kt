package io.github.bytejuno.thetacore.plugin

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process

/** Restarts the Theta host process cleanly so deferred plugin updates/removals take effect immediately. */
internal fun restartThetaApp(context: Context): Boolean {
    val app = context.applicationContext
    val launch = app.packageManager.getLaunchIntentForPackage(app.packageName) ?: return false
    val component = launch.component ?: return false
    return runCatching {
        val restartIntent = Intent.makeRestartActivityTask(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(restartIntent)
        Handler(Looper.getMainLooper()).postDelayed({
            Process.killProcess(Process.myPid())
        }, 150L)
        true
    }.getOrDefault(false)
}
