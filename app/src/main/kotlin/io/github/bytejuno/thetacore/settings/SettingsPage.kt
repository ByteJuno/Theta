package io.github.bytejuno.thetacore.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.UiStyle

/** Navigation is shared; each style owns its layout and scroll behavior. */
@Composable
internal fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    canGoBack: Boolean = true,
    headerAction: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(enabled = LocalThetaPageActive.current) { if (canGoBack) onBack() }
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixSettingsPage(title, onBack, canGoBack, headerAction, actions, content)
        UiStyle.MATERIAL3 -> Md3SettingsPage(title, onBack, canGoBack, headerAction, actions, content)
    }
}
