package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.UiStyle

// Limit form line lengths on tablets while keeping scroll viewports full width.
internal val SettingsReadingWidth = 800.dp

@Composable
internal fun SettingsSectionTitle(text: String) {
    Box(Modifier.semantics(mergeDescendants = true) { heading() }) {
        when (LocalThetaThemeTokens.current.uiStyle) {
            UiStyle.HYPER -> MiuixSectionTitle(text)
            UiStyle.MATERIAL3 -> Md3SectionTitle(text)
        }
    }
}

@Composable
internal fun SettingsCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixSettingsCard(modifier = modifier, content = content)
        UiStyle.MATERIAL3 -> Md3SettingsCard(modifier = modifier, content = content)
    }
}

@Composable
internal fun SettingsItemGroup(size: Int, item: @Composable (Int) -> Unit) {
    if (size <= 0) return
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixItemGroup(size, item)
        UiStyle.MATERIAL3 -> Md3ItemGroup(size, item)
    }
}

@Composable
internal fun SettingsHintText(text: String) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixHintText(text)
        UiStyle.MATERIAL3 -> Md3HintText(text)
    }
}

@Composable
internal fun SettingsCardDivider(
    insetStart: Dp = LocalThetaThemeTokens.current.pageInset,
    insetEnd: Dp = if (insetStart == 0.dp) 0.dp else 16.dp,
) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixCardDivider(insetStart, insetEnd)
        UiStyle.MATERIAL3 -> Md3CardDivider(insetStart, insetEnd)
    }
}

@Composable
internal fun SettingsRadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixRadioRow(label, selected, enabled, subtitle, onClick = onClick)
        UiStyle.MATERIAL3 -> Md3RadioRow(label, selected, enabled, subtitle, onClick = onClick)
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
    switchModifier: Modifier = Modifier,
) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixSwitchRow(title, checked, onCheckedChange, subtitle, enabled, switchModifier)
        UiStyle.MATERIAL3 -> Md3SwitchRow(title, checked, onCheckedChange, subtitle, enabled, switchModifier)
    }
}

@Composable
internal fun SettingsStatusBadge(label: String, positive: Boolean) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixStatusBadge(label, positive)
        UiStyle.MATERIAL3 -> Md3StatusBadge(label, positive)
    }
}

@Composable
internal fun SettingsEmptyStateCard(
    icon: Int,
    title: String,
    message: String? = null,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixEmptyStateCard(icon, title, message, actionLabel, actionEnabled, onAction)
        UiStyle.MATERIAL3 -> Md3EmptyStateCard(icon, title, message, actionLabel, actionEnabled, onAction)
    }
}

@Composable
internal fun SettingsLink(
    title: String,
    summary: String?,
    icon: Int? = null,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    iconTint: Color? = null,
    onClick: () -> Unit,
) {
    val detail = summary?.trim()?.takeUnless { it.isEmpty() || it == title.trim() }
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixLink(title, detail, icon, enabled, leadingContent, iconTint = iconTint, onClick = onClick)
        UiStyle.MATERIAL3 -> Md3Link(title, detail, icon, enabled, leadingContent, onClick = onClick)
    }
}
