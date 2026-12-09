package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import top.yukonga.miuix.kmp.anim.folmeSpring
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox as MiuixCheckbox
import top.yukonga.miuix.kmp.basic.CheckboxDefaults as MiuixCheckboxDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator as MiuixCircularProgressIndicator
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator as MiuixInfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator as MiuixLinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults as MiuixProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.RadioButton as MiuixRadioButton
import top.yukonga.miuix.kmp.basic.RadioButtonDefaults as MiuixRadioButtonDefaults
import top.yukonga.miuix.kmp.basic.Slider as MiuixSlider
import top.yukonga.miuix.kmp.basic.SliderDefaults as MiuixSliderDefaults
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.SwitchDefaults as MiuixSwitchDefaults
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun WithSafeSquircle(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSquircleEnabled provides (LocalSquircleEnabled.current && squircleShaderSupported)) {
        content()
    }
}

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
                .hyperPressScale(enabled, source)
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

/** With a null callback the parent row owns toggleable and checkbox semantics. */
@Composable
internal fun ThetaCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val uncheckedBg = if (isDark) colors.surfaceContainerHighest else colors.outline.copy(alpha = 0.35f)
    val checkboxColors = MiuixCheckboxDefaults.checkboxColors(
        checkedForegroundColor = colors.onPrimary,
        uncheckedForegroundColor = uncheckedBg,
        disabledCheckedForegroundColor = colors.onPrimary.copy(alpha = 0.6f),
        disabledUncheckedForegroundColor = uncheckedBg.copy(alpha = 0.5f),
        checkedBackgroundColor = colors.primary,
        uncheckedBackgroundColor = uncheckedBg,
        disabledCheckedBackgroundColor = colors.primary.copy(alpha = 0.38f),
        disabledUncheckedBackgroundColor = uncheckedBg.copy(alpha = 0.5f),
    )
    if (onCheckedChange == null) {
        MiuixCheckbox(
            state = ToggleableState(checked),
            onClick = null,
            modifier = modifier.clearAndSetSemantics {},
            colors = checkboxColors,
            enabled = enabled,
        )
    } else {
        val haptic = LocalHapticFeedback.current
        val source = remember { MutableInteractionSource() }
        Box(
            modifier = modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .hyperPressScale(enabled, source)
                .toggleable(
                    value = checked,
                    interactionSource = source,
                    indication = null,
                    enabled = enabled,
                    role = Role.Checkbox,
                    onValueChange = { next ->
                        haptic.performHapticFeedback(if (next) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                        onCheckedChange(next)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            MiuixCheckbox(
                state = ToggleableState(checked),
                onClick = null,
                modifier = Modifier.clearAndSetSemantics {},
                colors = checkboxColors,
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
internal fun ThetaSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
        )
        return
    }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    MiuixSlider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        hapticEffect = if (steps > 0) MiuixSliderDefaults.SliderHapticEffect.Step else MiuixSliderDefaults.SliderHapticEffect.Edge,
        showKeyPoints = steps > 0,
        colors = MiuixSliderDefaults.sliderColors(
            foregroundColor = colors.primary,
            disabledForegroundColor = colors.primary.copy(alpha = 0.38f),
            backgroundColor = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerHigh,
            disabledBackgroundColor = (if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerHigh).copy(alpha = 0.5f),
            thumbColor = colors.onPrimary,
            disabledThumbColor = colors.onPrimary.copy(alpha = 0.6f),
            keyPointColor = colors.onSurfaceVariant.copy(alpha = 0.35f),
            keyPointForegroundColor = colors.onPrimary.copy(alpha = 0.55f),
        ),
    )
}

@Composable
internal fun ThetaCircularProgress(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    strokeWidth: Dp = 2.dp,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        CircularProgressIndicator(modifier = modifier.size(size), strokeWidth = strokeWidth, color = color)
        return
    }
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (motionScale == 0f) {
        MiuixCircularProgressIndicator(
            progress = 0.65f,
            modifier = modifier,
            size = size,
            strokeWidth = strokeWidth,
            colors = MiuixProgressIndicatorDefaults.progressIndicatorColors(
                foregroundColor = color,
                backgroundColor = color.copy(alpha = 0.2f),
            ),
        )
    } else {
        MiuixInfiniteProgressIndicator(
            modifier = modifier,
            color = color,
            size = size,
            strokeWidth = strokeWidth,
            orbitingDotSize = (size * 0.2f).coerceIn(2.5.dp, 4.5.dp),
        )
    }
}

@Composable
internal fun ThetaLinearProgress(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
) {
    val colors = MaterialTheme.colorScheme
    if (!LocalThetaThemeTokens.current.hyper) {
        if (progress != null) LinearProgressIndicator(progress = progress, modifier = modifier)
        else LinearProgressIndicator(modifier = modifier)
        return
    }
    MiuixLinearProgressIndicator(
        modifier = modifier,
        progress = progress?.invoke(),
        colors = MiuixProgressIndicatorDefaults.progressIndicatorColors(
            foregroundColor = colors.primary,
            backgroundColor = colors.primary.copy(alpha = 0.16f),
        ),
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
    val colors = MaterialTheme.colorScheme
    if (!LocalThetaThemeTokens.current.hyper) {
        Button(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = RoundedCornerShape(cornerRadius),
            colors = ButtonDefaults.buttonColors(disabledContentColor = colors.disabledContentColor),
            content = content,
        )
        return
    }
    val contentColor = if (enabled) colors.onPrimary else colors.onPrimary.copy(alpha = 0.6f)
    WithSafeSquircle {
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
            onClick = onClick, modifier = modifier, enabled = enabled, shape = RoundedCornerShape(cornerRadius),
            colors = ButtonDefaults.filledTonalButtonColors(disabledContentColor = colors.disabledContentColor),
            content = content,
        )
        return
    }
    val isDark = colors.surface.luminance() < 0.5f
    val container = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerHighest
    val contentColor = if (enabled) colors.onSurface else colors.disabledContentColor
    WithSafeSquircle {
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
}

/** OutlinedButton in Material 3; borderless Miuix neutral squircle button in Hyper mode. */
@Composable
internal fun ThetaSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        val colors = MaterialTheme.colorScheme
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = RoundedCornerShape(cornerRadius),
            border = BorderStroke(1.dp, colors.outline.copy(alpha = if (enabled) 0.45f else 0.22f)),
            colors = ButtonDefaults.outlinedButtonColors(disabledContentColor = colors.disabledContentColor),
            content = content,
        )
        return
    }
    ThetaTonalButton(onClick = onClick, modifier = modifier, enabled = enabled, cornerRadius = cornerRadius, content = content)
}

