package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.RadioButton as MiuixRadioButton
import top.yukonga.miuix.kmp.basic.RadioButtonDefaults as MiuixRadioButtonDefaults
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.SwitchDefaults as MiuixSwitchDefaults
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun Modifier.hyperPressScale(enabled: Boolean, source: InteractionSource): Modifier {
    if (!LocalThetaThemeTokens.current.hyper || !enabled) return this
    val mutable = source as? MutableInteractionSource ?: return this
    val feedback = remember { SinkFeedback() }
    return this.pressable(interactionSource = mutable, indication = feedback, delay = null)
}

/** With a null callback the parent settings row owns the action and switch semantics. */
@Composable
internal fun ThetaSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        Switch(checked, onCheckedChange, modifier = modifier, enabled = enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val switchColors = MiuixSwitchDefaults.switchColors(
        checkedThumbColor = colors.onPrimary,
        uncheckedThumbColor = Color.White,
        disabledCheckedThumbColor = colors.onPrimary.copy(alpha = 0.6f),
        disabledUncheckedThumbColor = Color.White.copy(alpha = 0.5f),
        checkedTrackColor = colors.primary,
        uncheckedTrackColor = if (isDark) colors.surfaceContainerHighest else colors.outline.copy(alpha = 0.35f),
        disabledCheckedTrackColor = colors.primary.copy(alpha = 0.38f),
        disabledUncheckedTrackColor = (if (isDark) colors.surfaceContainerHighest else colors.outline).copy(alpha = 0.22f),
    )
    if (onCheckedChange == null) {
        MiuixSwitch(
            checked = checked,
            onCheckedChange = null,
            modifier = modifier.clearAndSetSemantics {},
            colors = switchColors,
            enabled = enabled,
        )
    } else {
        val haptic = LocalHapticFeedback.current
        val source = remember { MutableInteractionSource() }
        Box(
            modifier = modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .toggleable(
                    value = checked,
                    interactionSource = source,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = { next ->
                        haptic.performHapticFeedback(if (next) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                        onCheckedChange(next)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            MiuixSwitch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics {},
                colors = switchColors,
                enabled = enabled,
            )
        }
    }
}

/** Decorative indicator. Its selectable row owns the radio role and selection. */
@Composable
internal fun ThetaChoiceIndicator(selected: Boolean, enabled: Boolean) {
    if (!LocalThetaThemeTokens.current.hyper) {
        RadioButton(selected, onClick = null, enabled = enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    MiuixRadioButton(
        selected = selected,
        onClick = null,
        modifier = Modifier.clearAndSetSemantics {},
        colors = MiuixRadioButtonDefaults.radioButtonColors(
            selectedColor = colors.primary,
            disabledSelectedColor = colors.primary.copy(alpha = 0.38f),
        ),
        enabled = enabled,
    )
}

@Composable
internal fun ThetaPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        Button(onClick = onClick, modifier = modifier, enabled = enabled, shape = RoundedCornerShape(cornerRadius), content = content)
        return
    }
    val colors = MaterialTheme.colorScheme
    val contentColor = if (enabled) colors.onPrimary else colors.onPrimary.copy(alpha = 0.6f)
    MiuixButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        cornerRadius = cornerRadius,
        colors = MiuixButtonDefaults.buttonColorsPrimary(
            color = colors.primary,
            disabledColor = colors.primary.copy(alpha = 0.38f),
            contentColor = colors.onPrimary,
            disabledContentColor = colors.onPrimary.copy(alpha = 0.6f),
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
    }
}

@Composable
internal fun ThetaTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (!LocalThetaThemeTokens.current.hyper) {
        FilledTonalButton(
            onClick = onClick, modifier = modifier, enabled = enabled, shape = CircleShape,
            colors = ButtonDefaults.filledTonalButtonColors(disabledContentColor = colors.disabledContentColor),
            content = content,
        )
        return
    }
    val isDark = colors.surface.luminance() < 0.5f
    val container = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerHighest
    val contentColor = if (enabled) colors.onSurface else colors.disabledContentColor
    MiuixButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        cornerRadius = cornerRadius,
        colors = MiuixButtonDefaults.buttonColors(
            color = container,
            disabledColor = container.copy(alpha = 0.5f),
            contentColor = colors.onSurface,
            disabledContentColor = colors.disabledContentColor,
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
    }
}

/** Bottom-anchored Miuix dialog in Hyper mode; standard Material 3 AlertDialog otherwise. */
@Composable
internal fun ThetaConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    confirmEnabled: Boolean = true,
    dismissEnabled: Boolean = true,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        ThetaPageWindow { AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton(enabled = confirmEnabled, onClick = onConfirm) { Text(confirmLabel) }
            },
            dismissButton = {
                TextButton(enabled = dismissEnabled, onClick = onDismiss) { Text(dismissLabel) }
            },
        ) }
        return
    }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val dialogBg = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    val secondaryBg = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerHigh
    val confirmBg = if (destructive) colors.error else colors.primary
    val confirmFg = if (destructive) colors.onError else colors.onPrimary
    ThetaPageWindow { WindowDialog(
        show = true,
        title = title,
        titleColor = colors.onSurface,
        summary = message,
        summaryColor = colors.onSurfaceVariant,
        backgroundColor = dialogBg,
        onDismissRequest = onDismiss,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MiuixTextButton(
                text = dismissLabel,
                onClick = onDismiss,
                enabled = dismissEnabled,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                colors = MiuixButtonDefaults.textButtonColors(
                    color = secondaryBg,
                    disabledColor = secondaryBg.copy(alpha = 0.5f),
                    textColor = colors.onSurface,
                    disabledTextColor = colors.onSurfaceVariant.copy(alpha = 0.5f),
                ),
            )
            MiuixTextButton(
                text = confirmLabel,
                onClick = onConfirm,
                enabled = confirmEnabled,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                colors = MiuixButtonDefaults.textButtonColorsPrimary(
                    color = confirmBg,
                    disabledColor = confirmBg.copy(alpha = 0.38f),
                    textColor = confirmFg,
                    disabledTextColor = confirmFg.copy(alpha = 0.6f),
                ),
            )
        }
    } }
}
