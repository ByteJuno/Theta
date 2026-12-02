package io.github.bytejuno.thetacore.overlay

import android.content.Context
import android.provider.Settings
import android.view.WindowManager
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService

internal data class OverlayWindowHost(
    val context: Context,
    val manager: WindowManager,
    val windowType: Int,
)

/**
 * Prefer TYPE_ACCESSIBILITY_OVERLAY when Theta's accessibility service is connected
 * (exempt from SYSTEM_ALERT_WINDOW and filtered out of AccessibilityService.takeScreenshot),
 * falling back to TYPE_APPLICATION_OVERLAY for root-only setups.
 */
internal fun resolveOverlayHost(fallback: Context): OverlayWindowHost {
    val accessibility = ThetaAccessibilityService.connected
    if (accessibility != null) {
        val wm = accessibility.getSystemService(WindowManager::class.java)
        if (wm != null) {
            return OverlayWindowHost(
                context = accessibility,
                manager = wm,
                windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            )
        }
    }
    return OverlayWindowHost(
        context = fallback,
        manager = fallback.getSystemService(WindowManager::class.java),
        windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    )
}

internal fun hasOverlayPermission(context: Context): Boolean =
    ThetaAccessibilityService.connected != null || Settings.canDrawOverlays(context)
