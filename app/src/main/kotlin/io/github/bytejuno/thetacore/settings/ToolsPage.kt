package io.github.bytejuno.thetacore.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens

@Composable
internal fun ToolsPage(title: String, back: () -> Unit, actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    BackHandler(enabled = LocalThetaPageActive.current) { back() }
    if (LocalThetaThemeTokens.current.hyper) {
        MiuixSettingsShell(title, back, headerAction = actions, content = content)
    } else {
        Md3SettingsShell(title, back, rememberScrollState(), headerAction = actions, content = content)
    }
}
