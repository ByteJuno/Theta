package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun Md3SessionDrawer(content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    BoxWithConstraints {
        ModalDrawerSheet(
            modifier = Modifier.width(minOf(316.dp, maxWidth * .84f)).fillMaxHeight(),
            drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            drawerShape = RoundedCornerShape(topEnd = tokens.drawerCorner, bottomEnd = tokens.drawerCorner),
            content = content,
        )
    }
}
