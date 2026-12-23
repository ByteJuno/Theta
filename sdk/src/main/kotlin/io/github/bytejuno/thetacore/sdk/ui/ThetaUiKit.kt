package io.github.bytejuno.thetacore.sdk.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog as ComposeDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

/**
 * Host-supplied component kit allowing plugins to automatically inherit Theta's active UI style
 * (Miuix/HyperOS or Material 3 Expressive) without depending on internal host libraries or Miuix.
 *
 * Every method declares explicit parameters (no default values on `@Composable` interface methods)
 * and delegates to [FallbackThetaUiKit] by default so future additions preserve binary compatibility.
 */
interface ThetaUiKit {
    @Composable
    fun Text(
        text: String,
        modifier: Modifier,
        role: ThetaTextRole,
        color: Color,
        maxLines: Int,
        overflow: TextOverflow,
        fontWeight: FontWeight?,
    ) = FallbackThetaUiKit.Text(text, modifier, role, color, maxLines, overflow, fontWeight)

    @Composable
    fun SettingsPage(
        title: String,
        onBack: (() -> Unit)?,
        canGoBack: Boolean,
        subtitle: String?,
        headerAction: @Composable () -> Unit,
        actions: @Composable () -> Unit,
        content: @Composable ColumnScope.() -> Unit,
    ) = FallbackThetaUiKit.SettingsPage(title, onBack, canGoBack, subtitle, headerAction, actions, content)

    @Composable
    fun SectionTitle(
        text: String,
        modifier: Modifier,
    ) = FallbackThetaUiKit.SectionTitle(text, modifier)

    @Composable
    fun Card(
        modifier: Modifier,
        content: @Composable ColumnScope.() -> Unit,
    ) = FallbackThetaUiKit.Card(modifier, content)

    @Composable
    fun ItemGroup(
        size: Int,
        modifier: Modifier,
        item: @Composable (Int) -> Unit,
    ) = FallbackThetaUiKit.ItemGroup(size, modifier, item)

    @Composable
    fun HintText(
        text: String,
        modifier: Modifier,
    ) = FallbackThetaUiKit.HintText(text, modifier)

    @Composable
    fun Divider(
        modifier: Modifier,
        insetStart: Dp,
        insetEnd: Dp,
    ) = FallbackThetaUiKit.Divider(modifier, insetStart, insetEnd)

    @Composable
    fun StatusBadge(
        label: String,
        positive: Boolean,
        modifier: Modifier,
    ) = FallbackThetaUiKit.StatusBadge(label, positive, modifier)

    @Composable
    fun EmptyStateCard(
        title: String,
        message: String,
        modifier: Modifier,
        actionLabel: String?,
        actionEnabled: Boolean,
        onAction: (() -> Unit)?,
        icon: (@Composable () -> Unit)?,
    ) = FallbackThetaUiKit.EmptyStateCard(title, message, modifier, actionLabel, actionEnabled, onAction, icon)

    @Composable
    fun SwitchRow(
        title: String,
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
        modifier: Modifier,
        subtitle: String?,
        enabled: Boolean,
    ) = FallbackThetaUiKit.SwitchRow(title, checked, onCheckedChange, modifier, subtitle, enabled)

    @Composable
    fun RadioRow(
        label: String,
        selected: Boolean,
        onClick: () -> Unit,
        modifier: Modifier,
        subtitle: String?,
        enabled: Boolean,
    ) = FallbackThetaUiKit.RadioRow(label, selected, onClick, modifier, subtitle, enabled)

    @Composable
    fun LinkRow(
        title: String,
        onClick: () -> Unit,
        modifier: Modifier,
        summary: String?,
        enabled: Boolean,
        leadingContent: (@Composable () -> Unit)?,
        trailingContent: (@Composable () -> Unit)?,
    ) = FallbackThetaUiKit.LinkRow(title, onClick, modifier, summary, enabled, leadingContent, trailingContent)

    @Composable
    fun Switch(
        checked: Boolean,
        onCheckedChange: ((Boolean) -> Unit)?,
        modifier: Modifier,
        enabled: Boolean,
    ) = FallbackThetaUiKit.Switch(checked, onCheckedChange, modifier, enabled)

    @Composable
    fun Checkbox(
        checked: Boolean,
        onCheckedChange: ((Boolean) -> Unit)?,
        modifier: Modifier,
        enabled: Boolean,
    ) = FallbackThetaUiKit.Checkbox(checked, onCheckedChange, modifier, enabled)

