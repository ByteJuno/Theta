package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.sdk.ui.LocalThetaPageBack
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextRole
import io.github.bytejuno.thetacore.sdk.ui.ThetaUiKit
import io.github.bytejuno.thetacore.sdk.ui.ThetaUiStyle
import io.github.bytejuno.thetacore.sdk.ui.ThetaUiTokens
import io.github.bytejuno.thetacore.sdk.ui.thetaUiTokens
import io.github.bytejuno.thetacore.settings.Md3Link
import io.github.bytejuno.thetacore.settings.Md3SettingsCard
import io.github.bytejuno.thetacore.settings.Md3SettingsShell
import io.github.bytejuno.thetacore.settings.MiuixLink
import io.github.bytejuno.thetacore.settings.MiuixSettingsCard
import io.github.bytejuno.thetacore.settings.LocalHostBackSurfaceRegistry
import io.github.bytejuno.thetacore.settings.LocalSettingsOverscrollCallback
import io.github.bytejuno.thetacore.settings.LocalSettingsSidePadding
import io.github.bytejuno.thetacore.settings.LocalSettingsTopBarPadding
import io.github.bytejuno.thetacore.settings.MiuixSettingsShell
import io.github.bytejuno.thetacore.settings.SettingsBackSurface
import io.github.bytejuno.thetacore.settings.UnclippedVerticalScroll
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsItemGroup
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** True when the host wrapper around a plugin page already applied safeDrawingPadding(). */
internal val LocalHostSystemBarsConsumed = staticCompositionLocalOf { false }

internal fun hostThetaUiTokens(
    colors: ColorScheme,
    tokens: ThetaThemeTokens,
    dark: Boolean,
): ThetaUiTokens = thetaUiTokens {
    style = if (tokens.hyper) ThetaUiStyle.HYPER else ThetaUiStyle.MATERIAL3
    isDark = dark
    canvas = tokens.canvas
    surface = colors.surface
    cardContainer = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerLow else colors.surfaceContainerLowest
    surfaceContainer = colors.surfaceContainer
    surfaceContainerHigh = colors.surfaceContainerHigh
    primary = colors.primary
    onPrimary = colors.onPrimary
    primaryContainer = colors.primaryContainer
    onPrimaryContainer = colors.onPrimaryContainer
    onSurface = colors.onSurface
    onSurfaceVariant = colors.onSurfaceVariant
    disabledContent = colors.disabledContentColor
    outline = colors.outline
    outlineVariant = colors.outlineVariant
    error = colors.error
    onError = colors.onError
    errorContainer = colors.errorContainer
    onErrorContainer = colors.onErrorContainer
    brandAccent = tokens.brandAccent
    userBubbleContainer = tokens.userBubbleContainer
    onUserBubble = tokens.onUserBubble
    composerContainer = tokens.composerContainer
    pageInset = tokens.pageInset
    contentGap = tokens.contentGap
    smallGap = tokens.smallGap
    cardCorner = tokens.cardCorner
    statusCorner = tokens.statusCorner
    sheetCorner = tokens.sheetCorner
    cornerScale = tokens.cornerScale
    cardShape = tokens.cardShape
    statusShape = tokens.statusShape
    sheetShape = tokens.sheetShape
}

/**
 * Host implementation of [ThetaUiKit] backed by the real Miuix (Hyper) and Material 3 Expressive
 * components so plugins automatically inherit Theta's active theme, colors, shapes, and scaling.
 */
internal object HostThetaUiKit : ThetaUiKit {
    @Composable
    override fun Text(
        text: String,
        modifier: Modifier,
        role: ThetaTextRole,
        color: Color,
        maxLines: Int,
        overflow: TextOverflow,
        fontWeight: FontWeight?,
    ) {
        val typography = MaterialTheme.typography
        val base = when (role) {
            ThetaTextRole.HEADLINE -> typography.headlineSmall
            ThetaTextRole.TITLE_LARGE -> typography.titleLarge
            ThetaTextRole.TITLE_MEDIUM -> typography.titleMedium
            ThetaTextRole.TITLE_SMALL -> typography.titleSmall
            ThetaTextRole.BODY_LARGE -> typography.bodyLarge
            ThetaTextRole.BODY_MEDIUM -> typography.bodyMedium
            ThetaTextRole.BODY_SMALL -> typography.bodySmall
            ThetaTextRole.LABEL_LARGE -> typography.labelLarge
            ThetaTextRole.LABEL_MEDIUM -> typography.labelMedium
            ThetaTextRole.LABEL_SMALL -> typography.labelSmall
        }
        MaterialText(
            text = text,
            modifier = modifier,
            style = base.copy(lineHeightStyle = EditorialLineHeightStyle),
            color = color,
            maxLines = maxLines,
            overflow = overflow,
            fontWeight = fontWeight,
        )
    }

