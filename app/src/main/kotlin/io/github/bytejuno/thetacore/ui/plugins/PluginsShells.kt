package io.github.bytejuno.thetacore.ui.plugins

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.settings.Md3SettingsShell
import io.github.bytejuno.thetacore.settings.MiuixSettingsShell
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
internal fun MiuixPluginsShell(
    onBack: () -> Unit, actions: @Composable () -> Unit, tabs: @Composable () -> Unit,
    content: @Composable ColumnScope.(Modifier) -> Unit,
) {
    val strings = uiStrings()
    BackHandler(enabled = LocalThetaPageActive.current, onBack = onBack)
    MiuixSettingsShell(
        title = strings.get(R.string.plugins_title),
        onBack = onBack,
        backDescription = strings.get(R.string.chat_back),
        subtitle = strings.get(R.string.api_level, THETA_API_LEVEL),
        headerAction = actions,
        headerContent = tabs,
        contentUnderTopBar = true,
    ) { content(Modifier.scrollEndHaptic().overScrollVertical()) }
}

@Composable
internal fun Md3PluginsShell(
    onBack: () -> Unit, scroll: ScrollState, actions: @Composable () -> Unit, tabs: @Composable () -> Unit,
    content: @Composable ColumnScope.(Modifier) -> Unit,
) {
    val strings = uiStrings()
    BackHandler(enabled = LocalThetaPageActive.current, onBack = onBack)
    Md3SettingsShell(
        title = strings.get(R.string.plugins_title),
        onBack = onBack,
        scroll = scroll,
        backDescription = strings.get(R.string.chat_back),
        subtitle = strings.get(R.string.api_level, THETA_API_LEVEL),
        headerAction = actions,
        headerContent = tabs,
    ) { content(Modifier) }
}

@Composable
internal fun PluginFilterItem(selected: Boolean, label: String, onClick: () -> Unit) {
    ThetaFilterChip(selected, onClick, label, Modifier.heightIn(min = 48.dp).semantics { role = Role.Tab })
}
