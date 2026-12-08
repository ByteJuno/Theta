package io.github.bytejuno.thetacore.ui.plugins

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.settings.Md3SettingsShell
import io.github.bytejuno.thetacore.settings.MiuixSettingsShell
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.utils.overScrollVertical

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
    ) { content(Modifier.overScrollVertical()) }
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
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> ThetaFilterChip(selected, onClick, label, Modifier.heightIn(min = 48.dp))
        UiStyle.MATERIAL3 -> Md3PluginFilterItem(selected, label, onClick)
    }
}

@Composable
private fun Md3PluginFilterItem(selected: Boolean, label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = selected, onClick = onClick,
        modifier = Modifier.semantics { role = Role.Tab },
        shape = CircleShape,
        color = if (selected) colors.secondaryContainer else Color.Transparent,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
    ) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}