@Composable
internal fun ThetaFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxLabelWidth: Dp = Dp.Unspecified,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    if (!LocalThetaThemeTokens.current.hyper) {
        FilterChip(
            leadingIcon = leadingIcon,
            selected = selected,
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            shape = RoundedCornerShape(12.dp),
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = colors.secondaryContainer,
                selectedLabelColor = colors.onSecondaryContainer,
                containerColor = Color.Transparent,
                labelColor = colors.onSurfaceVariant,
            ),
            border = FilterChipDefaults.filterChipBorder(
                enabled = enabled,
                selected = selected,
                borderColor = colors.outlineVariant.copy(alpha = 0.72f),
            ),
            label = {
                Text(
                    label,
                    modifier = if (maxLabelWidth != Dp.Unspecified) Modifier.widthIn(max = maxLabelWidth) else Modifier,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        )
        return
    }
    val unselectedBg = colors.surfaceContainerHigh
    val bg = when {
        selected && enabled -> colors.primary
        selected -> colors.primary.copy(alpha = 0.38f)
        enabled -> unselectedBg
        else -> unselectedBg.copy(alpha = 0.55f)
    }
    val fg = when {
        selected && enabled -> colors.onPrimary
        selected -> colors.onPrimary.copy(alpha = 0.7f)
        enabled -> colors.onSurface
        else -> colors.disabledContentColor
    }
    val source = remember { MutableInteractionSource() }
    WithSafeSquircle {
        Box(
            modifier = modifier
                .hyperPressScale(enabled, source)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.Tab,
                    interactionSource = source,
                    indication = null,
                    onClick = onClick,
                )
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .squircleSurface(color = bg, cornerRadius = 14.dp)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalContentColor provides fg) {
                    leadingIcon?.invoke()
                    Text(
                        label,
                        modifier = if (maxLabelWidth != Dp.Unspecified) Modifier.widthIn(max = maxLabelWidth) else Modifier,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ThetaSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
) {
    val colors = MaterialTheme.colorScheme
    val count = labels.size.coerceAtLeast(1)
    val clampedIndex = selectedIndex.coerceIn(0, count - 1)
    if (!LocalThetaThemeTokens.current.hyper) {
        Column(modifier.fillMaxWidth()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val tabWidth = maxWidth / count
                val indicatorWidth = (tabWidth - 28.dp).coerceAtLeast(24.dp)
                val indicatorOffset by animateDpAsState(
                    targetValue = tabWidth * clampedIndex + (tabWidth - indicatorWidth) / 2,
                    animationSpec = tween(ThetaMotion.EXPAND, easing = ThetaMotion.md3Emphasized),
                )
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    labels.forEachIndexed { index, label ->
                        val selected = clampedIndex == index
                        Tab(
                            selected = selected,
                            enabled = enabled,
                            onClick = { onSelect(index) },
                            modifier = Modifier.weight(1f),
                            selectedContentColor = colors.primary,
                            unselectedContentColor = colors.onSurfaceVariant,
                            text = {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .offset(x = indicatorOffset)
                        .width(indicatorWidth)
                        .height(3.dp)
                        .background(
                            if (enabled) colors.primary else colors.primary.copy(alpha = 0.38f),
                            RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp),
                        ),
                )
            }
            HorizontalDivider(thickness = 0.6.dp, color = colors.outlineVariant.copy(alpha = 0.45f))
        }
        return
    }
    val isDark = colors.surface.luminance() < 0.5f
    val trackBg = if (isDark) colors.surfaceContainerLowest else colors.surfaceContainerHigh
    val activeBg = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerLowest
    WithSafeSquircle {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .padding(contentPadding)
                .squircleSurface(color = trackBg, cornerRadius = 14.dp)
                .padding(4.dp),
        ) {
            val gap = 4.dp
            val itemWidth = ((maxWidth - gap * (count - 1)) / count).coerceAtLeast(0.dp)
            val indicatorOffset by animateDpAsState(
                targetValue = (itemWidth + gap) * clampedIndex,
                animationSpec = folmeSpring(damping = 0.92f, response = 0.26f),
            )
            Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(
                    Modifier
                        .offset(x = indicatorOffset)
                        .width(itemWidth)
                        .fillMaxHeight()
                        .squircleSurface(color = activeBg, cornerRadius = 11.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    labels.forEachIndexed { index, label ->
                        val selected = clampedIndex == index
                        val source = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .hyperPressScale(enabled, source)
                                .selectable(
                                    selected = selected,
                                    enabled = enabled,
                                    role = Role.Tab,
                                    interactionSource = source,
                                    indication = null,
                                    onClick = { onSelect(index) },
                                )
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = when {
                                    !enabled -> colors.disabledContentColor
                                    selected -> colors.onSurface
                                    else -> colors.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
}
}

@Composable
internal fun ThetaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    shape: Shape? = null,
    containerColor: Color? = null,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    if (!tokens.hyper) {
        val mdContainer = containerColor ?: if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            readOnly = readOnly,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            supportingText = supportingText,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            shape = shape ?: RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = mdContainer,
                unfocusedContainerColor = mdContainer,
                disabledContainerColor = mdContainer.copy(alpha = 0.6f),
                errorContainerColor = mdContainer,
                focusedBorderColor = colors.primary,
                unfocusedBorderColor = colors.outlineVariant,
                disabledBorderColor = colors.outlineVariant.copy(alpha = 0.45f),
                errorBorderColor = colors.error,
            ),
        )
        return
    }
    val container = containerColor ?: if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLow
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        supportingText = supportingText,
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = shape ?: RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = container,
            unfocusedContainerColor = container,
            disabledContainerColor = container.copy(alpha = 0.6f),
            errorContainerColor = container,
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outlineVariant.copy(alpha = if (isDark) 0.38f else 0.36f),
            disabledBorderColor = colors.outlineVariant.copy(alpha = 0.2f),
            errorBorderColor = colors.error,
        ),
    )
}

@Composable
internal fun ThetaDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    ThetaPageWindow {
        if (tokens.hyper) {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = onDismissRequest,
                modifier = modifier,
                offset = offset,
                shape = RoundedCornerShape(16.dp),
                containerColor = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest,
                tonalElevation = 0.dp,
                shadowElevation = 6.dp,
                content = content,
            )
        } else {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = onDismissRequest,
                modifier = modifier,
                offset = offset,
                shape = RoundedCornerShape(16.dp),
                containerColor = colors.surfaceContainerHigh,
                tonalElevation = 2.dp,
                shadowElevation = 4.dp,
                content = content,
            )
        }
    }
}

