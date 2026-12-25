package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

@Composable
internal fun MiuixSessionDrawer(
    docked: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val drawerColor = if (isDark) colors.surfaceContainerLow else colors.surfaceContainer
    if (docked) {
        ModalDrawerSheet(
            modifier = Modifier.fillMaxSize(),
            drawerContainerColor = drawerColor,
            drawerShape = RectangleShape,
            content = content,
        )
    } else {
        BoxWithConstraints {
            ModalDrawerSheet(
                modifier = Modifier.width(minOf(316.dp, maxWidth * .84f)).fillMaxHeight(),
                drawerContainerColor = drawerColor,
                drawerShape = RectangleShape,
                content = content,
            )
        }
    }
}