    @Composable
    override fun SettingsPage(
        title: String,
        onBack: (() -> Unit)?,
        canGoBack: Boolean,
        subtitle: String?,
        headerAction: @Composable () -> Unit,
        actions: @Composable () -> Unit,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val resolvedBack = onBack ?: LocalThetaPageBack.current
        val backEnabled = canGoBack && resolvedBack != null
        val applyInsets = !LocalHostSystemBarsConsumed.current
        val scroll = rememberScrollState()
        val backRegistry = LocalHostBackSurfaceRegistry.current
        if (backRegistry != null) {
            DisposableEffect(backRegistry) {
                backRegistry.activeSurfaces++
                onDispose { backRegistry.activeSurfaces = (backRegistry.activeSurfaces - 1).coerceAtLeast(0) }
            }
        }
        SettingsBackSurface(
            onBack = { resolvedBack?.invoke() },
            canGoBack = backEnabled,
            interceptBack = resolvedBack != null,
        ) {
            when (LocalThetaThemeTokens.current.uiStyle) {
                UiStyle.HYPER -> MiuixSettingsShell(
                    title = title,
                    onBack = { resolvedBack?.invoke() },
                    canGoBack = backEnabled,
                    subtitle = subtitle,
                    headerAction = headerAction,
                    applySystemBarInsets = applyInsets,
                    contentUnderTopBar = true,
                ) {
                    val topPadding = LocalSettingsTopBarPadding.current.calculateTopPadding()
                    val sidePadding = LocalSettingsSidePadding.current
                    val onOverscroll = LocalSettingsOverscrollCallback.current
                    Box(
                        Modifier.fillMaxSize()
                            .scrollEndHaptic()
                            .overScrollVertical(onOffsetChanged = { onOverscroll?.invoke(it) }),
                    ) {
                        UnclippedVerticalScroll(Modifier.fillMaxSize().padding(top = topPadding)) {
                            Column(
                                Modifier.fillMaxWidth().padding(
                                    start = sidePadding + 12.dp,
                                    end = sidePadding + 12.dp,
                                    top = 8.dp,
                                    bottom = 32.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                content()
                                actions()
                            }
                        }
                    }
                }
                UiStyle.MATERIAL3 -> Md3SettingsShell(
                    title = title,
                    onBack = { resolvedBack?.invoke() },
                    scroll = scroll,
                    canGoBack = backEnabled,
                    subtitle = subtitle,
                    headerAction = headerAction,
                    applySystemBarInsets = applyInsets,
                ) {
                    val sidePadding = LocalSettingsSidePadding.current
                    Column(
                        Modifier.fillMaxSize().verticalScroll(scroll)
                            .padding(start = sidePadding + 16.dp, end = sidePadding + 16.dp, top = 10.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        content()
                        actions()
                    }
                }
            }
        }
    }

    @Composable
    override fun SectionTitle(text: String, modifier: Modifier) {
        Box(modifier) { SettingsSectionTitle(text) }
    }

    @Composable
    override fun Card(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
        when (LocalThetaThemeTokens.current.uiStyle) {
            UiStyle.HYPER -> MiuixSettingsCard(modifier = modifier, content = content)
            UiStyle.MATERIAL3 -> Md3SettingsCard(modifier = modifier, content = content)
        }
    }

    @Composable
    override fun ItemGroup(size: Int, modifier: Modifier, item: @Composable (Int) -> Unit) {
        Box(modifier) { SettingsItemGroup(size, item) }
    }

    @Composable
    override fun HintText(text: String, modifier: Modifier) {
        Box(modifier) { SettingsHintText(text) }
    }

    @Composable
    override fun Divider(modifier: Modifier, insetStart: Dp, insetEnd: Dp) {
        Box(modifier) { SettingsCardDivider(insetStart, insetEnd) }
    }

    @Composable
    override fun StatusBadge(label: String, positive: Boolean, modifier: Modifier) {
        Box(modifier) { SettingsStatusBadge(label, positive) }
    }

    @Composable
    override fun EmptyStateCard(
        title: String,
        message: String,
        modifier: Modifier,
        actionLabel: String?,
        actionEnabled: Boolean,
        onAction: (() -> Unit)?,
        icon: (@Composable () -> Unit)?,
    ) {
        val colors = MaterialTheme.colorScheme
        val hyper = LocalThetaThemeTokens.current.hyper
        if (hyper) {
            Column(
                modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 440.dp).padding(horizontal = 24.dp, vertical = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (icon != null) {
                    WithSafeSquircle {
                        Box(
                            Modifier.size(48.dp).squircleSurface(color = colors.surfaceContainerHigh, cornerRadius = thetaCorner(Corner.TILE)),
                            contentAlignment = Alignment.Center,
                        ) { icon() }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                MaterialText(
                    title,
                    style = MaterialTheme.typography.titleMedium.copy(lineHeightStyle = EditorialLineHeightStyle),
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
                MaterialText(
                    message,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeightStyle = EditorialLineHeightStyle),
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (actionLabel != null && onAction != null) {
                    Spacer(Modifier.height(8.dp))
                    ThetaTonalButton(onClick = onAction, enabled = actionEnabled) {
                        MaterialText(actionLabel)
                    }
                }
            }
            return
        }
        Card(modifier = modifier) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (icon != null) {
                    Surface(
                        shape = CircleShape,
                        color = colors.primaryContainer,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) { icon() }
                    }
                }
                MaterialText(title, style = MaterialTheme.typography.titleMedium)
                MaterialText(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                if (actionLabel != null && onAction != null) {
                    ThetaTonalButton(onClick = onAction, enabled = actionEnabled) {
                        MaterialText(actionLabel)
                    }
                }
            }
        }
    }

    @Composable
    override fun SwitchRow(
        title: String,
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
        modifier: Modifier,
        subtitle: String?,
        enabled: Boolean,
    ) {
        SettingsSwitchRow(
            title = title,
            checked = checked,
            onCheckedChange = onCheckedChange,
            subtitle = subtitle,
            enabled = enabled,
            switchModifier = modifier,
        )
    }

    @Composable
    override fun RadioRow(
        label: String,
        selected: Boolean,
        onClick: () -> Unit,
        modifier: Modifier,
        subtitle: String?,
        enabled: Boolean,
    ) {
        Box(modifier) {
            SettingsRadioRow(
                label = label,
                selected = selected,
                enabled = enabled,
                subtitle = subtitle,
                onClick = onClick,
            )
        }
    }

    @Composable
    override fun LinkRow(
        title: String,
        onClick: () -> Unit,
        modifier: Modifier,
        summary: String?,
        enabled: Boolean,
        leadingContent: (@Composable () -> Unit)?,
        trailingContent: (@Composable () -> Unit)?,
    ) {
        when (LocalThetaThemeTokens.current.uiStyle) {
            UiStyle.HYPER -> MiuixLink(
                title = title,
                summary = summary,
                icon = null,
                enabled = enabled,
                leadingContent = leadingContent,
                modifier = modifier,
                trailingContent = trailingContent,
                onClick = onClick,
            )
            UiStyle.MATERIAL3 -> Md3Link(
                title = title,
                summary = summary,
                icon = null,
                enabled = enabled,
                leadingContent = leadingContent,
                modifier = modifier,
                trailingContent = trailingContent,
                onClick = onClick,
            )
        }
    }

    @Composable
    override fun Switch(
        checked: Boolean,
        onCheckedChange: ((Boolean) -> Unit)?,
        modifier: Modifier,
        enabled: Boolean,
    ) {
        ThetaSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = modifier)
    }

    @Composable
    override fun Checkbox(
        checked: Boolean,
        onCheckedChange: ((Boolean) -> Unit)?,
        modifier: Modifier,
        enabled: Boolean,
    ) {
        ThetaCheckbox(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
    }

    @Composable
    override fun Slider(
        value: Float,
        onValueChange: (Float) -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        valueRange: ClosedFloatingPointRange<Float>,
        steps: Int,
        onValueChangeFinished: (() -> Unit)?,
    ) {
        ThetaSlider(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
        )
    }

    @Composable
    override fun PrimaryButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) {
        ThetaPrimaryButton(onClick = onClick, modifier = modifier, enabled = enabled, cornerRadius = cornerRadius, content = content)
    }

    @Composable
    override fun SecondaryButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) {
        ThetaSecondaryButton(onClick = onClick, modifier = modifier, enabled = enabled, cornerRadius = cornerRadius, content = content)
    }

    @Composable
    override fun TonalButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) {
        ThetaTonalButton(onClick = onClick, modifier = modifier, enabled = enabled, cornerRadius = cornerRadius, content = content)
    }

