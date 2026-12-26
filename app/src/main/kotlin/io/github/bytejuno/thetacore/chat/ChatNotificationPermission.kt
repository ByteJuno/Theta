package io.github.bytejuno.thetacore.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal fun warmChatNotifications(context: Context) {
    if (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
    context.getSharedPreferences("chat_notifications", Context.MODE_PRIVATE)
}

internal fun requestChatNotificationsOnce(context: Context, request: () -> Unit) {
    if (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
    val preferences = context.getSharedPreferences("chat_notifications", Context.MODE_PRIVATE)
    if (preferences.getBoolean("requested", false)) return
    preferences.edit().putBoolean("requested", true).apply()
    runCatching(request).onFailure { android.util.Log.w("ThetaChat", "Notification request unavailable") }
}
