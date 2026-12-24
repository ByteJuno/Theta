package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable
import top.yukonga.miuix.kmp.window.WindowDialog
import androidx.compose.ui.semantics.dialog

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
        WithSafeSquircle { MiuixSwitch(
            checked = checked,
            onCheckedChange = null,
            modifier = modifier.clearAndSetSemantics {},
            colors = switchColors,
            enabled = enabled,
        ) }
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
            WithSafeSquircle { MiuixSwitch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics {},
                colors = switchColors,
                enabled = enabled,
            ) }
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
        WithSafeSquircle { MiuixCheckbox(
            state = ToggleableState(checked),
            onClick = null,
            modifier = modifier.clearAndSetSemantics {},
            colors = checkboxColors,
            enabled = enabled,
        ) }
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
            WithSafeSquircle { MiuixCheckbox(
                state = ToggleableState(checked),
                onClick = null,
                modifier = Modifier.clearAndSetSemantics {},
                colors = checkboxColors,
                enabled = enabled,
            ) }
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
    WithSafeSquircle { MiuixRadioButton(
        selected = selected,
        onClick = null,
        modifier = Modifier.clearAndSetSemantics {},
        colors = MiuixRadioButtonDefaults.radioButtonColors(
            selectedColor = colors.primary,
            disabledSelectedColor = colors.primary.copy(alpha = 0.38f),
        ),
        enabled = enabled,
    ) }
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
    WithSafeSquircle { MiuixSlider(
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
    ) }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ThetaCircularProgress(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    strokeWidth: Dp = 2.dp,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (motionScale == 0f) {
        if (!LocalThetaThemeTokens.current.hyper) {
            CircularProgressIndicator(modifier = modifier.size(size), strokeWidth = strokeWidth, color = color)
            return
        }
        WithSafeSquircle { MiuixCircularProgressIndicator(
            progress = 0.65f,
            modifier = modifier,
            size = size,
            strokeWidth = strokeWidth,
            colors = MiuixProgressIndicatorDefaults.progressIndicatorColors(
                foregroundColor = color,
                backgroundColor = color.copy(alpha = 0.2f),
            ),
        ) }
    } else {
        if (!LocalThetaThemeTokens.current.hyper) {
            CircularWavyProgressIndicator(modifier = modifier.size(size), color = color)
            return
        }
        WithSafeSquircle { MiuixInfiniteProgressIndicator(
            modifier = modifier,
            color = color,
            size = size,
            strokeWidth = strokeWidth,
            orbitingDotSize = (size * 0.2f).coerceIn(2.5.dp, 4.5.dp),
        ) }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ThetaLinearProgress(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
) {
    val colors = MaterialTheme.colorScheme
    if (!LocalThetaThemeTokens.current.hyper) {
        val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (motionScale == 0f) {
            if (progress != null) LinearProgressIndicator(progress = progress, modifier = modifier)
            else LinearProgressIndicator(modifier = modifier)
        } else if (progress != null) LinearWavyProgressIndicator(progress = progress, modifier = modifier)
        else LinearWavyProgressIndicator(modifier = modifier)
        return
    }
    WithSafeSquircle { MiuixLinearProgressIndicator(
        modifier = modifier,
        progress = progress?.invoke(),
        colors = MiuixProgressIndicatorDefaults.progressIndicatorColors(
            foregroundColor = colors.primary,
            backgroundColor = colors.primary.copy(alpha = 0.16f),
        ),
    ) }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ThetaPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = thetaCorner(Corner.CARD),
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    contentPadding: PaddingValues? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val resolvedContainer = if (containerColor != Color.Unspecified) containerColor else colors.primary
    val resolvedContent = if (contentColor != Color.Unspecified) contentColor else colors.onPrimary
    if (!LocalThetaThemeTokens.current.hyper) {
        Button(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.buttonColors(
                containerColor = resolvedContainer,
                contentColor = resolvedContent,
                disabledContentColor = colors.disabledContentColor,
            ),
            contentPadding = contentPadding ?: ButtonDefaults.ContentPadding,
            content = content,
        )
        return
    }
    val activeContentColor = if (enabled) resolvedContent else resolvedContent.copy(alpha = 0.6f)
    WithSafeSquircle {
        MiuixButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 48.dp),
            enabled = enabled,
            cornerRadius = cornerRadius,
            insideMargin = contentPadding ?: MiuixButtonDefaults.InsideMargin,
            colors = MiuixButtonDefaults.buttonColorsPrimary(
                color = resolvedContainer,
                disabledColor = resolvedContainer.copy(alpha = 0.38f),
                contentColor = resolvedContent,
                disabledContentColor = resolvedContent.copy(alpha = 0.6f),
            ),
        ) {
            HyperButtonContent(activeContentColor, MaterialTheme.typography.titleMedium) { content() }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ThetaTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = thetaCorner(Corner.CARD),
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    contentPadding: PaddingValues? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (!LocalThetaThemeTokens.current.hyper) {
        val defaultColors = ButtonDefaults.filledTonalButtonColors(disabledContentColor = colors.disabledContentColor)
        FilledTonalButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = if (containerColor != Color.Unspecified) containerColor else defaultColors.containerColor,
                contentColor = if (contentColor != Color.Unspecified) contentColor else defaultColors.contentColor,
                disabledContentColor = colors.disabledContentColor,
            ),
            contentPadding = contentPadding ?: ButtonDefaults.ContentPadding,
            content = content,
        )
        return
    }
    val isDark = colors.surface.luminance() < 0.5f
    val defaultContainer = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLow
    val resolvedContainer = if (containerColor != Color.Unspecified) containerColor else defaultContainer
    val resolvedContent = if (contentColor != Color.Unspecified) contentColor else colors.onSurface
    val activeContentColor = if (enabled) resolvedContent else colors.disabledContentColor
    val borderColor = colors.outlineVariant.copy(alpha = if (isDark) 0.20f else 0.28f)
    WithSafeSquircle {
        MiuixButton(
            onClick = onClick,
            modifier = modifier
                .heightIn(min = 48.dp)
                .squircleBorder(0.5.dp, if (enabled) borderColor else borderColor.copy(alpha = 0.5f), cornerRadius = cornerRadius),
            enabled = enabled,
            cornerRadius = cornerRadius,
            insideMargin = contentPadding ?: MiuixButtonDefaults.InsideMargin,
            colors = MiuixButtonDefaults.buttonColors(
                color = resolvedContainer,
                disabledColor = resolvedContainer.copy(alpha = 0.5f),
                contentColor = resolvedContent,
                disabledContentColor = colors.disabledContentColor,
            ),
        ) {
            HyperButtonContent(activeContentColor, MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)) { content() }
        }
    }
}

