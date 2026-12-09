package io.github.bytejuno.thetacore.plugin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.bytejuno.thetacore.ThetaApplication

class PluginKeepAliveBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val host = context.applicationContext as ThetaApplication
        val policy = host.crashRecovery.policy
        if (policy.skipCode || policy.skipData) {
            host.pluginKeepAlive.suspendForCrashRecovery()
            return
        }
        host.pluginKeepAlive.startBootRestore()
    }
}
