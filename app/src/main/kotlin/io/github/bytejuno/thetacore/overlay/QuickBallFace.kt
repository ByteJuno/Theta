package io.github.bytejuno.thetacore.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.ImageButton
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import io.github.bytejuno.thetacore.ui.theme.thetaMascotResource
import kotlin.math.roundToInt

/** The sheet and the actual shortcut use the same mascot, rim and touch insets. */
internal class QuickBallFace(context: Context) : ImageButton(context) {
    private var inset = 0
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var primary = 0
    private var surface = 0

    fun bind(style: BallOptions, palette: OverlayThemePalette) {
        setImageResource(thetaMascotResource(palette.dark))
        imageTintList = null
        scaleType = ImageView.ScaleType.FIT_CENTER
        inset = context.dp((style.targetSize - style.diameter) / 2)
        val padding = inset + context.dp((style.diameter * .145f).roundToInt())
        setPadding(padding, padding, padding, padding)
        primary = palette.primary
        surface = palette.surface
        val disk = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(surface)
        }
        val ripple = RippleDrawable(ColorStateList.valueOf(palette.ripple()), disk,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(android.graphics.Color.WHITE) })
        background = if (inset == 0) ripple else InsetDrawable(ripple, inset)
        elevation = context.dp(5).toFloat()
        outlineSpotShadowColor = palette.shadowTint
        outlineAmbientShadowColor = palette.shadowTint
        rim.strokeWidth = context.dp(2).toFloat()
        updateGradient(width, height)
    }

    private fun updateGradient(w: Int, h: Int) {
        if (w == 0 || h == 0) return
        rim.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(
            primary, ColorUtils.blendARGB(surface, primary, .13f), ColorUtils.blendARGB(surface, primary, .75f)
        ), null, Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGradient(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val radius = minOf(width, height) / 2f - inset
        canvas.drawCircle(width / 2f, height / 2f, radius - rim.strokeWidth / 2, rim)
        super.onDraw(canvas)
    }
}
