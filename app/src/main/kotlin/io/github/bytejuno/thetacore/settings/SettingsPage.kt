package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.thetaSelectionMotion

/** Navigation is shared; each style owns its layout and scroll behavior. */
@Composable
internal fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    canGoBack: Boolean = true,
    compactTopBar: Boolean = false,
    headerAction: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    SettingsBackSurface(onBack, canGoBack) {
        when (LocalThetaThemeTokens.current.uiStyle) {
            UiStyle.HYPER -> MiuixSettingsPage(title, onBack, canGoBack, compactTopBar, headerAction, actions, content)
            UiStyle.MATERIAL3 -> Md3SettingsPage(title, onBack, canGoBack, headerAction, actions, content)
        }
    }
}

/** Leave the selector stationary while replacing just the current results, with one scroll owner. */
@Composable
internal fun SettingsTabBody(selection: Any, spacing: Dp = SettingsGroupSpacing, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().thetaSelectionMotion(selection),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}