/** Bottom-anchored Miuix dialog with custom body content in Hyper mode; AlertDialog otherwise. */
@Composable
internal fun ThetaDialog(
    title: String? = null,
    onDismissRequest: () -> Unit,
    confirmLabel: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    dismissLabel: String? = null,
    onDismiss: (() -> Unit)? = onDismissRequest,
    dismissEnabled: Boolean = true,
    destructive: Boolean = false,
    wide: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixDialog(title, onDismissRequest, confirmLabel, onConfirm, confirmEnabled, dismissLabel, onDismiss, dismissEnabled, destructive, wide, content)
        UiStyle.MATERIAL3 -> Md3Dialog(title, onDismissRequest, confirmLabel, onConfirm, confirmEnabled, dismissLabel, onDismiss, dismissEnabled, destructive, wide, content)
    }
}

@Composable
private fun Md3Dialog(
    title: String? = null,
    onDismissRequest: () -> Unit,
    confirmLabel: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    dismissLabel: String? = null,
    onDismiss: (() -> Unit)? = onDismissRequest,
    dismissEnabled: Boolean = true,
    destructive: Boolean = false,
    wide: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ThetaPageWindow {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            modifier = if (wide) Modifier.fillMaxWidth(0.92f).widthIn(max = 560.dp) else Modifier,
            properties = if (wide) DialogProperties(usePlatformDefaultWidth = false) else DialogProperties(),
            shape = RoundedCornerShape(28.dp),
            containerColor = colors.surfaceContainerHigh,
            title = title?.let { { Text(it) } },
            text = { Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) },
            confirmButton = {
                if (confirmLabel != null && onConfirm != null) {
                    TextButton(
                        enabled = confirmEnabled,
                        onClick = onConfirm,
                        colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = colors.error)
                        else ButtonDefaults.textButtonColors(),
                    ) { Text(confirmLabel) }
                }
            },
            dismissButton = if (dismissLabel != null && onDismiss != null) {
                { TextButton(enabled = dismissEnabled, onClick = onDismiss) { Text(dismissLabel) } }
            } else null,
        )
    }
}