    @Composable
    fun Slider(
        value: Float,
        onValueChange: (Float) -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        valueRange: ClosedFloatingPointRange<Float>,
        steps: Int,
        onValueChangeFinished: (() -> Unit)?,
    ) = FallbackThetaUiKit.Slider(value, onValueChange, modifier, enabled, valueRange, steps, onValueChangeFinished)

    @Composable
    fun PrimaryButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) = FallbackThetaUiKit.PrimaryButton(onClick, modifier, enabled, cornerRadius, content)

    @Composable
    fun SecondaryButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) = FallbackThetaUiKit.SecondaryButton(onClick, modifier, enabled, cornerRadius, content)

    @Composable
    fun TonalButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) = FallbackThetaUiKit.TonalButton(onClick, modifier, enabled, cornerRadius, content)

    @Composable
    fun FilterChip(
        selected: Boolean,
        onClick: () -> Unit,
        label: String,
        modifier: Modifier,
        enabled: Boolean,
        maxLabelWidth: Dp,
        leadingIcon: (@Composable () -> Unit)?,
    ) = FallbackThetaUiKit.FilterChip(selected, onClick, label, modifier, enabled, maxLabelWidth, leadingIcon)

    @Composable
    fun SegmentedTabs(
        labels: List<String>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        compact: Boolean,
    ) = FallbackThetaUiKit.SegmentedTabs(labels, selectedIndex, onSelect, modifier, enabled, compact)

    @Composable
    fun TextField(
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
    ) = FallbackThetaUiKit.TextField(
        value, onValueChange, modifier, enabled, readOnly, label, placeholder,
        leadingIcon, trailingIcon, supportingText, isError, singleLine, minLines, maxLines,
        keyboardOptions, visualTransformation,
    )

    @Composable
    fun CircularProgress(
        modifier: Modifier,
        size: Dp,
        strokeWidth: Dp,
        color: Color,
    ) = FallbackThetaUiKit.CircularProgress(modifier, size, strokeWidth, color)

    @Composable
    fun LinearProgress(
        modifier: Modifier,
        progress: (() -> Float)?,
    ) = FallbackThetaUiKit.LinearProgress(modifier, progress)

    @Composable
    fun Dialog(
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
    ) = FallbackThetaUiKit.Dialog(
        title, onDismissRequest, confirmLabel, onConfirm, confirmEnabled,
        dismissLabel, onDismiss, dismissEnabled, destructive, wide, content,
    )

    @Composable
    fun ConfirmDialog(
        title: String,
        message: String,
        confirmLabel: String,
        dismissLabel: String,
        onConfirm: () -> Unit,
        onDismiss: () -> Unit,
        confirmEnabled: Boolean,
        dismissEnabled: Boolean,
        destructive: Boolean,
    ) = FallbackThetaUiKit.ConfirmDialog(
        title, message, confirmLabel, dismissLabel, onConfirm, onDismiss,
        confirmEnabled, dismissEnabled, destructive,
    )

    @Composable
    fun BottomSheet(
        onDismissRequest: () -> Unit,
        modifier: Modifier,
        skipPartiallyExpanded: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) = FallbackThetaUiKit.BottomSheet(onDismissRequest, modifier, skipPartiallyExpanded, content)

    @Composable
    fun DropdownMenu(
        expanded: Boolean,
        onDismissRequest: () -> Unit,
        modifier: Modifier,
        offset: DpOffset,
        content: @Composable ColumnScope.() -> Unit,
    ) = FallbackThetaUiKit.DropdownMenu(expanded, onDismissRequest, modifier, offset, content)
}

/** Active component kit injected by the Theta host, falling back to [FallbackThetaUiKit] in standalone previews/tests. */
val LocalThetaUiKit = staticCompositionLocalOf<ThetaUiKit> { FallbackThetaUiKit }

private fun fallbackTextStyle(role: ThetaTextRole): TextStyle = when (role) {
    ThetaTextRole.HEADLINE -> TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 32.sp)
    ThetaTextRole.TITLE_LARGE -> TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 28.sp)
    ThetaTextRole.TITLE_MEDIUM -> TextStyle(fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 23.sp)
    ThetaTextRole.TITLE_SMALL -> TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 21.sp)
    ThetaTextRole.BODY_LARGE -> TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp)
    ThetaTextRole.BODY_MEDIUM -> TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp)
    ThetaTextRole.BODY_SMALL -> TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    ThetaTextRole.LABEL_LARGE -> TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp)
    ThetaTextRole.LABEL_MEDIUM -> TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 17.sp)
    ThetaTextRole.LABEL_SMALL -> TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.5.sp, lineHeight = 15.sp)
}

