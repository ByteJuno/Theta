package io.github.bytejuno.thetacore.settings

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsSegmentShapeTest {
    @Test fun segmentedShapesHaveExactOuterAndInnerCornersAtEveryDensity() {
        for (scale in listOf(1f, 2f, 3f)) {
            val density = Density(scale)
            val bounds = Size(300f * scale, 80f * scale)
            for (size in 1..4) for (index in 0 until size) {
                val shape = md3SettingsItemShape(index, size)
                val top = (if (index == 0) 20f else 4f) * scale
                val bottom = (if (index == size - 1) 20f else 4f) * scale
                assertEquals(top, shape.topStart.toPx(bounds, density), 0f)
                assertEquals(top, shape.topEnd.toPx(bounds, density), 0f)
                assertEquals(bottom, shape.bottomStart.toPx(bounds, density), 0f)
                assertEquals(bottom, shape.bottomEnd.toPx(bounds, density), 0f)
            }
        }
    }
}
