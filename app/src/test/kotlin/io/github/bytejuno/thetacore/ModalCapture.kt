package io.github.bytejuno.thetacore

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot

internal fun SemanticsNodeInteractionsProvider.modalCaptureTarget(): SemanticsNodeInteraction =
    onNode(isRoot() and (isDialog() or hasAnyDescendant(isDialog())))