/**
 * Pure Compose Foundation/UI fallback used outside the Theta host (for example in unit tests or previews).
 */
internal object FallbackThetaUiKit : ThetaUiKit {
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
        val tokens = LocalThetaUiTokens.current
        val base = fallbackTextStyle(role)
        val resolvedColor = if (color == Color.Unspecified) tokens.onSurface else color
        BasicText(
            text = text,
            modifier = modifier,
            style = base.copy(color = resolvedColor, fontWeight = fontWeight ?: base.fontWeight),
            maxLines = maxLines,
            overflow = overflow,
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
        val tokens = LocalThetaUiTokens.current
        val resolvedBack = onBack ?: LocalThetaPageBack.current
        val scroll = rememberScrollState()
        Column(modifier = Modifier.fillMaxWidth().background(tokens.canvas)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (resolvedBack != null) {
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable(enabled = canGoBack, role = Role.Button, onClick = resolvedBack),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("<", Modifier, ThetaTextRole.TITLE_MEDIUM,
                            if (canGoBack) tokens.onSurface else tokens.disabledContent, 1, TextOverflow.Clip, null)
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, Modifier, ThetaTextRole.TITLE_LARGE, tokens.onSurface, 1, TextOverflow.Ellipsis, null)
                    if (subtitle != null) {
                        Text(subtitle, Modifier, ThetaTextRole.BODY_SMALL, tokens.onSurfaceVariant, 1, TextOverflow.Ellipsis, null)
                    }
                }
                headerAction()
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .padding(horizontal = tokens.pageInset, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
            ) {
                content()
                actions()
            }
        }
    }

    @Composable
    override fun SectionTitle(text: String, modifier: Modifier) {
        val tokens = LocalThetaUiTokens.current
        Text(
            text = text,
            modifier = modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
            role = ThetaTextRole.LABEL_LARGE,
            color = if (tokens.isHyper) tokens.onSurfaceVariant else tokens.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold,
        )
    }

    @Composable
    override fun Card(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
        val tokens = LocalThetaUiTokens.current
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(tokens.cardShape)
                .background(tokens.cardContainer),
            content = content,
        )
    }

    @Composable
    override fun ItemGroup(size: Int, modifier: Modifier, item: @Composable (Int) -> Unit) {
        if (size <= 0) return
        val tokens = LocalThetaUiTokens.current
        Card(modifier = modifier) {
            repeat(size) { index ->
                if (index > 0) Divider(Modifier, tokens.pageInset, 16.dp)
                item(index)
            }
        }
    }

    @Composable
    override fun HintText(text: String, modifier: Modifier) {
        val tokens = LocalThetaUiTokens.current
        Text(
            text = text,
            modifier = modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            role = ThetaTextRole.BODY_SMALL,
            color = tokens.onSurfaceVariant,
            maxLines = Int.MAX_VALUE,
            overflow = TextOverflow.Clip,
            fontWeight = null,
        )
    }

    @Composable
    override fun Divider(modifier: Modifier, insetStart: Dp, insetEnd: Dp) {
        val tokens = LocalThetaUiTokens.current
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(start = insetStart, end = insetEnd)
                .height(0.5.dp)
                .background(tokens.outlineVariant.copy(alpha = 0.4f)),
        )
    }

    @Composable
    override fun StatusBadge(label: String, positive: Boolean, modifier: Modifier) {
        val tokens = LocalThetaUiTokens.current
        val bg = if (positive) tokens.primaryContainer.copy(alpha = 0.72f) else tokens.surfaceContainerHigh
        val fg = if (positive) tokens.onPrimaryContainer else tokens.onSurfaceVariant
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(label, Modifier, ThetaTextRole.LABEL_SMALL, fg, 1, TextOverflow.Ellipsis, null)
        }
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
        val tokens = LocalThetaUiTokens.current
        Card(modifier = modifier) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (icon != null) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(tokens.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) { icon() }
                }
                Text(title, Modifier, ThetaTextRole.TITLE_MEDIUM, tokens.onSurface, Int.MAX_VALUE, TextOverflow.Clip, null)
                Text(message, Modifier, ThetaTextRole.BODY_MEDIUM, tokens.onSurfaceVariant, Int.MAX_VALUE, TextOverflow.Clip, null)
                if (actionLabel != null && onAction != null) {
                    TonalButton(onAction, Modifier, actionEnabled, 16.dp) {
                        Text(
                            actionLabel, Modifier, ThetaTextRole.LABEL_LARGE,
                            if (actionEnabled) tokens.onSurface else tokens.disabledContent,
                            1, TextOverflow.Ellipsis, null,
                        )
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
        val tokens = LocalThetaUiTokens.current
        Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, Modifier, ThetaTextRole.BODY_LARGE,
                    if (enabled) tokens.onSurface else tokens.disabledContent, Int.MAX_VALUE, TextOverflow.Clip, FontWeight.Medium)
                if (subtitle != null) {
                    Text(subtitle, Modifier, ThetaTextRole.BODY_SMALL,
                        if (enabled) tokens.onSurfaceVariant else tokens.disabledContent, Int.MAX_VALUE, TextOverflow.Clip, null)
                }
            }
            Switch(checked, null, Modifier, enabled)
        }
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
        val tokens = LocalThetaUiTokens.current
        Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .border(
                        width = if (selected) 6.dp else 2.dp,
                        color = when {
                            !enabled -> tokens.disabledContent
                            selected -> tokens.primary
                            else -> tokens.outline
                        },
                        shape = CircleShape,
                    ),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, Modifier, ThetaTextRole.BODY_LARGE,
                    when {
                        !enabled -> tokens.disabledContent
                        selected -> tokens.primary
                        else -> tokens.onSurface
                    }, Int.MAX_VALUE, TextOverflow.Clip, null)
                if (subtitle != null) {
                    Text(subtitle, Modifier, ThetaTextRole.BODY_SMALL,
                        if (enabled) tokens.onSurfaceVariant else tokens.disabledContent, Int.MAX_VALUE, TextOverflow.Clip, null)
                }
            }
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
        val tokens = LocalThetaUiTokens.current
        Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            leadingContent?.invoke()
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, Modifier, ThetaTextRole.BODY_LARGE,
                    if (enabled) tokens.onSurface else tokens.disabledContent, Int.MAX_VALUE, TextOverflow.Clip, FontWeight.Medium)
                if (summary != null) {
                    Text(summary, Modifier, ThetaTextRole.BODY_SMALL,
                        if (enabled) tokens.onSurfaceVariant else tokens.disabledContent, 2, TextOverflow.Ellipsis, null)
                }
            }
            if (trailingContent != null) {
                trailingContent()
            } else {
                Text(">", Modifier, ThetaTextRole.BODY_MEDIUM,
                    if (enabled) tokens.onSurfaceVariant else tokens.disabledContent, 1, TextOverflow.Clip, null)
            }
        }
    }

    @Composable
    override fun Switch(
        checked: Boolean,
        onCheckedChange: ((Boolean) -> Unit)?,
        modifier: Modifier,
        enabled: Boolean,
    ) {
        val tokens = LocalThetaUiTokens.current
        val trackColor = when {
            checked && enabled -> tokens.primary
            checked -> tokens.primary.copy(alpha = 0.38f)
            enabled -> tokens.outline.copy(alpha = 0.35f)
            else -> tokens.outline.copy(alpha = 0.22f)
        }
        val thumbColor = if (checked) tokens.onPrimary else Color.White
        val interaction = if (onCheckedChange != null) {
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
        } else {
            modifier
        }
        Box(modifier = interaction, contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(width = 48.dp, height = 28.dp)
                    .clip(CircleShape)
                    .background(trackColor)
                    .padding(3.dp),
                contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Box(modifier = Modifier.size(22.dp).clip(CircleShape).background(thumbColor))
            }
        }
    }

    @Composable
    override fun Checkbox(
        checked: Boolean,
        onCheckedChange: ((Boolean) -> Unit)?,
        modifier: Modifier,
        enabled: Boolean,
    ) {
        val tokens = LocalThetaUiTokens.current
        val fill = when {
            checked && enabled -> tokens.primary
            checked -> tokens.primary.copy(alpha = 0.38f)
            else -> Color.Transparent
        }
        val stroke = when {
            checked -> fill
            enabled -> tokens.outline
            else -> tokens.disabledContent
        }
        val interaction = if (onCheckedChange != null) {
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
        } else {
            modifier
        }
        Box(modifier = interaction, contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(fill)
                    .border(2.dp, stroke, RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Text("v", Modifier, ThetaTextRole.LABEL_SMALL, tokens.onPrimary, 1, TextOverflow.Clip, FontWeight.Bold)
                }
            }
        }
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
        val tokens = LocalThetaUiTokens.current
        val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
        val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .pointerInput(enabled, valueRange, steps) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = { onValueChangeFinished?.invoke() },
                        onHorizontalDrag = { change, _ ->
                            val raw = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val next = valueRange.start + raw * span
                            onValueChange(next)
                        },
                    )
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(tokens.surfaceContainerHigh),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(if (enabled) tokens.primary else tokens.primary.copy(alpha = 0.38f)),
            )
            val thumbOffset = ((maxWidth - 20.dp).coerceAtLeast(0.dp)) * fraction
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (enabled) tokens.onPrimary else tokens.disabledContent)
                    .border(2.dp, if (enabled) tokens.primary else tokens.disabledContent, CircleShape),
            )
        }
    }

    @Composable
    override fun PrimaryButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) {
        val tokens = LocalThetaUiTokens.current
        Row(
            modifier = modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(cornerRadius))
                .background(if (enabled) tokens.primary else tokens.primary.copy(alpha = 0.38f))
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }

    @Composable
    override fun SecondaryButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) {
        val tokens = LocalThetaUiTokens.current
        Row(
            modifier = modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(cornerRadius))
                .border(
                    BorderStroke(1.dp, tokens.outline.copy(alpha = if (enabled) 0.45f else 0.22f)),
                    RoundedCornerShape(cornerRadius),
                )
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }

    @Composable
    override fun TonalButton(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        cornerRadius: Dp,
        content: @Composable RowScope.() -> Unit,
    ) {
        val tokens = LocalThetaUiTokens.current
        Row(
            modifier = modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(cornerRadius))
                .background(if (enabled) tokens.surfaceContainerHigh else tokens.surfaceContainerHigh.copy(alpha = 0.5f))
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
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
        val tokens = LocalThetaUiTokens.current
        val bg = when {
            selected && enabled -> tokens.primary
            selected -> tokens.primary.copy(alpha = 0.38f)
            enabled -> tokens.surfaceContainerHigh
            else -> tokens.surfaceContainerHigh.copy(alpha = 0.55f)
        }
        val fg = when {
            selected && enabled -> tokens.onPrimary
            selected -> tokens.onPrimary.copy(alpha = 0.7f)
            enabled -> tokens.onSurface
            else -> tokens.disabledContent
        }
        Box(
            modifier = modifier
                .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(bg)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leadingIcon?.invoke()
                Text(
                    label,
                    if (maxLabelWidth != Dp.Unspecified) Modifier.widthIn(max = maxLabelWidth) else Modifier,
                    ThetaTextRole.LABEL_LARGE,
                    fg,
                    1,
                    TextOverflow.Ellipsis,
                    if (selected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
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
        val tokens = LocalThetaUiTokens.current
        val count = labels.size.coerceAtLeast(1)
        val clamped = selectedIndex.coerceIn(0, count - 1)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = if (compact) 4.dp else 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(tokens.surfaceContainerHigh)
                .padding(4.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            labels.forEachIndexed { index, label ->
                val selected = index == clamped
                val source = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (selected) tokens.cardContainer else Color.Transparent)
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
                        Modifier,
                        ThetaTextRole.LABEL_LARGE,
                        when {
                            !enabled -> tokens.disabledContent
                            selected -> tokens.onSurface
                            else -> tokens.onSurfaceVariant
                        },
                        1,
                        TextOverflow.Ellipsis,
                        if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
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
        val tokens = LocalThetaUiTokens.current
        val borderColor = if (isError) tokens.error else tokens.outlineVariant
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (label != null) Box(Modifier.padding(start = 4.dp)) { label() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(tokens.cardContainer)
                    .border(1.dp, borderColor, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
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
                    textStyle = fallbackTextStyle(ThetaTextRole.BODY_LARGE).copy(color = tokens.onSurface),
                    cursorBrush = SolidColor(if (isError) tokens.error else tokens.primary),
                    keyboardOptions = keyboardOptions,
                    visualTransformation = visualTransformation,
                    singleLine = singleLine,
                    minLines = minLines,
                    maxLines = maxLines,
                    decorationBox = { inner ->
                        if (value.isEmpty() && placeholder != null) placeholder()
                        inner()
                    },
                )
                trailingIcon?.invoke()
            }
            if (supportingText != null) Box(Modifier.padding(start = 4.dp)) { supportingText() }
        }
    }

    @Composable
    override fun CircularProgress(modifier: Modifier, size: Dp, strokeWidth: Dp, color: Color) {
        val tokens = LocalThetaUiTokens.current
        val resolved = if (color == Color.Unspecified) tokens.primary else color
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .border(strokeWidth, resolved, CircleShape),
        )
    }

    @Composable
    override fun LinearProgress(modifier: Modifier, progress: (() -> Float)?) {
        val tokens = LocalThetaUiTokens.current
        val fraction = (progress?.invoke() ?: 0.5f).coerceIn(0f, 1f)
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(tokens.primary.copy(alpha = 0.16f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(tokens.primary),
            )
        }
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
        val tokens = LocalThetaUiTokens.current
        ComposeDialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(usePlatformDefaultWidth = !wide),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(if (wide) 0.92f else 1f)
                    .clip(tokens.cardShape)
                    .background(tokens.cardContainer)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (title != null) {
                    Text(title, Modifier, ThetaTextRole.TITLE_MEDIUM, tokens.onSurface, Int.MAX_VALUE, TextOverflow.Clip, FontWeight.SemiBold)
                }
                content()
                if ((dismissLabel != null && onDismiss != null) || (confirmLabel != null && onConfirm != null)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (dismissLabel != null && onDismiss != null) {
                            TonalButton(onDismiss, Modifier.weight(1f), dismissEnabled, 16.dp) {
                                Text(dismissLabel, Modifier, ThetaTextRole.LABEL_LARGE,
                                    if (dismissEnabled) tokens.onSurface else tokens.disabledContent,
                                    1, TextOverflow.Ellipsis, null)
                            }
                        }
                        if (confirmLabel != null && onConfirm != null) {
                            val bg = if (destructive) tokens.error else tokens.primary
                            val fg = if (destructive) tokens.onError else tokens.onPrimary
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (confirmEnabled) bg else bg.copy(alpha = 0.38f))
                                    .clickable(enabled = confirmEnabled, role = Role.Button, onClick = onConfirm)
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(confirmLabel, Modifier, ThetaTextRole.LABEL_LARGE,
                                    if (confirmEnabled) fg else fg.copy(alpha = 0.6f),
                                    1, TextOverflow.Ellipsis, null)
                            }
                        }
                    }
                }
            }
        }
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
        val tokens = LocalThetaUiTokens.current
        Dialog(
            title = title,
            onDismissRequest = onDismiss,
            confirmLabel = confirmLabel,
            onConfirm = onConfirm,
            confirmEnabled = confirmEnabled,
            dismissLabel = dismissLabel,
            onDismiss = onDismiss,
            dismissEnabled = dismissEnabled,
            destructive = destructive,
            wide = false,
        ) {
            Text(message, Modifier, ThetaTextRole.BODY_MEDIUM, tokens.onSurfaceVariant, Int.MAX_VALUE, TextOverflow.Clip, null)
        }
    }

    @Composable
    override fun BottomSheet(
        onDismissRequest: () -> Unit,
        modifier: Modifier,
        skipPartiallyExpanded: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val tokens = LocalThetaUiTokens.current
        ComposeDialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(tokens.sheetShape)
                    .background(tokens.cardContainer)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                content = content,
            )
        }
    }

    @Composable
    override fun DropdownMenu(
        expanded: Boolean,
        onDismissRequest: () -> Unit,
        modifier: Modifier,
        offset: DpOffset,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        if (!expanded) return
        val tokens = LocalThetaUiTokens.current
        val density = LocalDensity.current
        val intOffset = with(density) { IntOffset(offset.x.roundToPx(), offset.y.roundToPx()) }
        Popup(
            offset = intOffset,
            onDismissRequest = onDismissRequest,
            properties = PopupProperties(focusable = true),
        ) {
            Column(
                modifier = modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(tokens.cardContainer)
                    .padding(vertical = 4.dp),
                content = content,
            )
        }
    }
}
