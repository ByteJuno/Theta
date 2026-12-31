package io.github.bytejuno.thetacore.chat

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ModelErrorCode
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.EditorialLineHeightStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

internal fun recoveryLabel(action: ChatRecoveryAction): Int = when (action) {
    ChatRecoveryAction.RETRY -> R.string.chat_retry_confirm
    ChatRecoveryAction.READMIT -> R.string.checkpoint_readmit
    ChatRecoveryAction.SUMMARIZE -> R.string.chat_summary_resume
    ChatRecoveryAction.CONTINUE_SUMMARY -> R.string.checkpoint_continue_summary
    ChatRecoveryAction.CONTINUE -> R.string.chat_retry
}

private enum class RecoveryButtonStyle { PRIMARY, TONAL_PRIMARY, SECONDARY }

@Composable
private fun RecoverySurface(
    isErrorTone: Boolean,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val cornerRadius = thetaCorner(Corner.TILE)
    val containerColor = if (isErrorTone) {
        if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    } else {
        colors.surfaceContainerHigh.copy(alpha = if (isDark) 0.52f else 0.56f)
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            val base = Modifier
                .fillMaxWidth()
                .squircleSurface(color = containerColor, cornerRadius = cornerRadius)
            val bordered = if (isErrorTone) {
                base.squircleBorder(
                    0.6.dp,
                    colors.error.copy(alpha = if (isDark) 0.36f else 0.28f),
                    cornerRadius = cornerRadius,
                )
            } else {
                base
            }
            Box(bordered) { content() }
        }
    } else {
        val border = if (isErrorTone) {
            BorderStroke(0.6.dp, colors.error.copy(alpha = if (isDark) 0.36f else 0.28f))
        } else {
            BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.28f else 0.36f))
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(cornerRadius),
            color = containerColor,
            border = border,
        ) { content() }
    }
}

@Composable
private fun RecoveryCompactButton(
    label: String,
    onClick: () -> Unit,
    style: RecoveryButtonStyle,
    enabled: Boolean = true,
    leadingIcon: Int? = null,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val cornerRadius = thetaCorner(Corner.CONTROL)
    val containerColor = when (style) {
        RecoveryButtonStyle.PRIMARY -> colors.primary
        RecoveryButtonStyle.TONAL_PRIMARY -> colors.primary.copy(alpha = if (isDark) 0.20f else 0.11f)
        RecoveryButtonStyle.SECONDARY -> if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    }
    val contentColor = when (style) {
        RecoveryButtonStyle.PRIMARY -> colors.onPrimary
        RecoveryButtonStyle.TONAL_PRIMARY -> colors.primary
        RecoveryButtonStyle.SECONDARY -> colors.onSurface
    }
    val borderColor = when (style) {
        RecoveryButtonStyle.PRIMARY -> null
        RecoveryButtonStyle.TONAL_PRIMARY -> colors.primary.copy(alpha = if (isDark) 0.28f else 0.18f)
        RecoveryButtonStyle.SECONDARY -> colors.outlineVariant.copy(alpha = if (isDark) 0.24f else 0.32f)
    }
    val buttonRow: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .padding(horizontal = 13.dp, vertical = 7.dp)
                .alpha(if (enabled) 1f else 0.42f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    painter = thetaIconPainter(leadingIcon),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = contentColor,
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    lineHeightStyle = EditorialLineHeightStyle,
                ),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        WithSafeSquircle {
            val surfaceMod = Modifier
                .thetaPress(enabled, source)
                .squircleSurface(
                    color = containerColor.copy(alpha = if (enabled) containerColor.alpha else containerColor.alpha * 0.6f),
                    cornerRadius = cornerRadius,
                )
                .let { mod ->
                    if (borderColor != null) mod.squircleBorder(
                        0.5.dp,
                        if (enabled) borderColor else borderColor.copy(alpha = 0.5f),
                        cornerRadius = cornerRadius,
                    ) else mod
                }
            Box(
                modifier = surfaceMod.clickable(
                    enabled = enabled,
                    role = SemanticsRole.Button,
                    interactionSource = source,
                    indication = null,
                    onClick = onClick,
                ),
                contentAlignment = Alignment.Center,
            ) { buttonRow() }
        }
    } else {
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = thetaShape(Corner.CONTROL),
            color = if (enabled) containerColor else containerColor.copy(alpha = containerColor.alpha * 0.6f),
            contentColor = contentColor,
            border = borderColor?.let { BorderStroke(0.5.dp, if (enabled) it else it.copy(alpha = 0.5f)) },
        ) { buttonRow() }
    }
}

