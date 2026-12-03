package io.github.bytejuno.thetacore.overlay

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.ImageView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.screen.virtualdisplay.CaptureFrame
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VirtualDisplayPreviewPanelTest {
    private fun render(name: String, scale: Float) {
        val app = RuntimeEnvironment.getApplication()
        val config = android.content.res.Configuration(app.resources.configuration).apply { fontScale = scale }
        val context = app.createConfigurationContext(config)
        val panel = VirtualDisplayPreviewPanel(context)
        val bitmap = Bitmap.createBitmap(64, 128, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLACK)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        bitmap.recycle()
        panel.showFrame(CaptureFrame(bytes, 64, 128, true))
        assertEquals(app.getString(R.string.virtual_preview_secure), panel.notice.text.toString())
        assertEquals(View.VISIBLE, panel.notice.visibility)
        val image = panel.getChildAt(0) as ImageView
        val previous = (image.drawable as android.graphics.drawable.BitmapDrawable).bitmap
        panel.showFrame(CaptureFrame(bytes, 64, 128, false))
        assertTrue(previous.isRecycled); assertEquals(View.GONE, panel.notice.visibility)
        panel.showFrame(CaptureFrame(bytes, 64, 128, true))
        panel.setBackgroundColor(if (name.contains("dark")) android.graphics.Color.DKGRAY else android.graphics.Color.WHITE)
        panel.measure(View.MeasureSpec.makeMeasureSpec(296, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        assertTrue(panel.takeover.height >= 48)
        assertEquals(0, panel.takeover.layout.getEllipsisCount(panel.takeover.layout.lineCount - 1))
        System.getenv("THETA_UI_EVIDENCE")?.let { output ->
            val rendered = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
            try {
                panel.draw(Canvas(rendered))
                java.io.File(output, "$name.png").outputStream().use { rendered.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally { rendered.recycle() }
        }
        val last = (image.drawable as android.graphics.drawable.BitmapDrawable).bitmap
        panel.showFrame(null); assertNull(image.drawable); assertTrue(last.isRecycled)
    }
    @Test fun englishProtectedPreviewAndPixelDisposal() = render("preview-en-light", 1f)
    @Test @Config(qualifiers = "zh-w320dp-h800dp-night-mdpi")
    fun chineseProtectedPreviewLargeFont() = render("preview-zh-dark-large", 1.6f)
}
