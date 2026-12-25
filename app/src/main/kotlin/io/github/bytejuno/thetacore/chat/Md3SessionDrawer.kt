package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp

@Composable
internal fun Md3SessionDrawer(
    docked: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val drawerColor = MaterialTheme.colorScheme.surfaceContainerLow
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
                modifier = Modifier.width(minOf(340.dp, maxWidth * .84f)).fillMaxHeight(),
                drawerContainerColor = drawerColor,
                drawerShape = RoundedCornerShape(topEnd = tokens.drawerCorner, bottomEnd = tokens.drawerCorner),
                content = content,
            )
        }
    }
}
