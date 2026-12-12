package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

internal fun recoveryLabel(action: ChatRecoveryAction): Int = when (action) {
    ChatRecoveryAction.RETRY -> R.string.chat_retry_confirm
    ChatRecoveryAction.READMIT -> R.string.checkpoint_readmit
    ChatRecoveryAction.SUMMARIZE -> R.string.chat_summary_resume
    ChatRecoveryAction.CONTINUE_SUMMARY -> R.string.checkpoint_continue_summary
    ChatRecoveryAction.CONTINUE -> R.string.chat_retry
}

@Composable
internal fun ChatRecoveryCard(state: ChatState, switchModel: (() -> Unit)? = null,
    recover: (ChatRecoveryToken, ChatRecoveryAction, Long?, Boolean) -> Unit) {
    val strings = uiStrings()
    val token = state.recovery
    val actions = recoveryActions(state)
    var window by rememberSaveable(token) { mutableStateOf(state.contextWindowTokens?.toString() ?: "") }
    var confirm by remember(token) { mutableStateOf<ChatRecoveryAction?>(null) }
    var details by remember(state.sessionId, token) { mutableStateOf(false) }
    val outcome = state.result?.let(::chatOutcome)
    val protocolFailure = outcome == R.string.chat_protocol_generic || outcome == R.string.chat_protocol_call ||
        outcome == R.string.chat_protocol_end
    val requiresWindow = ChatRecoveryAction.READMIT in actions || outcome == R.string.chat_pause_context
    val hasWindow = ChatRecoveryAction.SUMMARIZE in actions && (requiresWindow || outcome != R.string.chat_pause_step_limit)
    var showSettings by rememberSaveable(state.sessionId, token) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val cardContent: @Composable () -> Unit = {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val reason = when (outcome) {
                R.string.chat_model_failed -> R.string.chat_request_failed_short
                R.string.chat_pause_context -> R.string.chat_context_exceeded_short
                else -> outcome ?: R.string.checkpoint_title
            }
            Text(strings.get(reason),
                style = MaterialTheme.typography.titleSmall)
            if (protocolFailure && switchModel != null && token?.identity?.unattended != true)
                TextButton(onClick = switchModel) { Text(strings.get(R.string.chat_protocol_switch)) }
            if (token == null || token.identity.unattended) {
                Text(strings.get(if (token?.identity?.unattended == true) R.string.automation_stopped_session
                    else R.string.checkpoint_not_attended))
            } else {
                if (state.checkpointSettingsChanged)
                    Text(strings.get(R.string.checkpoint_settings_changed))
                if (ChatRecoveryAction.RETRY in actions) Text(strings.get(R.string.chat_retry_warning))
                if (ChatRecoveryAction.CONTINUE_SUMMARY in actions)
                    Text(strings.get(R.string.checkpoint_summary_warning))
                actions.filter { it != ChatRecoveryAction.READMIT && it != ChatRecoveryAction.SUMMARIZE }.forEach { action ->
                    ThetaPrimaryButton(onClick = {
                        if (action == ChatRecoveryAction.CONTINUE) recover(token, action, null, false)
                        else confirm = action
                    }) { Text(strings.get(recoveryLabel(action))) }
                }
                if (hasWindow && !requiresWindow) {
                    TextButton(onClick = { showSettings = !showSettings }) {
                        Text(strings.get(if (showSettings) R.string.chat_collapse else R.string.chat_summary_settings))
                    }
                }
                if (hasWindow && (requiresWindow || showSettings)) {
                    state.contextWindowTokens?.let { Text(strings.get(R.string.checkpoint_current_window, it)) }
                    ThetaTextField(window, { window = it.filter(Char::isDigit).take(7) },
                        label = { Text(strings.get(R.string.chat_summary_window)) },
                        supportingText = { Text(strings.get(R.string.chat_summary_window_hint)) },
                        isError = window.isNotEmpty() && !validRecoveryWindow(ChatRecoveryAction.SUMMARIZE, window.toLongOrNull(), null),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        actions.filter { it == ChatRecoveryAction.READMIT || it == ChatRecoveryAction.SUMMARIZE }.forEach { action ->
                            ThetaSecondaryButton(onClick = { confirm = action },
                                enabled = validRecoveryWindow(action, window.toLongOrNull(), state.contextWindowTokens,
                                    state.summaryWindowTokens, needsBudgetReadmission(state.checkpoint))) {
                                Text(strings.get(recoveryLabel(action)))
                            }
                        }
                    }
                }
            }
            val hasDetails = protocolFailure || (hasWindow && (requiresWindow || showSettings)) || state.checkpoint != null || state.reconciliation != null
            if (hasDetails)
                TextButton(onClick = { details = !details }) { Text(strings.get(R.string.checkpoint_details)) }
            if (hasDetails && details) SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (protocolFailure) state.result?.let {
                        Text(strings.get(R.string.chat_checkpoint_counts, it.steps, it.retries))
                        Text(strings.get(R.string.checkpoint_diagnostic, strings.get(diagnosticReason(it.reason))))
                    }
                    if (hasWindow) Text(strings.get(R.string.chat_summary_notice))
                    state.checkpoint?.let {
                        Text(strings.get(R.string.chat_checkpoint_counts, it.steps, it.retries))
                        Text(strings.get(R.string.checkpoint_identifier, it.id))
                        Text(strings.get(R.string.checkpoint_run, it.previousRunId))
                        Text(strings.get(R.string.checkpoint_diagnostic, strings.get(diagnosticReason(it.reason))))
                    }
                    state.reconciliation?.let { Text(strings.get(R.string.checkpoint_diagnostic, strings.get(diagnosticReason(it.reason)))) }
                }
            }
        }
    }
    if (tokens.hyper) {
        SettingsCard { cardContent() }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, colors.error.copy(alpha = 0.38f)),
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
