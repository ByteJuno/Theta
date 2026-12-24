package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThetaCornersTest {
    @Test
    fun everyStyleGrowsFromTheSmallestRoleToTheLargest() {
        for (style in UiStyle.entries) {
            val sizes = Corner.entries.map { it.size(style, 1f).value }
            assertEquals("$style ladder is out of order", sizes.sorted(), sizes)
            assertTrue(sizes.first() > 0f)
        }
    }

    @Test
    fun cornerScaleReachesEveryRole() {
        for (style in UiStyle.entries) for (role in Corner.entries) {
            assertEquals(role.size(style, 1f).value * 0.5f, role.size(style, 0.5f).value, 0.001f)
            assertEquals(0.dp, role.size(style, 0f))
        }
    }

    @Test
    fun materialDefaultsReadTheSameLadder() {
        for (style in UiStyle.entries) {
            val shapes = themeShapes(style, 1f)
            assertEquals(RoundedCornerShape(Corner.CONTROL.size(style, 1f)), shapes.small)
            assertEquals(RoundedCornerShape(Corner.CARD.size(style, 1f)), shapes.large)
            assertEquals(RoundedCornerShape(Corner.SHEET.size(style, 1f)), shapes.extraLarge)
        }
    }
}
