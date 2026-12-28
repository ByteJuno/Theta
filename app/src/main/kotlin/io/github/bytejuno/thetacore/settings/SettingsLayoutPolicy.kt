package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val SettingsGroupSpacing = 12.dp
internal val SettingsEdgeInset = 12.dp

/** Include the centering gutter once, even inside split panes. */
@Composable
internal fun settingsContentInset(): Dp = LocalSettingsSidePadding.current + SettingsEdgeInset

@Composable
internal fun settingsPagePadding(): PaddingValues {
    val inset = settingsContentInset()
    return PaddingValues(start = inset, end = inset, top = 4.dp, bottom = 24.dp)
}

/** The reference keeps two columns on phones and caps large panes at four. */
internal fun settingsGridColumns(width: Dp, target: Dp): Int =
    (width / target).toInt().coerceIn(2, 4)

internal val SettingsWideBreakpoint = 600.dp
internal val SettingsShortHeightBreakpoint = 480.dp
internal val SettingsDialogMaxWidth = 420.dp
internal val SettingsWideDialogMaxWidth = 520.dp
internal val SettingsBottomSheetMaxWidth = 640.dp

/** Symmetric inner padding applied by full-width scroll containers to center readable content on wide windows. */
internal val LocalSettingsSidePadding = compositionLocalOf { 0.dp }

internal fun isCompactSettingsTopBar(
    availableWidthPx: Float,
    availableHeightPx: Float,
    unscaledDensity: Float,
): Boolean {
    val safeDensity = unscaledDensity.coerceAtLeast(0.01f)
    val widthDp = availableWidthPx / safeDensity
    val heightDp = availableHeightPx / safeDensity
    return widthDp >= SettingsWideBreakpoint.value || heightDp < SettingsShortHeightBreakpoint.value
}

internal fun settingsHorizontalCenterPadding(
    availableWidth: Dp,
    maxContentWidth: Dp = SettingsReadingWidth,
): Dp = ((availableWidth - maxContentWidth) / 2).coerceAtLeast(0.dp)

@Composable
internal fun rememberSettingsBodySafeInsets(): WindowInsets =
    WindowInsets.displayCutout.union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)

@Composable
internal fun rememberSettingsHorizontalSafeInsets(): WindowInsets =
    WindowInsets.displayCutout.union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Horizontal)