    @Composable
    override fun FilterChip(
        selected: Boolean,
        onClick: () -> Unit,
        label: String,
        modifier: Modifier,
        enabled: Boolean,
        maxLabelWidth: Dp,
        leadingIcon: (@Composable () -> Unit)?,
    ) {
        ThetaFilterChip(
            selected = selected,
            onClick = onClick,
            label = label,
            modifier = modifier,
            enabled = enabled,
            maxLabelWidth = maxLabelWidth,
            leadingIcon = leadingIcon,
        )
    }

    @Composable
    override fun SegmentedTabs(
        labels: List<String>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        compact: Boolean,
    ) {
        ThetaSegmentedTabs(
            labels = labels,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            modifier = modifier,
            enabled = enabled,
            contentPadding = PaddingValues(0.dp),
            compact = compact,
        )
    }

    @Composable
    override fun TextField(
        value: String,
        onValueChange: (String) -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        readOnly: Boolean,
        label: (@Composable () -> Unit)?,
        placeholder: (@Composable () -> Unit)?,
        leadingIcon: (@Composable () -> Unit)?,
        trailingIcon: (@Composable () -> Unit)?,
        supportingText: (@Composable () -> Unit)?,
        isError: Boolean,
        singleLine: Boolean,
        minLines: Int,
        maxLines: Int,
        keyboardOptions: KeyboardOptions,
        visualTransformation: VisualTransformation,
    ) {
        ThetaTextField(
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
        )
    }

