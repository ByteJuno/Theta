package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens

@Composable
internal fun MiuixSessionDrawer(content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    BoxWithConstraints {
        ModalDrawerSheet(
            modifier = Modifier.width(minOf(316.dp, maxWidth * .84f)).fillMaxHeight(),
            drawerContainerColor = LocalThetaThemeTokens.current.canvas,
            drawerShape = RoundedCornerShape(topEnd = tokens.drawerCorner, bottomEnd = tokens.drawerCorner),
            content = content,
        )
    }
}
