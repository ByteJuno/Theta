package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import io.github.bytejuno.thetacore.R

/** Bundled ligature-free JetBrains Mono for reliable code, table, and console alignment. */
internal val ThetaMonospace = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
)

internal val EditorialLineHeightStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

internal fun TextStyle.tabularNums(): TextStyle = copy(fontFeatureSettings = "tnum")
