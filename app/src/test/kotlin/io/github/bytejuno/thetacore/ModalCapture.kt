package io.github.bytejuno.thetacore

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot

internal fun SemanticsNodeInteractionsProvider.modalCaptureTarget(): SemanticsNodeInteraction {
    val dialog = onNode(isDialog()).assertIsDisplayed()
    return if (onAllNodes(isRoot()).fetchSemanticsNodes().size == 1) onNode(isRoot()) else dialog
}