@Composable
internal fun ThetaDivider(
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    thickness: Dp = 0.5.dp,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val resolvedColor = if (color != Color.Unspecified) {
        color
    } else {
        colors.outlineVariant.copy(alpha = if (tokens.hyper) (if (isDark) 0.18f else 0.14f) else 0.45f)
    }
    HorizontalDivider(modifier = modifier, thickness = thickness, color = resolvedColor)
}

/** OutlinedButton in Material 3; borderless Miuix neutral squircle button in Hyper mode. */
@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ThetaSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = thetaCorner(Corner.CARD),
    content: @Composable RowScope.() -> Unit,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        val colors = MaterialTheme.colorScheme
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shapes = ButtonDefaults.shapes(),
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
            shape = thetaShape(Corner.CONTROL),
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
    val isDark = colors.surface.luminance() < 0.5f
    val bg = when {
        selected && enabled -> colors.primaryContainer
        selected -> colors.primaryContainer.copy(alpha = 0.50f)
        else -> Color.Transparent
    }
    val border = when {
        selected && enabled -> colors.primary.copy(alpha = if (isDark) 0.45f else 0.25f)
        selected -> colors.primary.copy(alpha = 0.18f)
        enabled -> colors.outlineVariant.copy(alpha = if (isDark) 0.45f else 0.52f)
        else -> colors.outlineVariant.copy(alpha = 0.24f)
    }
    val fg = when {
        selected && enabled -> colors.onPrimaryContainer
        selected -> colors.onPrimaryContainer.copy(alpha = 0.65f)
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
                .sizeIn(minWidth = 48.dp, minHeight = 44.dp),
            contentAlignment = Alignment.Center,
        ) {
            val chipCorner = thetaCorner(Corner.CONTROL)
            Row(
                modifier = Modifier
                    .squircleBorder(1.dp, border, cornerRadius = chipCorner)
                    .squircleSurface(color = bg, cornerRadius = chipCorner)
                    .heightIn(min = 34.dp)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalContentColor provides fg) {
                    leadingIcon?.invoke()
                    Text(
                        label,
                        modifier = if (maxLabelWidth != Dp.Unspecified) Modifier.widthIn(max = maxLabelWidth) else Modifier,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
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
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ThetaSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val count = labels.size.coerceAtLeast(1)
    val clampedIndex = selectedIndex.coerceIn(0, count - 1)
    if (!LocalThetaThemeTokens.current.hyper) {
        Column(modifier.fillMaxWidth()) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(contentPadding)) {
                labels.forEachIndexed { index, label ->
                    val selected = index == clampedIndex
                    SegmentedButton(
                        selected = selected,
                        onClick = { onSelect(index) },
                        enabled = enabled,
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = count),
                        icon = { if (!compact) SegmentedButtonDefaults.Icon(selected) },
                        contentPadding = if (compact) PaddingValues(horizontal = 4.dp) else SegmentedButtonDefaults.ContentPadding,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.Tab },
                        label = {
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
        }
        return
    }
    val isDark = colors.surface.luminance() < 0.5f
    val trackBg = if (isDark) colors.surfaceContainerLowest else colors.surfaceContainerHigh
    val activeBg = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerLowest
    val trackCorner = thetaCorner(Corner.TILE)
    val activeRim = colors.outlineVariant.copy(alpha = if (isDark) 0.16f else 0.14f)
    WithSafeSquircle {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .padding(contentPadding)
                .squircleSurface(color = trackBg, cornerRadius = trackCorner)
                .padding(3.dp),
        ) {
            val gap = 3.dp
            val itemWidth = ((maxWidth - gap * (count - 1)) / count).coerceAtLeast(0.dp)
            val indicatorOffset by animateDpAsState(
                targetValue = (itemWidth + gap) * clampedIndex,
                animationSpec = folmeSpring(damping = 0.92f, response = 0.26f),
            )
            val indicatorCorner = (trackCorner - 3.dp).coerceAtLeast(0.dp)
            Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(
                    Modifier
                        .offset(x = indicatorOffset)
                        .width(itemWidth)
                        .fillMaxHeight()
                        .squircleBorder(0.5.dp, activeRim, cornerRadius = indicatorCorner)
                        .squircleSurface(color = activeBg, cornerRadius = indicatorCorner),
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
                                .heightIn(min = 40.dp)
                                .hyperPressScale(enabled, source)
                                .selectable(
                                    selected = selected,
                                    enabled = enabled,
                                    role = Role.Tab,
                                    interactionSource = source,
                                    indication = null,
                                    onClick = { onSelect(index) },
                                )
                                .padding(horizontal = 10.dp, vertical = 7.dp),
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
            shape = shape ?: tokens.shape(Corner.TILE),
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
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val outline = when {
        isError -> colors.error
        focused -> colors.primary
        enabled -> colors.outlineVariant.copy(alpha = 0.20f)
        else -> colors.outlineVariant.copy(alpha = 0.12f)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) {
            ProvideTextStyle(MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)) {
                CompositionLocalProvider(LocalContentColor provides if (focused) colors.primary else colors.onSurfaceVariant) {
                    Box(Modifier.padding(start = 4.dp, bottom = 2.dp)) { label() }
                }
            }
        }
        WithSafeSquircle {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleSurface(color = if (enabled) container else container.copy(alpha = 0.62f), cornerRadius = tokens.corner(Corner.TILE))
                    .squircleBorder(
                        width = if (focused || isError) 1.5.dp else 0.5.dp,
                        color = outline,
                        cornerRadius = tokens.corner(Corner.TILE),
                    )
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                leadingIcon?.invoke()
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    readOnly = readOnly,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = colors.onSurface,
                        lineHeightStyle = EditorialLineHeightStyle,
                    ),
                    cursorBrush = SolidColor(if (isError) colors.error else colors.primary),
                    visualTransformation = visualTransformation,
                    keyboardOptions = keyboardOptions,
                    singleLine = singleLine,
                    minLines = minLines,
                    maxLines = maxLines,
                    interactionSource = source,
                    decorationBox = { inner ->
                        if (value.isEmpty() && placeholder != null) {
                            ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(lineHeightStyle = EditorialLineHeightStyle)) {
                                CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant.copy(alpha = 0.72f)) { placeholder() }
                            }
                        }
                        inner()
                    },
                )
                trailingIcon?.invoke()
            }
        }
        if (supportingText != null) {
            ProvideTextStyle(MaterialTheme.typography.bodySmall) {
                CompositionLocalProvider(LocalContentColor provides if (isError) colors.error else colors.onSurfaceVariant) {
                    Box(Modifier.padding(start = 4.dp, top = 2.dp)) { supportingText() }
                }
            }
        }
    }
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
    val overlayBackdrop = currentGlassOverlayBackdrop()
    ThetaPageWindow {
        if (tokens.hyper) {
            val menuCorner = tokens.corner(Corner.TILE)
            val shape = remember(menuCorner) { GlassShape(menuCorner) }
            val fallback = Modifier
                .squircleSurface(
                    color = if (isDark) colors.surfaceContainer.copy(alpha = 0.94f) else colors.surfaceContainerLowest.copy(alpha = 0.96f),
                    cornerRadius = menuCorner,
                )
                .squircleBorder(
                    0.5.dp,
                    colors.outlineVariant.copy(alpha = if (isDark) 0.24f else 0.16f),
                    cornerRadius = menuCorner,
                )
            WithSafeSquircle { DropdownMenu(
                expanded = expanded,
                onDismissRequest = onDismissRequest,
                modifier = modifier.thetaPopupGlassPanel(
                    backdrop = overlayBackdrop,
                    shape = shape,
                    isDark = isDark,
                    fallback = fallback,
                ),
                offset = offset,
                shape = tokens.shape(Corner.TILE),
                containerColor = Color.Transparent,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                content = content,
            ) }
        } else {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = onDismissRequest,
                modifier = modifier,
                offset = offset,
                shape = tokens.shape(Corner.TILE),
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
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
            shape = thetaShape(Corner.SHEET),
            containerColor = colors.surfaceContainerHigh,
            title = title?.let { { Text(it) } },
            text = { Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) },
            confirmButton = {
                if (confirmLabel != null && onConfirm != null) ThetaPrimaryButton(
                    onClick = onConfirm,
                    enabled = confirmEnabled,
                    containerColor = if (destructive) colors.error else Color.Unspecified,
                    contentColor = if (destructive) colors.onError else Color.Unspecified,
                ) { Text(confirmLabel) }
            },
            dismissButton = if (dismissLabel != null && onDismiss != null) {
                { ThetaTextButton(enabled = dismissEnabled, onClick = onDismiss) { Text(dismissLabel) } }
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
    val useGlass = LocalThetaGlassHostMounted.current && LocalEnableBlur.current
    val dialogBody: @Composable () -> Unit = {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Reserve the action row first. A long scrollable body can otherwise consume
                // the entire window, leaving both Miuix buttons with zero height.
                Column(Modifier.fillMaxWidth().weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
                if ((dismissLabel != null && onDismiss != null) || (confirmLabel != null && onConfirm != null)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (dismissLabel != null && onDismiss != null) {
                            if (useGlass) {
                                GlassDialogButton(
                                    onClick = onDismiss,
                                    enabled = dismissEnabled,
                                    role = GlassDialogButtonRole.Normal,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text(dismissLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            } else {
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
                        }
                        if (confirmLabel != null && onConfirm != null) {
                            if (useGlass) {
                                GlassDialogButton(
                                    onClick = onConfirm,
                                    enabled = confirmEnabled,
                                    role = GlassDialogButtonRole.Primary,
                                    colors = if (destructive) MiuixButtonDefaults.buttonColorsPrimary(
                                        color = confirmBg,
                                        disabledColor = confirmBg.copy(alpha = 0.38f),
                                        contentColor = confirmFg,
                                        disabledContentColor = confirmFg.copy(alpha = 0.6f),
                                    ) else MiuixButtonDefaults.buttonColorsPrimary(),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text(confirmLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            } else {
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
    ThetaPageWindow {
        WithSafeSquircle {
            if (useGlass) {
                GlassDialog(
                    show = true,
                    backdrop = currentGlassOverlayBackdrop(),
                    modifier = Modifier.semantics { dialog() },
                    title = title,
                    titleColor = colors.onSurface,
                    containerColor = dialogBg,
                    onDismissRequest = onDismissRequest,
                    content = dialogBody,
                )
            } else {
                WindowDialog(
                    show = true,
                    title = title,
                    titleColor = colors.onSurface,
                    backgroundColor = dialogBg,
                    onDismissRequest = onDismissRequest,
                    content = dialogBody,
                )
            }
        }
    }
}

/** Equal-width dialog actions, dismiss first, built from the same buttons every page uses. */
@Composable
private fun HyperDialogActions(
    confirmLabel: String?, onConfirm: (() -> Unit)?, confirmEnabled: Boolean,
    dismissLabel: String?, onDismiss: (() -> Unit)?, dismissEnabled: Boolean,
    destructive: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (dismissLabel != null && onDismiss != null) ThetaTonalButton(
            onClick = onDismiss,
            modifier = Modifier.weight(1f),
            enabled = dismissEnabled,
        ) { Text(dismissLabel) }
        if (confirmLabel != null && onConfirm != null) ThetaPrimaryButton(
            onClick = onConfirm,
            modifier = Modifier.weight(1f),
            enabled = confirmEnabled,
            containerColor = if (destructive) colors.error else Color.Unspecified,
            contentColor = if (destructive) colors.onError else Color.Unspecified,
        ) { Text(confirmLabel) }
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
        Md3Dialog(title, onDismiss, confirmLabel, onConfirm, confirmEnabled, dismissLabel, onDismiss, dismissEnabled, destructive) {
            Text(message)
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val dialogBg = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    val secondaryBg = if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerHigh
    val confirmBg = if (destructive) colors.error else colors.primary
    val confirmFg = if (destructive) colors.onError else colors.onPrimary
    val useGlass = LocalThetaGlassHostMounted.current && LocalEnableBlur.current
    val buttons: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (useGlass) {
                GlassDialogButton(
                    onClick = onDismiss,
                    enabled = dismissEnabled,
                    role = GlassDialogButtonRole.Normal,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(dismissLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                GlassDialogButton(
                    onClick = onConfirm,
                    enabled = confirmEnabled,
                    role = GlassDialogButtonRole.Primary,
                    colors = if (destructive) MiuixButtonDefaults.buttonColorsPrimary(
                        color = confirmBg,
                        disabledColor = confirmBg.copy(alpha = 0.38f),
                        contentColor = confirmFg,
                        disabledContentColor = confirmFg.copy(alpha = 0.6f),
                    ) else MiuixButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(confirmLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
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
        }
    }
    ThetaPageWindow { WithSafeSquircle {
        if (useGlass) {
            GlassDialog(
                show = true,
                backdrop = currentGlassOverlayBackdrop(),
                modifier = Modifier.semantics { dialog() },
                title = title,
                titleColor = colors.onSurface,
                summary = message,
                summaryColor = colors.onSurfaceVariant,
                containerColor = dialogBg,
                onDismissRequest = onDismiss,
                content = buttons,
            )
        } else {
            WindowDialog(
                show = true,
                title = title,
                titleColor = colors.onSurface,
                summary = message,
                summaryColor = colors.onSurfaceVariant,
                backgroundColor = dialogBg,
                onDismissRequest = onDismiss,
                content = buttons,
            )
        }
    } }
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
    val bg = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    val useGlass = LocalThetaGlassHostMounted.current && LocalEnableBlur.current
    ThetaPageWindow {
        WithSafeSquircle {
            if (useGlass) {
                GlassBottomSheet(
                    show = true,
                    backdrop = currentGlassOverlayBackdrop(),
                    progressiveBlur = LocalEnableBlur.current && isRuntimeShaderSupported(),
                    modifier = modifier.semantics { dialog() },
                    containerColor = bg,
                    onDismissRequest = onDismissRequest,
                ) { _ ->
                    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp, vertical = 12.dp), content = content)
                    }
                }
            } else {
                top.yukonga.miuix.kmp.window.WindowBottomSheet(
                    show = true,
                    modifier = modifier,
                    backgroundColor = bg,
                    onDismissRequest = onDismissRequest,
                ) {
                    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp, vertical = 12.dp), content = content)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Md3BottomSheet(
    onDismissRequest: () -> Unit, modifier: Modifier, skipPartiallyExpanded: Boolean, content: @Composable ColumnScope.() -> Unit,
) {
    ThetaPageWindow {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
            shape = LocalThetaThemeTokens.current.sheetShape,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            dragHandle = { BottomSheetDefaults.DragHandle() },
        ) {
            Column(Modifier.fillMaxWidth().imePadding(), content = content)
        }
    }
}