@Composable
private fun MiuixDialog(
    title: String? = null,
    onDismissRequest: () -> Unit,
    confirmLabel: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    dismissLabel: String? = null,
    onDismiss: (() -> Unit)? = onDismissRequest,
    dismissEnabled: Boolean = true,
    destructive: Boolean = false,
    wide: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val dialogBg = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    val secondaryBg = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerHigh
    val confirmBg = if (destructive) colors.error else colors.primary
    val confirmFg = if (destructive) colors.onError else colors.onPrimary
    ThetaPageWindow {
        WithSafeSquircle {
            WindowDialog(
                show = true,
                title = title,
                titleColor = colors.onSurface,
                backgroundColor = dialogBg,
                onDismissRequest = onDismissRequest,
            ) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        content()
                        if ((dismissLabel != null && onDismiss != null) || (confirmLabel != null && onConfirm != null)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (dismissLabel != null && onDismiss != null) {
                                    MiuixTextButton(
                                        text = dismissLabel,
                                        onClick = onDismiss,
                                        enabled = dismissEnabled,
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                        colors = MiuixButtonDefaults.textButtonColors(
                                            color = secondaryBg,
                                            disabledColor = secondaryBg.copy(alpha = 0.5f),
                                            textColor = colors.onSurface,
                                            disabledTextColor = colors.disabledContentColor,
                                        ),
                                    )
                                }
                                if (confirmLabel != null && onConfirm != null) {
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
                            }
                        }
                    }
                }
            }
        }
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
    val colors = MaterialTheme.colorScheme
    if (!LocalThetaThemeTokens.current.hyper) {
        ThetaPageWindow { AlertDialog(
            onDismissRequest = onDismiss,
            shape = RoundedCornerShape(28.dp),
            containerColor = colors.surfaceContainerHigh,
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton(
                    enabled = confirmEnabled,
                    onClick = onConfirm,
                    colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = colors.error)
                    else ButtonDefaults.textButtonColors(),
                ) { Text(confirmLabel) }
            },
            dismissButton = {
                TextButton(enabled = dismissEnabled, onClick = onDismiss) { Text(dismissLabel) }
            },
        ) }
        return
    }
    val isDark = colors.surface.luminance() < 0.5f
    val dialogBg = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    val secondaryBg = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerHigh
    val confirmBg = if (destructive) colors.error else colors.primary
    val confirmFg = if (destructive) colors.onError else colors.onPrimary
    ThetaPageWindow { WithSafeSquircle { WindowDialog(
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
                    disabledTextColor = colors.disabledContentColor,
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
    } } }
}

/** A page-owned native window in each style; outgoing pages dispose it immediately. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThetaBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    skipPartiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixBottomSheet(onDismissRequest, modifier, content)
        UiStyle.MATERIAL3 -> Md3BottomSheet(onDismissRequest, modifier, skipPartiallyExpanded, content)
    }
}

@Composable
private fun MiuixBottomSheet(
    onDismissRequest: () -> Unit, modifier: Modifier, content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    ThetaPageWindow {
        WithSafeSquircle {
            top.yukonga.miuix.kmp.window.WindowBottomSheet(
                show = true,
                modifier = modifier,
                backgroundColor = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest,
                onDismissRequest = onDismissRequest,
            ) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                    Column(Modifier.fillMaxWidth().imePadding(), content = content)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Md3BottomSheet(
    onDismissRequest: () -> Unit, modifier: Modifier, skipPartiallyExpanded: Boolean, content: @Composable ColumnScope.() -> Unit,
) {
    ThetaPageWindow {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.fillMaxWidth().imePadding(), content = content)
        }
    }
}