@Composable
private fun RecoveryFooterLink(
    label: String,
    onClick: () -> Unit,
    active: Boolean = false,
    leadingIcon: Int? = null,
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (active) colors.primary else colors.onSurfaceVariant
    Row(
        modifier = Modifier
            .heightIn(min = 28.dp)
            .clickable(role = SemanticsRole.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                painter = thetaIconPainter(leadingIcon),
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = tint,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
        )
    }
}

@Composable
internal fun ChatRecoveryCard(
    state: ChatState,
    switchModel: (() -> Unit)? = null,
    openProviders: (() -> Unit)? = null,
    onCompact: (() -> Unit)? = null,
    onNewSession: (() -> Unit)? = null,
    configuredContextWindow: Int? = null,
    onApplyContextWindow: ((Int) -> Unit)? = null,
    recover: (ChatRecoveryToken, ChatRecoveryAction, Long?, Boolean) -> Unit,
) {
    val strings = uiStrings()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val token = state.recovery
    val actions = recoveryActions(state)
    val detectedContextWindow = remember(state.failureDetail, state.result) {
        if (shouldOfferCompaction(state.result, state.failureDetail)) {
            io.github.bytejuno.thetacore.provider.parseContextWindowFromError(state.failureDetail?.detail)
        } else {
            null
        }
    }
    var window by rememberSaveable(token, detectedContextWindow) {
        mutableStateOf(state.contextWindowTokens?.toString() ?: detectedContextWindow?.toString() ?: String())
    }
    var appliedWindow by remember(state.sessionId, state.failureDetail) { mutableStateOf<Int?>(null) }
    var confirm by remember(token) { mutableStateOf<ChatRecoveryAction?>(null) }
    var details by remember(state.sessionId, token) { mutableStateOf(false) }
    var copied by remember(state.sessionId, state.result, state.failureDetail, state.error) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500L)
            copied = false
        }
    }
    val outcome = state.result?.let(::chatOutcome)
    val protocolFailure = outcome == R.string.chat_protocol_generic || outcome == R.string.chat_protocol_call ||
        outcome == R.string.chat_protocol_end
    val memoryBudgetPause = isMemoryBudgetPause(state.checkpoint) || isMemoryBudgetReason(state.result)
    val windowAtCeiling = isRecoveryWindowAtCeiling(state)
    val requiresWindow = !windowAtCeiling && (ChatRecoveryAction.READMIT in actions || outcome == R.string.chat_pause_context)
    val hasWindow = !windowAtCeiling && ChatRecoveryAction.SUMMARIZE in actions &&
        (requiresWindow || outcome !in setOf(R.string.chat_pause_step_limit, R.string.chat_stopped))
    var showSettings by rememberSaveable(state.sessionId, token) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val titleRes = failureTitleRes(state.result, state.failureDetail, state.error)
    val titleText = strings.get(titleRes)
    val badgeText = remember(state.failureDetail, state.result) { failureBadgeText(state.failureDetail, state.result) }
    val detailText = state.failureDetail?.detail
    val diagnosticText = remember(state.result, state.sessionId, state.loading, state.active) {
        chatDiagnostic(state)
    }?.let { strings.get(it) }
    val standaloneLocalError = token == null && state.checkpoint == null && state.reconciliation == null &&
        (state.result == null || state.result.state == RunState.COMPLETED) && state.error != null
    val isUserStopped = titleRes == R.string.chat_stopped &&
        detailText.isNullOrBlank() &&
        badgeText.isNullOrBlank() &&
        state.error == null &&
        state.reconciliation == null &&
        !memoryBudgetPause &&
        !requiresWindow
    val isErrorTone = !isUserStopped && (
        state.result?.state == RunState.FAILED ||
            state.failureDetail != null ||
            state.error != null ||
            state.reconciliation != null ||
            protocolFailure ||
            memoryBudgetPause ||
            requiresWindow ||
            outcome in setOf(
                R.string.chat_pause_context,
                R.string.chat_pause_reconcile,
                R.string.chat_pause_tools,
                R.string.chat_pause_repeated,
                R.string.chat_reply_refused,
            )
        )
    val isAuthOrProviderIssue = state.failureDetail?.code in setOf(
        ModelErrorCode.AUTH, ModelErrorCode.QUOTA, ModelErrorCode.MODEL_NOT_FOUND,
    ) || state.error in setOf(
        R.string.chat_configure_first, R.string.chat_credentials_unavailable, R.string.chat_provider_failed,
    )
    val offerSwitchModel = switchModel != null && token?.identity?.unattended != true &&
        shouldOfferModelSwitch(state.result, state.failureDetail)
    val offerProviders = openProviders != null && token?.identity?.unattended != true && isAuthOrProviderIssue
    val offerCompact = onCompact != null && token?.identity?.unattended != true && !state.compacting &&
        state.messages.size >= 2 && (shouldOfferCompaction(state.result, state.failureDetail) || memoryBudgetPause || windowAtCeiling)
    val offerNewChat = onNewSession != null && token?.identity?.unattended != true && (memoryBudgetPause || windowAtCeiling)
    val offerApplyWindow = detectedContextWindow != null && onApplyContextWindow != null &&
        token?.identity?.unattended != true &&
        (detectedContextWindow != configuredContextWindow || appliedWindow == detectedContextWindow)
    val hasCopyableError = isErrorTone &&
        (!detailText.isNullOrBlank() || !badgeText.isNullOrBlank() || !diagnosticText.isNullOrBlank())
    val directActions = actions.filter { it != ChatRecoveryAction.READMIT && it != ChatRecoveryAction.SUMMARIZE }

    if (isUserStopped) {
        val inlineAction = directActions.singleOrNull()?.takeIf { token != null && !token.identity.unattended }
        RecoverySurface(isErrorTone = false) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .background(
                                    colors.onSurfaceVariant.copy(alpha = if (isDark) 0.18f else 0.12f),
                                    CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_chat_stop),
                                contentDescription = null,
                                modifier = Modifier.size(9.dp),
                                tint = colors.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurface.copy(alpha = 0.86f),
                        )
                    }
                    if (inlineAction != null && token != null) {
                        RecoveryCompactButton(
                            label = strings.get(recoveryLabel(inlineAction)),
                            style = RecoveryButtonStyle.TONAL_PRIMARY,
                            leadingIcon = R.drawable.ic_chat_refresh,
                            onClick = {
                                if (inlineAction == ChatRecoveryAction.CONTINUE) recover(token, inlineAction, null, false)
                                else confirm = inlineAction
                            },
                        )
                    }
                }
                RecoveryPlanPreview(state)
                if (token == null || token.identity.unattended) {
                    Text(
                        strings.get(
                            if (token?.identity?.unattended == true) R.string.automation_stopped_session
                            else R.string.checkpoint_not_attended,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                } else if (state.checkpointSettingsChanged) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            strings.get(R.string.checkpoint_settings_changed),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        Text(
                            strings.get(R.string.chat_err_changed_send_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary,
                        )
                    }
                } else if (inlineAction == ChatRecoveryAction.CONTINUE_SUMMARY) {
                    Text(
                        strings.get(R.string.checkpoint_summary_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                } else if (directActions.size > 1) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        directActions.forEach { action ->
                            RecoveryCompactButton(
                                label = strings.get(recoveryLabel(action)),
                                style = RecoveryButtonStyle.TONAL_PRIMARY,
                                onClick = {
                                    if (action == ChatRecoveryAction.CONTINUE) recover(token, action, null, false)
                                    else confirm = action
                                },
                            )
                        }
                    }
                }
            }
        }
    } else {
        val primaryStyle = if (isErrorTone) RecoveryButtonStyle.PRIMARY else RecoveryButtonStyle.TONAL_PRIMARY
        RecoverySurface(isErrorTone = isErrorTone) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        painter = painterResource(if (isErrorTone) R.drawable.ic_chat_error else R.drawable.ic_chat_task),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (isErrorTone) colors.error else colors.onSurfaceVariant,
                    )
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }

                RecoveryPlanPreview(state)
                if (!badgeText.isNullOrBlank() || !detailText.isNullOrBlank()) {
                    Surface(
                        shape = thetaShape(Corner.CONTROL),
                        color = colors.errorContainer.copy(alpha = if (isDark) 0.28f else 0.24f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SelectionContainer {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (!badgeText.isNullOrBlank()) {
                                    Text(
                                        text = badgeText,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = ThetaMonospace,
                                        ),
                                        color = colors.error,
                                    )
                                }
                                if (!detailText.isNullOrBlank()) {
                                    Text(
                                        text = detailText,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                        ),
                                        color = colors.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }

                if (standaloneLocalError) {
                    // Local errors without a failed/paused run show their clear cause and quick actions directly.
                } else if (token == null || token.identity.unattended) {
                    Text(
                        strings.get(
                            if (token?.identity?.unattended == true) R.string.automation_stopped_session
                            else R.string.checkpoint_not_attended,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    if (state.checkpointSettingsChanged) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                strings.get(R.string.checkpoint_settings_changed),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            Text(
                                strings.get(R.string.chat_err_changed_send_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary,
                            )
                        }
                    }
                    if (ChatRecoveryAction.RETRY in actions) {
                        Text(
                            strings.get(R.string.chat_retry_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (ChatRecoveryAction.CONTINUE_SUMMARY in actions) {
                        Text(
                            strings.get(R.string.checkpoint_summary_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (!memoryBudgetPause) contextPressureHint(state.result?.reason, state.failureDetail?.code)?.let { hint ->
                        Text(strings.get(hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (memoryBudgetPause) {
                        Text(
                            strings.get(R.string.chat_err_memory_budget_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    } else if (windowAtCeiling) {
                        Text(
                            strings.get(R.string.chat_err_window_ceiling_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (directActions.isNotEmpty() || offerCompact || offerNewChat || offerSwitchModel || offerProviders || offerApplyWindow) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            directActions.forEach { action ->
                                RecoveryCompactButton(
                                    label = strings.get(recoveryLabel(action)),
                                    style = primaryStyle,
                                    onClick = {
                                        if (action == ChatRecoveryAction.CONTINUE) recover(token, action, null, false)
                                        else confirm = action
                                    },
                                )
                            }
                            if (offerCompact && onCompact != null) {
                                RecoveryCompactButton(
                                    label = strings.get(R.string.chat_err_compact_now),
                                    style = if (directActions.isEmpty()) primaryStyle else RecoveryButtonStyle.SECONDARY,
                                    onClick = onCompact,
                                )
                            }
                            if (offerApplyWindow && detectedContextWindow != null && onApplyContextWindow != null) {
                                val shortLabel = io.github.bytejuno.thetacore.provider.formatContextWindowShort(detectedContextWindow)
                                val alreadyApplied = appliedWindow == detectedContextWindow
                                RecoveryCompactButton(
                                    label = strings.get(
                                        if (alreadyApplied) R.string.chat_err_window_applied else R.string.chat_err_apply_window,
                                        shortLabel,
                                    ),
                                    style = RecoveryButtonStyle.SECONDARY,
                                    leadingIcon = if (alreadyApplied) R.drawable.ic_chat_check else null,
                                    onClick = {
                                        onApplyContextWindow(detectedContextWindow)
                                        appliedWindow = detectedContextWindow
                                    },
                                )
                            }
                            if (offerNewChat && onNewSession != null) {
                                RecoveryCompactButton(
                                    label = strings.get(R.string.chat_err_new_chat),
                                    style = RecoveryButtonStyle.SECONDARY,
                                    onClick = onNewSession,
                                )
                            }
                            if (offerSwitchModel && switchModel != null) {
                                RecoveryCompactButton(
                                    label = strings.get(
                                        if (protocolFailure) R.string.chat_protocol_switch
                                        else R.string.chat_err_switch_model,
                                    ),
                                    style = RecoveryButtonStyle.SECONDARY,
                                    onClick = switchModel,
                                )
                            }
                            if (offerProviders && openProviders != null) {
                                RecoveryCompactButton(
                                    label = strings.get(R.string.chat_err_open_providers),
                                    style = RecoveryButtonStyle.SECONDARY,
                                    onClick = openProviders,
                                )
                            }
                        }
                    }
                    if (hasWindow && (requiresWindow || showSettings)) {
                        state.contextWindowTokens?.let {
                            Text(strings.get(R.string.checkpoint_current_window, it), style = MaterialTheme.typography.bodySmall)
                        }
                        ThetaTextField(
                            window,
                            { window = it.filter(Char::isDigit).take(7) },
                            label = { Text(strings.get(R.string.chat_summary_window)) },
                            supportingText = { Text(strings.get(R.string.chat_summary_window_hint)) },
                            isError = window.isNotEmpty() && !validRecoveryWindow(ChatRecoveryAction.SUMMARIZE, window.toLongOrNull(), null),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            actions.filter { it == ChatRecoveryAction.READMIT || it == ChatRecoveryAction.SUMMARIZE }.forEach { action ->
                                RecoveryCompactButton(
                                    label = strings.get(recoveryLabel(action)),
                                    style = RecoveryButtonStyle.SECONDARY,
                                    onClick = { confirm = action },
                                    enabled = validRecoveryWindow(
                                        action,
                                        window.toLongOrNull(),
                                        state.contextWindowTokens,
                                        state.summaryWindowTokens,
                                        needsBudgetReadmission(state.checkpoint),
                                    ),
                                )
                            }
                        }
                    }
                }

                if (standaloneLocalError && (offerProviders || offerSwitchModel)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (offerProviders && openProviders != null) {
                            RecoveryCompactButton(
                                label = strings.get(R.string.chat_err_open_providers),
                                style = RecoveryButtonStyle.PRIMARY,
                                onClick = openProviders,
                            )
                        }
                        if (offerSwitchModel && switchModel != null) {
                            RecoveryCompactButton(
                                label = strings.get(R.string.chat_err_switch_model),
                                style = RecoveryButtonStyle.SECONDARY,
                                onClick = switchModel,
                            )
                        }
                    }
                }

                val hasSettingsToggle = token != null && !token.identity.unattended && !standaloneLocalError &&
                    hasWindow && !requiresWindow
                val hasDetails = protocolFailure || (hasWindow && (requiresWindow || showSettings)) ||
                    state.checkpoint != null || state.reconciliation != null || !diagnosticText.isNullOrBlank()
                if (hasSettingsToggle || hasCopyableError || hasDetails) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (hasSettingsToggle) {
                            RecoveryFooterLink(
                                label = strings.get(if (showSettings) R.string.chat_collapse else R.string.chat_summary_settings),
                                onClick = { showSettings = !showSettings },
                                active = showSettings,
                            )
                        }
                        if (hasCopyableError) {
                            RecoveryFooterLink(
                                label = strings.get(if (copied) R.string.chat_err_copied else R.string.chat_err_copy),
                                onClick = {
                                    val payload = formatCopyableErrorReport(titleText, badgeText, detailText, diagnosticText)
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), payload)))
                                        copied = true
                                    }
                                },
                                active = copied,
                                leadingIcon = if (copied) R.drawable.ic_chat_check else R.drawable.ic_chat_copy,
                            )
                        }
                        if (hasDetails) {
                            RecoveryFooterLink(
                                label = strings.get(if (details) R.string.chat_diagnostic_hide else R.string.checkpoint_details),
                                onClick = { details = !details },
                                active = details,
                            )
                        }
                    }
                }
                if (hasDetails && details) SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (!diagnosticText.isNullOrBlank()) {
                            Text(diagnosticText, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        } else if (protocolFailure) state.result?.let {
                            Text(strings.get(R.string.chat_checkpoint_counts, it.steps, it.retries), style = MaterialTheme.typography.bodySmall)
                            Text(strings.get(R.string.checkpoint_diagnostic, strings.get(diagnosticReason(it.reason))), style = MaterialTheme.typography.bodySmall)
                        }
                        if (hasWindow) Text(strings.get(R.string.chat_summary_notice), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        state.checkpoint?.let {
                            if (diagnosticText.isNullOrBlank()) {
                                Text(strings.get(R.string.chat_checkpoint_counts, it.steps, it.retries), style = MaterialTheme.typography.bodySmall)
                                Text(strings.get(R.string.checkpoint_diagnostic, strings.get(diagnosticReason(it.reason))), style = MaterialTheme.typography.bodySmall)
                            }
                            Text(strings.get(R.string.checkpoint_identifier, it.id), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            Text(strings.get(R.string.checkpoint_run, it.previousRunId), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        state.reconciliation?.let {
                            Text(strings.get(R.string.checkpoint_diagnostic, strings.get(diagnosticReason(it.reason))), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    val selected = confirm
    if (selected != null && token != null && selected in actions) ThetaDialog(
        title = strings.get(recoveryLabel(selected)),
        onDismissRequest = { confirm = null },
        confirmLabel = strings.get(R.string.checkpoint_confirm),
        onConfirm = {
            confirm = null
            recover(token, selected, window.toLongOrNull(), true)
        },
        dismissLabel = strings.get(R.string.checkpoint_cancel),
        onDismiss = { confirm = null },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selected == ChatRecoveryAction.SUMMARIZE) Text(strings.get(R.string.chat_summary_cost))
            Text(strings.get(when (selected) {
                ChatRecoveryAction.RETRY -> R.string.chat_retry_warning
                ChatRecoveryAction.READMIT -> R.string.checkpoint_readmit_warning
                else -> R.string.checkpoint_summary_warning
            }))
            if (selected in setOf(ChatRecoveryAction.READMIT, ChatRecoveryAction.SUMMARIZE))
                Text(strings.get(R.string.checkpoint_selected_window, requireNotNull(window.toLongOrNull())))
        }
    }
}
