package io.github.bytejuno.thetacore.sdk.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

@Composable
fun ThetaText(
    text: String,
    modifier: Modifier = Modifier,
    role: ThetaTextRole = ThetaTextRole.BODY_MEDIUM,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    fontWeight: FontWeight? = null,
) = LocalThetaUiKit.current.Text(text, modifier, role, color, maxLines, overflow, fontWeight)

@Composable
fun ThetaSettingsPage(
    title: String,
    onBack: (() -> Unit)? = LocalThetaPageBack.current,
    canGoBack: Boolean = true,
    subtitle: String? = null,
    headerAction: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) = LocalThetaUiKit.current.SettingsPage(title, onBack, canGoBack, subtitle, headerAction, actions, content)

@Composable
fun ThetaSectionTitle(
    text: String,
    modifier: Modifier = Modifier,
) = LocalThetaUiKit.current.SectionTitle(text, modifier)

@Composable
fun ThetaCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = LocalThetaUiKit.current.Card(modifier, content)

@Composable
fun ThetaItemGroup(
    size: Int,
    modifier: Modifier = Modifier,
    item: @Composable (Int) -> Unit,
) = LocalThetaUiKit.current.ItemGroup(size, modifier, item)

@Composable
fun ThetaHintText(
    text: String,
    modifier: Modifier = Modifier,
) = LocalThetaUiKit.current.HintText(text, modifier)

@Composable
fun ThetaDivider(
    modifier: Modifier = Modifier,
    insetStart: Dp = ThetaUi.tokens.pageInset,
    insetEnd: Dp = if (insetStart == 0.dp) 0.dp else 16.dp,
) = LocalThetaUiKit.current.Divider(modifier, insetStart, insetEnd)

@Composable
fun ThetaStatusBadge(
    label: String,
    positive: Boolean,
    modifier: Modifier = Modifier,
) = LocalThetaUiKit.current.StatusBadge(label, positive, modifier)

@Composable
fun ThetaEmptyStateCard(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
) = LocalThetaUiKit.current.EmptyStateCard(title, message, modifier, actionLabel, actionEnabled, onAction, icon)

@Composable
fun ThetaSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) = LocalThetaUiKit.current.SwitchRow(title, checked, onCheckedChange, modifier, subtitle, enabled)

@Composable
fun ThetaRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) = LocalThetaUiKit.current.RadioRow(label, selected, onClick, modifier, subtitle, enabled)

@Composable
fun ThetaLinkRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    enabled: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) = LocalThetaUiKit.current.LinkRow(title, onClick, modifier, summary, enabled, leadingContent, trailingContent)

@Composable
fun ThetaSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) = LocalThetaUiKit.current.Switch(checked, onCheckedChange, modifier, enabled)

@Composable
fun ThetaCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) = LocalThetaUiKit.current.Checkbox(checked, onCheckedChange, modifier, enabled)

@Composable
fun ThetaSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) = LocalThetaUiKit.current.Slider(value, onValueChange, modifier, enabled, valueRange, steps, onValueChangeFinished)

@Composable
fun ThetaPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit,
) = LocalThetaUiKit.current.PrimaryButton(onClick, modifier, enabled, cornerRadius, content)

@Composable
fun ThetaSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit,
) = LocalThetaUiKit.current.SecondaryButton(onClick, modifier, enabled, cornerRadius, content)

@Composable
fun ThetaTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit,
) = LocalThetaUiKit.current.TonalButton(onClick, modifier, enabled, cornerRadius, content)

@Composable
fun ThetaFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxLabelWidth: Dp = Dp.Unspecified,
    leadingIcon: (@Composable () -> Unit)? = null,
) = LocalThetaUiKit.current.FilterChip(selected, onClick, label, modifier, enabled, maxLabelWidth, leadingIcon)

@Composable
fun ThetaSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
) = LocalThetaUiKit.current.SegmentedTabs(labels, selectedIndex, onSelect, modifier, enabled, compact)

@Composable
fun ThetaTextField(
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
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) = LocalThetaUiKit.current.TextField(
    value, onValueChange, modifier, enabled, readOnly, label, placeholder,
    leadingIcon, trailingIcon, supportingText, isError, singleLine, minLines, maxLines,
    keyboardOptions, visualTransformation,
)

@Composable
fun ThetaCircularProgress(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    strokeWidth: Dp = 2.dp,
    color: Color = ThetaUi.tokens.primary,
) = LocalThetaUiKit.current.CircularProgress(modifier, size, strokeWidth, color)

@Composable
fun ThetaLinearProgress(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
) = LocalThetaUiKit.current.LinearProgress(modifier, progress)

@Composable
fun ThetaDialog(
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
) = LocalThetaUiKit.current.Dialog(
    title, onDismissRequest, confirmLabel, onConfirm, confirmEnabled,
    dismissLabel, onDismiss, dismissEnabled, destructive, wide, content,
)

@Composable
fun ThetaConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
    dismissEnabled: Boolean = true,
    destructive: Boolean = false,
) = LocalThetaUiKit.current.ConfirmDialog(
    title, message, confirmLabel, dismissLabel, onConfirm, onDismiss,
    confirmEnabled, dismissEnabled, destructive,
)

@Composable
fun ThetaBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    skipPartiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) = LocalThetaUiKit.current.BottomSheet(onDismissRequest, modifier, skipPartiallyExpanded, content)

@Composable
fun ThetaDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) = LocalThetaUiKit.current.DropdownMenu(expanded, onDismissRequest, modifier, offset, content)
