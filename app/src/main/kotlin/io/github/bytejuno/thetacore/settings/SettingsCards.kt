package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import io.github.bytejuno.thetacore.ui.theme.ThetaIconTile
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaInGlassOverlay
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.UiStyle
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import top.yukonga.miuix.kmp.squircle.squircleSurface

// Limit form line lengths on tablets while keeping scroll viewports full width.
internal val SettingsReadingWidth = 840.dp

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
internal fun SettingsItemGroup(size: Int, radioGroup: Boolean = false, item: @Composable (Int) -> Unit) {
    if (size <= 0) return
    val group: @Composable () -> Unit = {
        when (LocalThetaThemeTokens.current.uiStyle) {
            UiStyle.HYPER -> MiuixItemGroup(size, item)
            UiStyle.MATERIAL3 -> Md3ItemGroup(size, item)
        }
    }
    if (radioGroup) {
        Box(Modifier.fillMaxWidth().selectableGroup()) { group() }
    } else {
        group()
    }
}

@Composable
internal fun SettingsRadioGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup(), content = content)
}

/** A single independently keyed lazy row. Gutters belong to the list, never to the row. */
@Composable
internal fun SettingsListItem(index: Int, count: Int, content: @Composable () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val fill = when {
        tokens.hyper && LocalThetaInGlassOverlay.current -> if (dark) colors.surfaceContainerHigh else colors.surfaceContainerLow
        dark -> colors.surfaceContainerLow
        else -> colors.surfaceContainerLowest
    }
    val first = index == 0
    val last = index == count - 1
    if (tokens.hyper) {
        val radius = tokens.cardCorner
        WithSafeSquircle {
            val surface = if (first || last) Modifier.squircleSurface(
                color = fill,
                topStart = if (first) radius else 0.dp,
                topEnd = if (first) radius else 0.dp,
                bottomStart = if (last) radius else 0.dp,
                bottomEnd = if (last) radius else 0.dp,
            ) else Modifier.background(fill)
            Column(Modifier.fillMaxWidth().then(surface)) { content() }
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(top = if (first) 0.dp else 2.dp),
            shape = md3SettingsItemShape(index, count, tokens.cornerScale),
            color = fill,
            contentColor = colors.onSurface,
        ) { Column { content() } }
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
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 440.dp)
        .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaIconTile(icon, Modifier.padding(bottom = 4.dp), size = 48.dp)
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (!message.isNullOrBlank()) Text(message, style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            ThetaPrimaryButton(onClick = onAction, enabled = actionEnabled, modifier = Modifier.padding(top = 8.dp)) {
                Text(actionLabel, textAlign = TextAlign.Center)
            }
        }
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
        UiStyle.MATERIAL3 -> Md3Link(title, detail, icon, enabled, leadingContent, iconTint = iconTint, onClick = onClick)
    }
}
