package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThetaMascotTest {
    @Test fun mascotKeepsTransparentCornersAndContrastingEyesAtMenuAndAboutSizes() {
        val context = RuntimeEnvironment.getApplication()
        for (dark in listOf(false, true)) {
            val icon = requireNotNull(context.getDrawable(thetaMascotResource(dark)))
            for (size in listOf(20, 88)) {
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                icon.setBounds(0, 0, size, size)
                icon.draw(Canvas(bitmap))
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
                val face = Color.red(bitmap.getPixel(size / 2, size / 2))
                val eye = Color.red(bitmap.getPixel(size * 36 / 80, size * 43 / 80))
                assertTrue(if (dark) face - eye > 80 else eye - face > 80)
            }
        }
    }
}
