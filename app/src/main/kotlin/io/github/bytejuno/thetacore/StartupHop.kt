package io.github.bytejuno.thetacore

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.time.Duration
import java.time.Instant

// The system starts the vector before the activity draws. Never replay a completed jump.
internal fun remainingHopMs(start: Instant?, duration: Duration?, now: Instant): Long {
    if (start == null || duration == null) return 0L
    val elapsed = Duration.between(start, now).toMillis().coerceAtLeast(0L)
    return (duration.toMillis().coerceIn(0L, 600L) - elapsed).coerceAtLeast(0L)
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
        if (splash.iconView == null || isFinishing || isDestroyed || !ValueAnimator.areAnimatorsEnabled()) {
            splash.remove()
            lifecycle.removeObserver(cleanup)
            return@setOnExitAnimationListener
        }
        val animator = ValueAnimator.ofFloat(1f, 0f).apply {
            startDelay = remainingHopMs(splash.iconAnimationStart, splash.iconAnimationDuration, Instant.now())
            duration = 140L
            addUpdateListener { splash.alpha = it.animatedValue as Float }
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
