package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

internal val LocalSystemDensity = staticCompositionLocalOf<Density?> { null }
private val LocalMessagePercent = staticCompositionLocalOf { 100 }

/** Always start previews from the device density, even inside an already scaled page. */
@Composable
internal fun DisplayScaling(sizes: DisplaySizes, content: @Composable () -> Unit) {
    val device = LocalSystemDensity.current ?: LocalDensity.current
    val density = remember(device, sizes.interfacePercent) {
        if (sizes.interfacePercent == 100) device
        else Density(device.density * (sizes.interfacePercent / 100f), device.fontScale)
    }
    CompositionLocalProvider(LocalSystemDensity provides device, LocalDensity provides density,
        LocalMessagePercent provides sizes.messagePercent, content = content)
}

/** Scale text alone in the built-in chat renderer. Leave control sizes and the composer alone. */
@Composable
internal fun MessageTextSize(content: @Composable () -> Unit) {
    val base = LocalDensity.current
    val percent = LocalMessagePercent.current
    val density = remember(base, percent) {
        if (percent == 100) base else Density(base.density, base.fontScale * (percent / 100f))
    }
    CompositionLocalProvider(LocalDensity provides density, content = content)
}
