package io.github.bytejuno.thetacore.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

/**
 * Minimal 1x1 transparent outside-touch sentinel mounted ONLY while Display-0 screen control is
 * active AND [FloatingProgressWindow] is not currently attached (mutual exclusion).
 *
 * Uses `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_WATCH_OUTSIDE_TOUCH` (never
 * `FLAG_NOT_TOUCHABLE`, which suppresses `ACTION_OUTSIDE` on Android 13–17).
 */
internal class MainScreenTouchWatcherWindow(
    private val context: Context,
    private val onOutsideTouch: () -> Unit,
) {
    private var host: OverlayWindowHost? = null
    private var view: View? = null

    val isAttached: Boolean get() = view != null

    fun setActive(active: Boolean) {
        if (!active) {
            remove()
            return
        }
        val resolved = resolveOverlayHost(context)
        if (view != null && host?.windowType == resolved.windowType) return
        remove()
        try {
            val sentinel = object : View(resolved.context) {
                init {
                    alpha = 0f
                    setWillNotDraw(true)
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }

                override fun onTouchEvent(event: MotionEvent): Boolean {
                    if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                        onOutsideTouch()
                    }
                    return false
                }
            }
            val params = WindowManager.LayoutParams(
                1,
                1,
                resolved.windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                alpha = 0f
            }
            resolved.manager.addView(sentinel, params)
            host = resolved
            view = sentinel
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Touch watcher unavailable: ${error.javaClass.simpleName}")
            remove()
        }
    }

    fun remove() {
        val current = view ?: return
        val manager = host?.manager
        view = null
        host = null
        try {
            manager?.removeViewImmediate(current)
        } catch (error: RuntimeException) {
            android.util.Log.w("ThetaOverlay", "Touch watcher already detached: ${error.javaClass.simpleName}")
        }
    }
}
