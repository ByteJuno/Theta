package io.github.bytejuno.thetacore.settings

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsChoiceTilesTest {
    @Test fun compactAndLargeTypeKeepOptionsReadable() {
        assertEquals(3, choiceColumns(300.dp, 86.dp, 1f, 3))
        assertEquals(2, choiceColumns(300.dp, 86.dp, 1.5f, 3))
        assertEquals(1, choiceColumns(260.dp, 126.dp, 1.6f, 4))
    }

    @Test fun wideLayoutsBalanceRowsAndNeverInventOptions() {
        assertEquals(3, choiceColumns(680.dp, 80.dp, 1f, 6))
        assertEquals(2, choiceColumns(680.dp, 80.dp, 1f, 2))
        assertEquals(0, choiceColumns(680.dp, 80.dp, 1f, 0))
    }
}
