package io.github.bytejuno.thetacore.settings

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

internal fun ComposeTestRule.chooseSetting(title: String, option: String) {
    onNodeWithText(title).performScrollTo().performClick()
    mainClock.advanceTimeBy(800)
    waitForIdle()
    val item = onNodeWithText(option)
    if (hasAnyAncestor(hasScrollAction()).matches(item.fetchSemanticsNode())) item.performScrollTo()
    item.assertIsDisplayed().performClick()
    mainClock.advanceTimeBy(800)
    waitForIdle()
}
