package io.github.bytejuno.thetacore

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.sin

internal const val HOP_DURATION_MS = 460L

internal data class HopFrame(val lift: Float, val stretch: Float, val alpha: Float)

// Distances are fractions of the system icon view. The inset artwork occupies 56% of it.
internal fun startupHopFrame(ms: Float): HopFrame {
    fun phase(start: Int, length: Int) = ((ms - start) / length).coerceIn(0f, 1f)
    fun pulse(t: Float) = 4f * t * (1f - t)
    val flight = phase(80, 240)
    val rebound = phase(368, 68)
    val lift = .125f * pulse(flight) + .018f * pulse(rebound)
    val stretch = -.085f * pulse(phase(0, 80)) +
        .045f * sin(2 * Math.PI * flight).toFloat() -
        .105f * pulse(phase(320, 48))
    val fade = phase(360, 100)
    return HopFrame(lift, stretch, 1f - fade * fade * (3f - 2f * fade))
}

internal fun ComponentActivity.installStartupHop() {
    if (!ValueAnimator.areAnimatorsEnabled()) return
    var running: ValueAnimator? = null
    val cleanup = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            splashScreen.clearOnExitAnimationListener()
            running?.cancel()
        }
    }
    lifecycle.addObserver(cleanup)
    splashScreen.setOnExitAnimationListener { splash ->
        val icon = splash.iconView
        if (icon == null || isFinishing || isDestroyed || !ValueAnimator.areAnimatorsEnabled()) {
            splash.remove()
            lifecycle.removeObserver(cleanup)
            return@setOnExitAnimationListener
        }
        val animator = ValueAnimator.ofFloat(0f, HOP_DURATION_MS.toFloat()).apply {
            duration = HOP_DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val frame = startupHopFrame(it.animatedValue as Float)
                // Offset the center pivot so compression keeps the bottom edge planted.
                icon.translationY = -icon.height * (frame.lift + .28f * frame.stretch)
                icon.scaleY = 1f + frame.stretch
                icon.scaleX = 1f / icon.scaleY
                splash.alpha = frame.alpha
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    running = null
                    splash.remove()
                    lifecycle.removeObserver(cleanup)
                }
            })
        }
        running = animator
        animator.start()
    }
}
