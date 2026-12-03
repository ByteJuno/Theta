package io.github.bytejuno.thetacore.screen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min

/**
 * Clean-room Set-of-Mark (SoM) visual annotator for screen captures.
 * Projects indexed UI node bounds from original display coordinates onto the target bitmap,
 * drawing role-colored outlines and compact high-contrast numeric tags (#0, #1, ...) so VLMs
 * can directly bind visual elements to node indices.
 */
internal data class AnnotationBox(
    val index: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val color: Int,
)

internal object ScreenAnnotator {
    private const val MAX_ANNOTATED_MARKS = 80
    private const val COLOR_EDITABLE = 0xFF10A34A.toInt()    // Green
    private const val COLOR_CLICKABLE = 0xFF2563EB.toInt()   // Blue
    private const val COLOR_SCROLLABLE = 0xFFD97706.toInt()  // Amber
    private const val COLOR_INFO = 0xFF6B7280.toInt()        // Slate

    /** Pure coordinate projection helper so layout logic is testable on any JVM host. */
    internal fun computeBoxes(
        nodes: List<IndexedScreenNode>,
        displayWidth: Int,
        displayHeight: Int,
        bitmapWidth: Int,
        bitmapHeight: Int,
    ): List<AnnotationBox> {
        if (nodes.isEmpty() || displayWidth <= 0 || displayHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
            return emptyList()
        }
        val scaleX = bitmapWidth.toFloat() / displayWidth.toFloat()
        val scaleY = bitmapHeight.toFloat() / displayHeight.toFloat()
        val displayArea = displayWidth.toLong() * displayHeight.toLong()
        val out = ArrayList<AnnotationBox>(min(nodes.size, MAX_ANNOTATED_MARKS))
        for (indexed in nodes) {
            if (out.size >= MAX_ANNOTATED_MARKS) break
            val n = indexed.node
            val interactive = n.clickable || n.longClickable || n.editable || n.checkable || n.scrollable || n.clickBounds != null
            if (!interactive) continue
            // Skip full-screen root containers that would draw an unhelpful border around everything.
            if (n.scrollable && !n.clickable && !n.editable && n.bounds.area >= (displayArea * 85L) / 100L) continue
            val left = (n.left * scaleX).coerceIn(0f, bitmapWidth.toFloat() - 1f)
            val top = (n.top * scaleY).coerceIn(0f, bitmapHeight.toFloat() - 1f)
            val right = (n.right * scaleX).coerceIn(left + 1f, bitmapWidth.toFloat())
            val bottom = (n.bottom * scaleY).coerceIn(top + 1f, bitmapHeight.toFloat())
            if (right - left < 6f || bottom - top < 6f) continue
            val color = when {
                n.editable -> COLOR_EDITABLE
                n.clickable || n.longClickable || n.checkable || n.clickBounds != null -> COLOR_CLICKABLE
                n.scrollable -> COLOR_SCROLLABLE
                else -> COLOR_INFO
            }
            out += AnnotationBox(indexed.index, left, top, right, bottom, color)
        }
        return out
    }

    /** Returns a newly allocated mutable bitmap with SoM overlays; caller must recycle it. */
    fun render(
        source: Bitmap,
        nodes: List<IndexedScreenNode>,
        displayWidth: Int,
        displayHeight: Int,
    ): Bitmap? {
        val boxes = computeBoxes(nodes, displayWidth, displayHeight, source.width, source.height)
        if (boxes.isEmpty()) return null
        val mutable = source.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val canvas = Canvas(mutable)
        val minDim = min(source.width, source.height).toFloat()
        val strokeWidth = max(2f, minDim / 360f)
        val textSize = max(16f, minDim / 42f)
        val padH = max(4f, textSize * 0.28f)
        val padV = max(2f, textSize * 0.16f)
        val corner = max(3f, textSize * 0.2f)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            typeface = Typeface.DEFAULT_BOLD
        }
        val fm = textPaint.fontMetrics
        val badgeHeight = (fm.descent - fm.ascent) + padV * 2f

        for (box in boxes) {
            borderPaint.color = box.color
            borderPaint.alpha = 215
            canvas.drawRoundRect(RectF(box.left, box.top, box.right, box.bottom), corner, corner, borderPaint)

            val label = box.index.toString()
            val labelWidth = textPaint.measureText(label) + padH * 2f
            val badgeLeft = box.left.coerceIn(0f, max(0f, source.width - labelWidth))
            val badgeTop = box.top.coerceIn(0f, max(0f, source.height - badgeHeight))
            val badgeRect = RectF(badgeLeft, badgeTop, badgeLeft + labelWidth, badgeTop + badgeHeight)
            badgeFillPaint.color = box.color
            badgeFillPaint.alpha = 235
            canvas.drawRoundRect(badgeRect, corner, corner, badgeFillPaint)
            val baseline = badgeRect.top + padV - fm.ascent
            canvas.drawText(label, badgeRect.left + padH, baseline, textPaint)
        }
        return mutable
    }
}
