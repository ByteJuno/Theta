package io.github.bytejuno.thetacore.overlay

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator
import io.github.bytejuno.thetacore.ui.theme.ThetaMotion

/** View-based overlay controls use the same timing as the Compose surfaces. No touch interception. */
internal fun View.bindThetaPress(compact: Boolean = false) {
    val easing = PathInterpolator(.2f, 0f, 0f, 1f)
    fun scale(target: Float, durationMs: Int) = ObjectAnimator.ofPropertyValuesHolder(
        this, PropertyValuesHolder.ofFloat(View.SCALE_X, target), PropertyValuesHolder.ofFloat(View.SCALE_Y, target)
    ).apply {
        duration = durationMs.toLong()
        interpolator = easing
    }
    stateListAnimator = if (!ValueAnimator.areAnimatorsEnabled()) null else StateListAnimator().apply {
        addState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
            scale(if (compact) .955f else .985f, ThetaMotion.PRESS))
        addState(intArrayOf(), scale(1f, ThetaMotion.CONTROL))
    }
}