    @Composable
    override fun CircularProgress(modifier: Modifier, size: Dp, strokeWidth: Dp, color: Color) {
        val resolved = if (color == Color.Unspecified) MaterialTheme.colorScheme.primary else color
        ThetaCircularProgress(modifier = modifier, size = size, strokeWidth = strokeWidth, color = resolved)
    }

    @Composable
    override fun LinearProgress(modifier: Modifier, progress: (() -> Float)?) {
        ThetaLinearProgress(modifier = modifier, progress = progress)
    }

    @Composable
    override fun Dialog(
        title: String?,
        onDismissRequest: () -> Unit,
        confirmLabel: String?,
        onConfirm: (() -> Unit)?,
        confirmEnabled: Boolean,
        dismissLabel: String?,
        onDismiss: (() -> Unit)?,
        dismissEnabled: Boolean,
        destructive: Boolean,
        wide: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        ThetaDialog(
            title = title,
            onDismissRequest = onDismissRequest,
            confirmLabel = confirmLabel,
            onConfirm = onConfirm,
            confirmEnabled = confirmEnabled,
            dismissLabel = dismissLabel,
            onDismiss = onDismiss,
            dismissEnabled = dismissEnabled,
            destructive = destructive,
            wide = wide,
            content = content,
        )
    }

    @Composable
    override fun ConfirmDialog(
        title: String,
        message: String,
        confirmLabel: String,
        dismissLabel: String,
        onConfirm: () -> Unit,
        onDismiss: () -> Unit,
        confirmEnabled: Boolean,
        dismissEnabled: Boolean,
        destructive: Boolean,
    ) {
        ThetaConfirmDialog(
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            dismissLabel = dismissLabel,
            confirmEnabled = confirmEnabled,
            dismissEnabled = dismissEnabled,
            destructive = destructive,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
    }

    @Composable
    override fun BottomSheet(
        onDismissRequest: () -> Unit,
        modifier: Modifier,
        skipPartiallyExpanded: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        ThetaBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            skipPartiallyExpanded = skipPartiallyExpanded,
            content = content,
        )
    }

    @Composable
    override fun DropdownMenu(
        expanded: Boolean,
        onDismissRequest: () -> Unit,
        modifier: Modifier,
        offset: DpOffset,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        ThetaDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            offset = offset,
            content = content,
        )
    }
}
