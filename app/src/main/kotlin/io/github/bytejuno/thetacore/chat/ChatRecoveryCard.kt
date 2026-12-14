package io.github.bytejuno.thetacore.chat

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.ModelErrorCode
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun recoveryLabel(action: ChatRecoveryAction): Int = when (action) {
    ChatRecoveryAction.RETRY -> R.string.chat_retry_confirm
    ChatRecoveryAction.READMIT -> R.string.checkpoint_readmit
    ChatRecoveryAction.SUMMARIZE -> R.string.chat_summary_resume
    ChatRecoveryAction.CONTINUE_SUMMARY -> R.string.checkpoint_continue_summary
    ChatRecoveryAction.CONTINUE -> R.string.chat_retry
}

@Composable
internal fun ChatRecoveryCard(
    state: ChatState,
    switchModel: (() -> Unit)? = null,
    openProviders: (() -> Unit)? = null,
    onCompact: (() -> Unit)? = null,
    onNewSession: (() -> Unit)? = null,
    recover: (ChatRecoveryToken, ChatRecoveryAction, Long?, Boolean) -> Unit,
) {
    val strings = uiStrings()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val token = state.recovery
    val actions = recoveryActions(state)
    var window by rememberSaveable(token) { mutableStateOf(state.contextWindowTokens?.toString() ?: String()) }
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
    val hasWindow = !windowAtCeiling && ChatRecoveryAction.SUMMARIZE in actions && (requiresWindow || outcome != R.string.chat_pause_step_limit)
    var showSettings by rememberSaveable(state.sessionId, token) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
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
    val hasCopyableError = !detailText.isNullOrBlank() || !badgeText.isNullOrBlank() || !diagnosticText.isNullOrBlank()

    val cardContent: @Composable () -> Unit = {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_chat_error),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = colors.error,
                )
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }

            if (!badgeText.isNullOrBlank() || !detailText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.errorContainer.copy(alpha = if (isDark) 0.28f else 0.24f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Column(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (!badgeText.isNullOrBlank()) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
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
                val directActions = actions.filter { it != ChatRecoveryAction.READMIT && it != ChatRecoveryAction.SUMMARIZE }
                if (directActions.isNotEmpty() || offerCompact || offerNewChat || offerSwitchModel || offerProviders) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        directActions.forEach { action ->
                            ThetaPrimaryButton(onClick = {
                                if (action == ChatRecoveryAction.CONTINUE) recover(token, action, null, false)
                                else confirm = action
                            }) { Text(strings.get(recoveryLabel(action))) }
                        }
                        if (offerCompact && onCompact != null) {
                            if (directActions.isEmpty()) {
                                ThetaPrimaryButton(onClick = onCompact) {
                                    Text(strings.get(R.string.chat_err_compact_now))
                                }
                            } else {
                                ThetaSecondaryButton(onClick = onCompact) {
                                    Text(strings.get(R.string.chat_err_compact_now))
                                }
                            }
                        }
                        if (offerNewChat && onNewSession != null) {
                            ThetaSecondaryButton(onClick = onNewSession) {
                                Text(strings.get(R.string.chat_err_new_chat))
                            }
                        }
                        if (offerSwitchModel && switchModel != null) {
                            ThetaSecondaryButton(onClick = switchModel) {
                                Text(
                                    strings.get(
                                        if (protocolFailure) R.string.chat_protocol_switch
                                        else R.string.chat_err_switch_model,
                                    ),
                                )
                            }
                        }
                        if (offerProviders && openProviders != null) {
                            ThetaSecondaryButton(onClick = openProviders) {
                                Text(strings.get(R.string.chat_err_open_providers))
                            }
                        }
                    }
                }
                if (hasWindow && !requiresWindow) {
                    TextButton(onClick = { showSettings = !showSettings }) {
                        Text(strings.get(if (showSettings) R.string.chat_collapse else R.string.chat_summary_settings))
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
                            ThetaSecondaryButton(
                                onClick = { confirm = action },
                                enabled = validRecoveryWindow(
                                    action,
                                    window.toLongOrNull(),
                                    state.contextWindowTokens,
                                    state.summaryWindowTokens,
                                    needsBudgetReadmission(state.checkpoint),
                                ),
                            ) {
                                Text(strings.get(recoveryLabel(action)))
                            }
                        }
                    }
                }
            }

            if (standaloneLocalError && (offerProviders || offerSwitchModel)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (offerProviders && openProviders != null) {
                        ThetaPrimaryButton(onClick = openProviders) {
                            Text(strings.get(R.string.chat_err_open_providers))
                        }
                    }
                    if (offerSwitchModel && switchModel != null) {
                        ThetaSecondaryButton(onClick = switchModel) {
                            Text(strings.get(R.string.chat_err_switch_model))
                        }
                    }
                }
            }

            val hasDetails = protocolFailure || (hasWindow && (requiresWindow || showSettings)) ||
                state.checkpoint != null || state.reconciliation != null || !diagnosticText.isNullOrBlank()
            if (hasCopyableError || hasDetails) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (hasCopyableError) {
                        TextButton(onClick = {
                            val payload = formatCopyableErrorReport(titleText, badgeText, detailText, diagnosticText)
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), payload)))
                                copied = true
                            }
                        }) {
                            Icon(
                                painter = painterResource(if (copied) R.drawable.ic_chat_check else R.drawable.ic_chat_copy),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(strings.get(if (copied) R.string.chat_err_copied else R.string.chat_err_copy))
                        }
                    }
                    if (hasDetails) {
                        TextButton(onClick = { details = !details }) {
                            Text(strings.get(if (details) R.string.chat_diagnostic_hide else R.string.checkpoint_details))
                        }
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
    if (tokens.hyper) {
        SettingsCard { cardContent() }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
            border = BorderStroke(0.6.dp, colors.error.copy(alpha = 0.42f)),
        ) { cardContent() }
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
